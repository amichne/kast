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
    # Each inode keeps every path that names it, so the result does not depend on traversal order.
    links = defaultdict(list)
    status = {}
    for root in (base / "home/.local", base / "developer-gradle"):
        for path in root.rglob("*"):
            st = path.lstat()
            if not stat.S_ISREG(st.st_mode):
                continue
            inode = st.st_dev, st.st_ino
            relative = path.relative_to(base)
            links[inode].append((relative, owner(relative)))
            status[inode] = st
    allocated = Counter()
    logical = Counter()
    candidates = defaultdict(list)
    for inode, paths in links.items():
        paths.sort()
        st = status[inode]
        # A linked file uses its bytes once, under the first of its paths.
        group = paths[0][1]
        allocated[group] += st.st_blocks * 512
        logical[group] += st.st_size
        if st.st_size:
            candidates[st.st_size].append(paths)
    matching = Counter()
    cross = Counter()
    for size, files in candidates.items():
        if len(files) < 2:
            continue
        matches = defaultdict(list)
        for paths in files:
            with (base / paths[0][0]).open("rb") as content:
                matches[hashlib.file_digest(content, "sha256").digest()].append(paths)
        for copies in matches.values():
            if len(copies) > 1:
                groups = {group for paths in copies for _, group in paths}
                matching["+".join(sorted(groups))] += (len(copies) - 1) * size
                owners = defaultdict(set)
                for paths in copies:
                    for path, group in paths:
                        for category, identity in domains(path, group):
                            owners[category].add(identity)
                for category, items in owners.items():
                    # Hard links already share their bytes, so only another inode is a duplicate.
                    cross[category] += (min(len(items), len(copies)) - 1) * size
    return {
        "allocated": allocated,
        "logical": logical,
        "identical_logical": matching,
        "matched_across": cross,
        "files": len(links),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    (args.directory / "data/storage.json").write_text(
        json.dumps(inventory(args.directory), indent=2) + "\n"
    )
