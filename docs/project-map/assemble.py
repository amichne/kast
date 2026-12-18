import base64
import gzip
import json
import os
import re
import shutil
import subprocess
import sys

here = os.path.dirname(os.path.abspath(__file__))
root = os.path.dirname(os.path.dirname(here))
data_dir = os.path.join(here, "data")
if len(sys.argv) != 2 or not sys.argv[1].endswith((".html", ".mdx")):
    sys.exit("MISSING_ARGUMENT: pass an output path ending in .html for the Amp visual or .mdx for the docs page, "
             "as in `python3 docs/project-map/assemble.py build/project-map.html`")
out = os.path.abspath(sys.argv[1])
# The Amp visual is minified; the docs page is not, so the generated file is the same on every machine.
docs_page = out.endswith(".mdx")
mods = json.load(open(os.path.join(data_dir, "modules.json")))

RENAME = {":control-go": "control-go", ":agent-tools": "agent-tools", ":packaging": "packaging", ":build-logic": "build-logic"}
ALIAS = {"build": "build-logic"}
for n in mods["nodes"]:
    n["id"] = RENAME.get(n["id"], n["id"])
mod_by_id = {n["id"]: n for n in mods["nodes"]}
module_ids = list(mod_by_id)
problems = []


def area(d):
    if d.startswith("kotlin/apps"):
        return "apps"
    for k in ("protocol", "host", "engine", "adapters", "platform", "distribution"):
        if d.startswith("kotlin/" + k):
            return k
    return "outside"


AREAS = [
    ("outside", "Outside the JVM", "The Go executable, agent tools, packaging and the build."),
    ("apps", "Entry apps", "Control CLI, the coordinator and the management CLI."),
    ("protocol", "Protocol", "Wire shapes, the operation registry and query and change protocols."),
    ("host", "IntelliJ Host", "The in-IDE runtime that composes every domain."),
    ("engine", "Engine", "Domain contracts and services, free of IntelliJ."),
    ("adapters", "Adapters", "IntelliJ, SQLite and headless launch ports."),
    ("platform", "Platform", "Processes, sockets and the filesystem."),
    ("distribution", "Distribution", "Installation records and managed layout."),
]
top = max(n["c90"] for n in mods["nodes"])
mnodes = []
for gid, _, _ in AREAS:
    for n in sorted((n for n in mods["nodes"] if area(n["dir"]) == gid), key=lambda n: -n["c90"]):
        # The page spells these facts out as labels and sentences.
        mnodes.append({"id": n["id"], "group": gid, "c30": n["c30"], "c90": n["c90"], "dir": n["dir"],
                       "cap": n["cap"], "role": n["role"], "mf": n["mainFiles"], "top": top, "modules": [n["id"]], "files": [n["dir"]]})
medges = [{"from": RENAME.get(a, a), "to": RENAME.get(b, b), "label": "depends on"} for a, b in mods["edges"]
          if RENAME.get(b, b) in mod_by_id]
ranked = sorted(mods["nodes"], key=lambda n: -n["c90"])
busiest_kotlin = next(n for n in ranked if n["dir"].startswith("kotlin/"))
total90 = sum(n["c90"] for n in mods["nodes"])
modules_layer = {
    "id": "modules", "label": "Modules",
    "takeaway": f"{len(module_ids)} modules, {len(medges)} dependencies; {ranked[0]['id']}, {ranked[1]['id']} and {ranked[2]['id']} took the most commits in 90 days.",
    "sub": f"From each build.gradle.kts and git history up to {mods['asOf']}. The bar under a module is its 90-day commits relative to the busiest. Click one to see what it depends on and who uses it.",
    "groups": [{"id": g, "label": l, "summary": s} for g, l, s in AREAS],
    "nodes": mnodes, "edges": medges, "edgeWords": ["Depends on", "Used by"],
    "defaultNode": busiest_kotlin["id"],
    "legend": '<span><i style="background:var(--chart-2);height:3px;vertical-align:2px"></i>90-day commits, relative</span><span><i style="box-shadow:0 0 0 2px var(--chart-1) inset"></i>selected</span><span><i style="box-shadow:0 0 0 1px var(--chart-1) inset"></i>direct dependency or user</span>',
}

