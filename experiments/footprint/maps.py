"""Read the PSS of mapped files without exposing their names."""

import json
import re
import stat
import sys
from collections import Counter
from pathlib import Path


def mapping(path):
    for prefix, kind in (
        ("/state/system/index/", "indexes"),
        ("/state/system/", "system"),
        ("/state/home/", "profile"),
        ("/jbr/", "jbr"),
        ("/shared/jdks/", "project_jbr"),
        ("/components/plugins/", "kast_plugin"),
        ("/host/plugins/", "plugins"),
        ("/host/lib/", "platform"),
        ("/gradle/", "gradle"),
    ):
        if prefix in path:
            return kind
    if path.endswith("/lib/modules"):
        return "other_jdk_image"
    return "other_file" if path.startswith("/") else "anonymous"


def details(pid):
    proc = Path(f"/proc/{pid}")
    pss = Counter()
    for line in (proc / "smaps").read_text().splitlines():
        if re.match(r"^[0-9a-f]+-", line):
            fields = line.split(maxsplit=5)
            kind = mapping(fields[5] if len(fields) > 5 else "")
        elif line.startswith("Pss:"):
            pss[kind] += int(line.split()[1])
    watches = 0
    for fd in (proc / "fdinfo").glob("*"):
        try:
            watches += fd.read_text().count("inotify wd:")
        except FileNotFoundError:
            continue
    deleted = {}
    for handle in (proc / "fd").glob("*"):
        try:
            info = handle.stat()
        except (FileNotFoundError, ProcessLookupError, PermissionError):
            continue
        if stat.S_ISREG(info.st_mode) and not info.st_nlink:
            deleted[info.st_dev, info.st_ino] = info.st_blocks * 512
    return {
        "pid": pid,
        "mappings": pss,
        "inotify": watches,
        "open_unlinked_files": len(deleted),
        "open_unlinked_bytes": sum(deleted.values()),
    }


if __name__ == "__main__":
    print(json.dumps([details(int(pid)) for pid in sys.argv[1:]]))
