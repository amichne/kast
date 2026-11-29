"""Use the E9 javap parser on ktfmt main and test classes; emit JVM identities only."""
from __future__ import annotations

import json
import hashlib
import re
import sys
import xml.etree.ElementTree as ET
from dataclasses import astuple
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from callsite_oracle import javap, parse_javap


def snapshots(root: Path, tasks: list[dict]) -> dict:
    methods = []
    for scope in ("main", "test"):
        source = f"core/src/{scope}/kotlin"
        classes = root / f"core/build/classes/kotlin/{scope}"
        if not any(classes.rglob("*.class")):
            raise ValueError(f"Missing {scope} classes")
        def lines(path: str) -> int:
            file = root / path
            return len(file.read_text().splitlines()) if file.is_file() else 0
        methods.extend(parse_javap(javap(classes), source, lines))
    tests = []
    unsuccessful = 0
    for path in sorted((root / "core/build/test-results/test").glob("TEST-*.xml")):
        suite = ET.parse(path).getroot()
        for case in suite.findall("testcase"):
            if any(case.find(tag) is not None for tag in ("skipped", "failure", "error")):
                unsuccessful += 1
            tests.append([case.attrib["classname"], case.attrib["name"]])
    if not tests:
        raise ValueError("No module tests recorded")
    result = {"tests": {"count": len(tests), "sha256": hashlib.sha256(
        json.dumps(sorted(tests)).encode()).hexdigest()}}
    if unsuccessful:
        result["tests"]["unsuccessful"] = unsuccessful
    for task in tasks:
        pattern = re.compile(
            f"(?:{re.escape(task['name'])}|{re.escape(task['to'])})"
            r"(?:\$default|\$ktfmt|-[A-Za-z0-9_]+)?$"
        )
        family = {m.identity for m in methods if pattern.fullmatch(m.identity.name) or (
            task.get("localPeer") == m.identity.name and m.path == task["file"]
        )}
        sites = []
        for m in methods:
            if m.identity.name.startswith("access$"):
                continue
            for pos, (target, line) in enumerate(m.calls):
                if target not in family and not (
                    task.get("includeExternalPeers") and pattern.fullmatch(target.name)
                ):
                    continue
                if m.identity in family and m.identity.name == target.name + "$default":
                    continue
                sites.append(dict(path=m.path, caller=astuple(m.identity), pos=pos,
                                  target=astuple(target), line=line))
        result[task["id"]] = {"methods": [astuple(i) for i in sorted(family)], "sites": sites}
    return result


if __name__ == "__main__":
    cases = json.loads(Path(__file__).with_name("change-cases.json").read_text())["cases"]
    selected = [t for t in cases if len(sys.argv) == 2 or t["id"] == sys.argv[2]]
    if not selected:
        raise SystemExit("Unknown task")
    print(json.dumps(snapshots(Path(sys.argv[1]), selected)))