# Lanes: each semantic domain as a row, each architectural role as a column.
LANE_ROWS = [("workspace", "Workspace"), ("symbol", "Symbol"), ("source", "Source"), ("relation", "Relation"),
             ("traversal", "Traversal"), ("query", "Query"), ("diagnostic", "Diagnostic"), ("change", "Change plan"),
             ("mutation", "Mutation"), ("evidence", "Evidence")]
COLS = ["Contract", "Service", "IntelliJ adapter", "Protocol or store"]


def col(n):
    r = n["role"]
    if r == "CONTRACT":
        return 0
    if r == "SERVICE":
        return 3 if n["dir"].startswith("kotlin/protocol") else 1
    if r.startswith("INTELLIJ") or r == "IDE_READ_ONLY":
        return 2
    return 3


lnodes = []
for cap, label in LANE_ROWS:
    for n in sorted((n for n in mods["nodes"] if n["cap"] == cap), key=lambda n: (col(n), n["id"])):
        lnodes.append({"id": n["id"], "group": cap, "col": col(n)})
lane_ids = {n["id"] for n in lnodes}
ledges = [e for e in medges if e["from"] in lane_ids and e["to"] in lane_ids]
full = [cap for cap, _ in LANE_ROWS if {0, 1, 2} <= {col(n) for n in mods["nodes"] if n["cap"] == cap}]
lanes_layer = {
    "id": "lanes", "label": "Lanes", "columns": COLS,
    "takeaway": f"Semantic domains share one shape: {len(full)} of {len(LANE_ROWS)} have a contract, a service and an IntelliJ adapter of their own.",
    "sub": "Rows are the capability column of gradle/projects.tsv; columns are the role column. A hatched cell means the domain has no module in that role. No engine module depends on an IntelliJ adapter or the Host.",
    "groups": [{"id": c, "label": l} for c, l in LANE_ROWS], "nodes": lnodes, "edges": ledges,
    "edgeWords": ["Depends on", "Used by"], "defaultNode": ":relation:service",
}

NARRATIVE = [
    ("lifecycles", "Lifecycles", None),
    ("compiler", "Compiler flows", "Index searches only nominate candidates; a row exists only after K2 confirms it, and completeness is proved separately."),
    ("data", "Data handling", None),
    ("sessions", "Sessions and seeding", "A new workspace starts warm by borrowing a stopped sibling's index and Gradle model, then proving the model is still current."),
    ("caching", "Caching", "Every cache is tied to the exact inputs or read authority that made it, so a stale entry is rechecked or dropped, never trusted."),
]
layers = [modules_layer, lanes_layer]
for lid, label, takeaway in NARRATIVE:
    path = os.path.join(data_dir, "layers", f"{lid}.json")
    if not os.path.exists(path):
        problems.append(f"{lid}: missing {path}")
        continue
    L = json.load(open(path))
    groups = {g["id"] for g in L["groups"]}
    for n in L["nodes"]:
        if n["group"] not in groups:
            problems.append(f"{lid}/{n['id']}: unknown group {n['group']}")
        ms = []
        for m in n.get("modules", []):
            m = RENAME.get(m, ALIAS.get(m, m))
            if m in mod_by_id:
                ms.append(m)
            else:
                problems.append(f"{lid}/{n['id']}: unknown module {m}")
        n["modules"] = ms
        fs = []
        for f in n.get("files", []):
            if os.path.exists(os.path.join(root, f)):
                fs.append(f)
            else:
                problems.append(f"{lid}/{n['id']}: missing file {f}")
        n["files"] = fs
    ids = {n["id"] for n in L["nodes"]}
    L["edges"] = [e for e in L["edges"] if e["from"] != e["to"]]
    bad = [e for e in L["edges"] if e["from"] not in ids or e["to"] not in ids]
    for e in bad:
        problems.append(f"{lid}: edge {e['from']} -> {e['to']} has an unknown end")
    layers.append({
        "id": lid, "label": label, "takeaway": takeaway or L["takeaway"],
        "sub": "Traced from each owner's guide and source. Use Back and Next, or the arrow keys, to walk the steps in order; links below jump to the same code in other layers.",
        "groups": L["groups"], "nodes": L["nodes"], "edges": [e for e in L["edges"] if e not in bad],
    })

