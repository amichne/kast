"""Allocated bytes by owner and byte-identical files. Read only a stopped trial."""

import argparse
import hashlib
import json
import stat
from collections import Counter, defaultdict
from pathlib import Path


def owner(path):
    text = "/" + path.as_posix()
    for pattern, group in [
        ("/host/jbr/", "bundled_jbr"),
        ("/host/plugins/", "ide_plugins"),
        ("/host/lib/", "ide_libraries"),
        ("/components/plugins/", "runtime_plugin"),
        ("/shared/jdks/", "gradle_jbr"),
        ("/shared/seeds/", "seeds"),
        ("/state/system/index/", "index"),
        ("/state/system/caches/", "caches"),
        ("/state/system/kast-projects/", "project_settings"),
        ("/state/system/projects/", "project_data"),
        ("/state/home/", "profile"),
        ("/containers/", "workspace_other"),
        ("/.kast-downloads/", "downloads"),
        ("/runtimes/", "runtime_other"),
        ("/.local/", "control"),
    ]:
        if pattern in text and (pattern != "/.local/" or "/shared/gradle/" not in text):
            return group
    for root, label in (
        ("/shared/gradle/", "kast"),
        ("/developer-gradle/", "developer"),
    ):
        if root in text:
            for pattern, kind in [
                ("/kast-read-only/", "snapshot"),
                ("/modules-2/", "modules"),
                ("/transforms/", "transforms"),
                ("/wrapper/", "distributions"),
            ]:
                if pattern in text:
                    return label + "_" + kind
            return label + "_other"
    raise ValueError("unexpected root")


def domains(path, group):
    # Each comparison is independent. A JBR file can match the other runtime and the SDK.
    parts = path.parts
    if "runtimes" in parts:
        yield "runtimes", parts[parts.index("runtimes") + 1]
    if group in ("index", "caches", "project_data", "project_settings", "profile"):
        yield group, parts[: parts.index("state")]
    if group in ("bundled_jbr", "gradle_jbr"):
        yield "jdk", group
    if group in ("kast_snapshot", "kast_modules"):
        yield "snapshot_modules", group
    if group.startswith(("developer_", "kast_")):
        yield "gradle_homes", group.split("_")[0]


def inventory(base):
    seen = set()
    allocated = Counter()
    logical = Counter()
    candidates = defaultdict(list)
    for root in (base / "home/.local", base / "developer-gradle"):
        for path in root.rglob("*"):
            st = path.lstat()
            inode = st.st_dev, st.st_ino
            if inode in seen or not stat.S_ISREG(st.st_mode):
                continue
            seen.add(inode)
            group = owner(path.relative_to(base))
            allocated[group] += st.st_blocks * 512
            logical[group] += st.st_size
            if st.st_size:
                candidates[st.st_size].append((path, group))
    matching = Counter()
    cross = Counter()
    for size, files in candidates.items():
        if len(files) < 2:
            continue
        matches = defaultdict(list)
        for path, group in files:
            with path.open("rb") as content:
                matches[hashlib.file_digest(content, "sha256").digest()].append(
                    (path.relative_to(base), group)
                )
        for copies in matches.values():
            if len(copies) > 1:
                groups = {group for _, group in copies}
                matching["+".join(sorted(groups))] += (len(copies) - 1) * size
                owners = defaultdict(set)
                for path, group in copies:
                    for category, identity in domains(path, group):
                        owners[category].add(identity)
                for category, items in owners.items():
                    cross[category] += (len(items) - 1) * size
    return {
        "allocated": allocated,
        "logical": logical,
        "identical_logical": matching,
        "matched_across": cross,
        "files": len(seen),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    (args.directory / "data/storage.json").write_text(
        json.dumps(inventory(args.directory), indent=2) + "\n"
    )
