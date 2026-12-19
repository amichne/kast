#!/usr/bin/env python3
"""Mine compiler-confirmed uses of the declarations in every Kotlin file the layers cite.

The first pass asks `kast find` for each file's own name. The second pass covers files whose name is not a
declaration, through their non-private top-level declarations. Both passes resume: names already mined are skipped,
and names whose files are no longer cited are dropped and mined again. Delete data/mined.json and
data/mined-extra.json to mine again from scratch.
"""

import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
DATA = HERE / "data"
BATCH = 12
TOP = re.compile(
    r"^(?:(?:public|internal)\s+)?(?:(?:sealed|data|enum|value|abstract|open|inline|suspend|fun|annotation)\s+)*"
    r"(?:class|interface|object|fun|typealias)\s+(?:<[^>]*>\s*)?(?:[A-Za-z_][\w.]*\.)?([A-Za-z_]\w*)",
    re.M,
)

kast = shutil.which("kast")
if not kast:
    sys.exit("MISSING_TOOL: kast is not on PATH; install it with install.sh")
# The page names the Kast version that mined its uses.
(DATA / "kast-version.txt").write_text(subprocess.run([kast, "--version"], capture_output=True, text=True, check=True).stdout)



def proven(document: dict) -> bool:
    """Whether a kast find answer, or one of its declarations, states that its completeness is complete."""
    return (document.get("completeness") or {}).get("state") == "COMPLETE"

def mine(wanted: dict[str, set[str]], path: Path) -> None:
    mined = json.loads(path.read_text()) if path.exists() else {}
    # Drop names no file cites any more, and names whose mined files were renamed, so they are mined again.
    mined = {n: doc for n, doc in mined.items()
             if n in wanted and "error" not in doc and all(d["file"] in wanted[n] for d in doc.get("declarations", []))}
    todo = [n for n in sorted(wanted) if n not in mined]
    print(f"{path.name}: {len(wanted)} names, {len(todo)} to mine", file=sys.stderr)
    for i in range(0, len(todo), BATCH):
        names = todo[i : i + BATCH]
        r = subprocess.run([kast, "find", *names, "--json", "--max-uses", "all", "--max-declarations", "30"],
                           cwd=ROOT, capture_output=True, text=True)
        if r.returncode not in (0, 10):
            sys.exit(f"kast find failed (exit {r.returncode}): {(r.stderr or r.stdout)[-400:]}")
        for line in r.stdout.splitlines():
            if not line.strip().startswith("{"):
                continue
            doc = json.loads(line)
            name = doc.get("name")
            if name not in names:
                continue
            # The map stores its own sites index. Only the find response calls it uses.
            keep = [{"file": d["at"].rsplit(":", 1)[0], "complete": proven(d), "sites": d.get("uses", {})}
                    for d in doc.get("declarations", []) if d.get("at", "").rsplit(":", 1)[0] in wanted[name]]
            mined[name] = {"complete": proven(doc), "declarations": keep, "rejection": doc.get("rejected")}
        missing = sorted(set(names) - mined.keys())
        if missing:
            sys.exit(f"kast find returned no result for {', '.join(missing)}")
        path.write_text(json.dumps(mined, indent=1) + "\n")
        print(f"  batch {i // BATCH + 1}: exit {r.returncode}", file=sys.stderr)


files = {f for p in (DATA / "layers").glob("*.json") for n in json.loads(p.read_text())["nodes"]
         for f in n.get("files", []) if f.endswith(".kt")}
by_name: dict[str, set[str]] = {}
for f in sorted(files):
    by_name.setdefault(Path(f).stem, set()).add(f)
mine(by_name, DATA / "mined.json")

first = json.loads((DATA / "mined.json").read_text())
extra: dict[str, set[str]] = {}
for name, fs in by_name.items():
    if first.get(name, {}).get("declarations"):
        continue
    for f in fs:
        for m in TOP.finditer((ROOT / f).read_text()):
            extra.setdefault(m.group(1), set()).add(f)
mine(extra, DATA / "mined-extra.json")