# Connection graph: every step plus every module, with authored, mined and structural edges.
narr = [l for l in layers if l["id"] not in ("modules", "lanes")]
key = lambda lid, nid: f"{lid}|{nid}"
dirs = sorted(((n["dir"].rstrip("/") + "/", n["id"]) for n in mods["nodes"]), key=lambda t: -len(t[0]))
def module_of(path):
    return next((mid for d, mid in dirs if path.startswith(d)), None)
file_steps = {}
for l in narr:
    for n in l["nodes"]:
        for f in n["files"]:
            if os.path.isfile(os.path.join(root, f)):
                file_steps.setdefault(f, set()).add(key(l["id"], n["id"]))


def production(site):
    # Only the main source set is production; test, nativeTest and testFixtures uses do not count.
    return "/src/main/" in site


mined_decls = []
for fname in ("mined.json", "mined-extra.json"):
    p = os.path.join(data_dir, fname)
    if os.path.exists(p):
        for name, v in json.load(open(p)).items():
            for d in v["declarations"]:
                mined_decls.append((name, d))
uses = {}   # (user, used) -> {"n": count, "names": set}
for name, d in mined_decls:
    owners = file_steps.get(d["file"], set())
    for site, c in d["sites"].items():
        if not production(site) or site == d["file"]:
            continue
        users = file_steps.get(site) or ({key("modules", module_of(site))} if module_of(site) else set())
        for u in users:
            for o in owners:
                if u == o:
                    continue
                e = uses.setdefault((u, o), {"n": 0, "names": set()})
                e["n"] += c
                e["names"].add(name)
net_edges = []
for l in narr:
    for e in l["edges"]:
        net_edges.append({"a": key(l["id"], e["from"]), "b": key(l["id"], e["to"]), "t": "flow", "label": e.get("label", "")})
for (u, o), v in sorted(uses.items()):
    net_edges.append({"a": u, "b": o, "t": "uses", "n": v["n"], "label": ", ".join(sorted(v["names"])[:4])})
for f, ks in sorted(file_steps.items()):
    ks = sorted(ks)
    for i, a in enumerate(ks):
        for b in ks[i + 1:]:
            if a.split("|")[0] != b.split("|")[0]:
                net_edges.append({"a": a, "b": b, "t": "same", "label": os.path.basename(f)})
seen_same = set()
net_edges = [e for e in net_edges if e["t"] != "same" or not ((e["a"], e["b"]) in seen_same or seen_same.add((e["a"], e["b"])))]
for l in narr:
    for n in l["nodes"]:
        for m in n["modules"]:
            net_edges.append({"a": key(l["id"], n["id"]), "b": key("modules", m), "t": "in", "label": ""})
for e in medges:
    net_edges.append({"a": key("modules", e["from"]), "b": key("modules", e["to"]), "t": "dep", "label": ""})
# Module-to-module uses: every mined declaration's module, used from another module's production code.
muses = {}
for name, d in mined_decls:
    dm = module_of(d["file"])
    for site, c in d["sites"].items():
        sm = module_of(site)
        if not dm or not sm or sm == dm or not production(site):
            continue
        e = muses.setdefault((sm, dm), {"n": 0, "names": set()})
        e["n"] += c
        e["names"].add(name)
for (sm, dm), v in sorted(muses.items()):
    net_edges.append({"a": key("modules", sm), "b": key("modules", dm), "t": "uses", "n": v["n"], "label": ", ".join(sorted(v["names"])[:3])})
mod_in = {}
for (sm, dm), v in muses.items():
    mod_in.setdefault(dm, [0, set()])
    mod_in[dm][0] += v["n"]
    mod_in[dm][1].add(sm)
step_uses = [e for e in net_edges if e["t"] == "uses" and not e["a"].startswith("modules|")]
cross = [e for e in step_uses if e["a"].split("|")[0] != e["b"].split("|")[0]]
total_mined = sum(e["n"] for e in step_uses)
# Mined uses inside one layer also show in that layer's own view.
for l in narr:
    have = {(e["from"], e["to"]) for e in l["edges"]}
    for e in step_uses:
        la, ia = e["a"].split("|", 1)
        lb, ib = e["b"].split("|", 1)
        if la == lb == l["id"] and (ia, ib) not in have:
            l["edges"].append({"from": ia, "to": ib, "label": f"uses {e['n']}×", "kind": "uses"})
version_path = os.path.join(data_dir, "kast-version.txt")
if not os.path.exists(version_path):
    sys.exit("MISSING_DATA: data/kast-version.txt is absent; run docs/project-map/mine.py to record it")
