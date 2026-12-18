#!/usr/bin/env python3
"""Write data/modules.json: each module, its project dependencies, main Kotlin files and recent commits.

Modules are the rows of gradle/projects.tsv that are not parents, plus four directories outside the JVM build.
Commits are counted in the 30 and 90 days before the HEAD commit, by each file's current location.
"""

import datetime
import json
import os
import re
import subprocess
import sys
from collections import defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
OUTSIDE = [
    (":agent-tools", "agent-tools", "agent", "AGENT_TOOLS"),
    (":build-logic", "build-logic", "build", "BUILD"),
    (":control-go", "control-go", "control", "GO_CONTROL"),
    (":packaging", "packaging", "distribution", "PACKAGING"),
]


def git(*args: str) -> str:
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True, check=True).stdout


rows = [line.split("\t") for line in (ROOT / "gradle/projects.tsv").read_text().splitlines()[1:] if line.strip()]
mods = [(r[1], r[2], r[3], r[4]) for r in rows if r[0] != "parent"] + OUTSIDE
kotlin_dirs = {mid: d for mid, d, _, _ in mods if (mid, d) not in {(o[0], o[1]) for o in OUTSIDE}}

# Package prefix per Kotlin module: the common prefix of its main source package directories.
prefixes = {}
for mid, d in kotlin_dirs.items():
    base = ROOT / d / "src/main/kotlin"
    dirs = {os.path.relpath(dp, base) for dp, _, fs in os.walk(base) if any(f.endswith(".kt") for f in fs)}
    if not dirs:
        continue
    common = []
    for seg in zip(*(x.split(os.sep) for x in dirs)):
        if any(s != seg[0] for s in seg):
            break
        common.append(seg[0])
    prefixes[mid] = "/".join(common)
by_prefix = sorted(prefixes.items(), key=lambda kv: -len(kv[1]))

# Exact ownership: the path after `/kotlin/` (package path and file name) maps to the module that holds it now.
by_file = {}
for mid, d in kotlin_dirs.items():
    for source_set in ("main", "test", "testFixtures"):
        base = ROOT / d / "src" / source_set / "kotlin"
        for dp, _, fs in os.walk(base):
            for f in fs:
                if f.endswith(".kt"):
                    by_file.setdefault(os.path.relpath(os.path.join(dp, f), base), mid)

head = git("log", "-1", "--format=%H %cs").split()
revision, as_of = head[0], datetime.date.fromisoformat(head[1])
since = (as_of - datetime.timedelta(days=90)).isoformat()
log = git("log", revision, f"--since={since}", "--format=@@%h %cs", "--name-only", "-M")
c30, c90 = defaultdict(set), defaultdict(set)
sha, date = "", as_of
for line in log.splitlines():
    if line.startswith("@@"):
        sha, ds = line[2:].split(" ")
        date = datetime.date.fromisoformat(ds)
        continue
    if not line:
        continue
    hit = next((mid for mid, d, _, _ in OUTSIDE if line.startswith(d + "/")), None)
    # Go Control moved into control-go/ recently; earlier Go sources count by extension.
    if line.endswith((".go", "go.mod")):
        hit = ":control-go"
    if hit is None and "/kotlin/" in line:
        tail = line.split("/kotlin/", 1)[1]
        hit = by_file.get(tail) or next((mid for mid, p in by_prefix if tail.startswith(p + "/")), None)
    if hit:
        c90[hit].add(sha)
        if (as_of - date).days <= 30:
            c30[hit].add(sha)

nodes, edges = [], []
for mid, d, cap, role in mods:
    build = ROOT / d / "build.gradle.kts"
    deps = sorted(set(re.findall(r'project\("(:[^"]+)"\)', build.read_text()))) if build.exists() else []
    main_files = sum(1 for _, _, fs in os.walk(ROOT / d / "src/main") for f in fs if f.endswith(".kt"))
    nodes.append({"id": mid, "dir": d, "cap": cap, "role": role, "c30": len(c30[mid]), "c90": len(c90[mid]), "mainFiles": main_files})
    edges += [[mid, dep] for dep in deps if dep != mid]

out = HERE / "data/modules.json"
out.write_text(json.dumps({"asOf": as_of.isoformat(), "revision": revision, "nodes": nodes, "edges": edges}, indent=1) + "\n")
print(f"{len(nodes)} modules, {len(edges)} dependencies, commits up to {as_of} -> {out.relative_to(ROOT)}", file=sys.stderr)