version = open(version_path).read().strip()
network = {
    "id": "connections", "label": "Connections",
    "takeaway": f"Kast confirms {total_mined:,} uses between {len(step_uses)} pairs of steps; {len(cross)} pairs cross from one layer into another.",
    "sub": f"Every step of the five traced layers; turn on Modules to add the {len(module_ids)} Gradle modules. Uses were mined with kast find on Kast {version} over the declarations of each cited file, production code only. Blue marks the 30 heaviest uses across layers. Drag a node, click it for its neighborhood, or find a path between two steps.",
    # Flow, lives-in and dependency edges are rebuilt in the page from the layers themselves.
    "edges": [e for e in net_edges if e["t"] in ("uses", "same")],
}
most_used = max(mod_in.items(), key=lambda kv: kv[1][0])
modules_layer["takeaway"] = (f"{most_used[0]} is the most used module: Kast confirms {most_used[1][0]:,} uses of it from "
                             f"{len(most_used[1][1])} other modules, while {ranked[0]['id']} changed most in 90 days.")
modules_layer["sub"] = (f"{len(module_ids)} modules joined by {len(medges)} Gradle dependencies and {len(muses)} module pairs with Kast-confirmed uses, "
                        "counted over the declarations the map cites, production code only. Node size is 90-day commits; color is the area of the build.")
for l in narr:
    l["edges"] = [e for e in l["edges"] if e.get("kind") != "uses"]
miss = [(e["a"], e["b"]) for e in net_edges if not all(x.split("|", 1)[1] in {n["id"] for n in next(l for l in layers if l["id"] == x.split("|")[0])["nodes"]} for x in (e["a"], e["b"]))]
problems += [f"network edge with unknown end {m}" for m in miss[:10]]
print(f"network: {len(net_edges)} edges; uses {len(step_uses)} step pairs ({len(cross)} cross-layer), {total_mined} uses")

data = {"layers": layers, "moduleIds": module_ids, "network": network}
gz = bytearray(gzip.compress(json.dumps(data, separators=(",", ":")).encode(), 9, mtime=0))
# Python versions write different OS bytes into the gzip header; fix it to 255, "unknown", so the page is reproducible.
gz[9] = 255
packed = base64.b64encode(bytes(gz)).decode()
page_file = lambda name: open(os.path.join(here, "page", name)).read()
template = page_file("template.html").replace("/*SCRIPT*/", page_file("script.js"))
if docs_page:
    template = template.replace("<head>", f"<head>\n<style>\n{page_file('tokens.css')}</style>\n<script>\n{page_file('frame.js')}</script>", 1)
else:
    npx = shutil.which("npx")
    if not npx:
        sys.exit("MISSING_TOOL: npx is not on PATH; it runs esbuild to minify the page")

    def minify(src, loader):
        r = subprocess.run([npx, "--yes", "esbuild", f"--loader={loader}", "--minify"], input=src, capture_output=True, text=True)
        if r.returncode != 0:
            sys.exit(f"MINIFY_FAILED ({loader}): {r.stderr[-800:]}")
        return r.stdout.strip()

    template = re.sub(r"<style>(.*?)</style>", lambda m: "<style>" + minify(m.group(1), "css") + "</style>", template, count=1, flags=re.S)
    template = re.sub(r"<script>(.*?)</script>", lambda m: "<script>" + minify(m.group(1), "js") + "</script>", template, count=1, flags=re.S)
html = template.replace("/*DATA*/", packed)
if docs_page:
    # Mintlify serves no HTML files, so the page travels inside the MDX as one JSON string.
    # Escaping "<" keeps any "</script>" or MDX tag from closing the expression early.
    html = open(os.path.join(here, "page", "page.mdx")).read().replace("/*SRCDOC*/", json.dumps(html).replace("<", "\\u003c"))
os.makedirs(os.path.dirname(out), exist_ok=True)
open(out, "w").write(html)
print(f"{len(layers)} layers, {sum(len(l['nodes']) for l in layers)} nodes, {len(html) // 1024} KB")
for l in layers:
    print(f"  {l['id']}: {len(l['nodes'])} nodes, {len(l['edges'])} edges | {l['takeaway']}")
print(f"{len(problems)} problems")
for p in problems:
    print("  " + p)
