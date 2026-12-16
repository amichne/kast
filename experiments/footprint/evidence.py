"""Extract bounded counters from the disposable store. Never copy raw IDE or build logs."""

import json
import re
import sys
from pathlib import Path


def idea_log(file):
    # IntelliJ rotates at around 10 MB. A sustained read can span several files.
    files = sorted(
        file.parent.glob("idea.[0-9]*.log"),
        key=lambda path: int(path.name.split(".")[1]),
        reverse=True,
    )
    return "".join(p.read_text(errors="replace") for p in [*files, file])


def log_volume(text):
    counts = {}
    for line in text.splitlines(keepends=True):
        for marker in (
            "kast_semantic_read",
            "kast_native_call",
            "kast_transport",
            "kast_semantic_phase",
            "kast_project_inspection",
        ):
            if " - " + marker + " " in line:
                entry = counts.setdefault(marker, {"lines": 0, "bytes": 0})
                entry["lines"] += 1
                entry["bytes"] += len(line.encode())
                break
    return counts


def criteria(text, store):
    # Restrict output to JVM compatibility inputs that cannot contain project properties or credentials.
    home = re.search(r"javaHome=([^,\]]+)", text)
    options = re.search(r"daemonOpts=([^\]\n]+)", text)
    if not home or not options:
        return {}
    java = Path(home[1])
    kind = "environment"
    if store / "shared/jdks" in java.parents:
        kind = "shared-jbr"
    elif store / "runtimes" in java.parents:
        kind = "bundled-jbr"
    args = options[1].split(",")
    known = [
        arg
        for arg in args
        if re.fullmatch(
            r"-X(?:m[sx]\d+[mMgG]|X:(?:MaxMetaspaceSize=\d+[mMgG]|[+-]HeapDumpOnOutOfMemoryError))"
            r"|-D(?:user\.(?:country|language|variant)|file\.encoding)(?:=[A-Za-z0-9_.-]{0,16})?",
            arg,
        )
    ]
    return {
        "java_home": kind,
        "options": known,
        "other_options": len(args) - len(known),
    }


def kotlin_lifecycle(log):
    # Only logs from this trial's private Host tmp directory. The developer compiler has its own lifetime.
    text = log.read_text(errors="replace")
    stamp = r"^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}) \[compiler\] INFO: "
    return {
        "no_clients": re.findall(stamp + "No more clients left", text, re.MULTILINE),
        "shutdown": re.findall(stamp + "Shutdown complete", text, re.MULTILINE),
        "log_bytes": log.stat().st_size,
    }


def extract(base):
    store = base / "home/.local/share/kast-workspaces"
    daemons = []
    owned = store / "shared/gradle"
    for log in sorted(
        list(owned.glob("daemon/*/daemon-*.out.log"))
        + list(base.glob("developer-gradle/daemon/*/daemon-*.out.log"))
        + list(store.glob("containers/*/state/home/.gradle/daemon/*/daemon-*.out.log"))
    ):
        text = log.read_text(errors="replace")
        daemons.append(
            {
                "owner": "kast" if store in log.parents else "developer",
                "pid": int(log.name.split("-")[1].split(".")[0]),
                "criteria": criteria(text, store),
                "heap": re.findall(r"-Xmx(\d+[mg])", text)[:1],
                "java": re.findall(r"javaVersion=(\d+)", text)[:1],
                "idle_ms": re.findall(r"idleTimeout=(\d+)", text)[:1],
                "idle": re.findall(
                    r"^(\S+) .*Marking the daemon as idle,", text, re.MULTILINE
                ),
                "expired": re.findall(
                    r"^(\S+) .*Marking daemon stopped due to after being idle",
                    text,
                    re.MULTILINE,
                ),
                "memory_pressure": "reclaim system physical memory" in text,
                "stop_when_idle": "Starting executing command: StopWhenIdle" in text,
                "builds": text.count("Starting executing command: Build"),
            }
        )
    projects = {}
    for parent in [store / "containers", *base.glob("*-containers")]:
        logs = [
            *parent.glob("*/state/log/idea.log"),
            *parent.glob("*/generations/*/state/log/idea.log"),
        ]
        for log in sorted(logs):
            text = idea_log(log)
            counts = [
                json.loads(p.read_text())["projectIndexingActivityHistory"]["fileCount"]
                for p in log.parent.glob("indexing-diagnostic/*/diagnostic-*.json")
            ]
            projects.setdefault(parent.name, []).append(
                {
                    "generation": "upgraded"
                    if "generations" in log.parts
                    else "initial",
                    "log_bytes": len(text.encode()),
                    "log_markers": log_volume(text),
                    "page_cache_limits": sorted(
                        {
                            int(v)
                            for v in re.findall(r"FilePageCache: (\d+) bytes", text)
                        }
                    ),
                    "indexed": sum(
                        c.get("numberOfFilesIndexedWithLoadingContent", 0)
                        for c in counts
                    ),
                    "scanned": sum(c.get("numberOfScannedFiles", 0) for c in counts),
                    "reuse": re.findall(
                        r"kast_managed_import_reuse outcome=(\w+)", text
                    ),
                    "shutdown": re.findall(
                        r'kast_host_idle .*?"outcome":"(\w+)"', text
                    ),
                    "scripting_errors": text.count(
                        "NoClassDefFoundError: org/jetbrains/kotlin/extensions/CollectAdditionalSourcesExtension"
                    ),
                    "import_success": text.count(
                        'kast_workspace_import {"stage":"IMPORT_CALLBACK","outcome":"SUCCEEDED"'
                    ),
                }
            )
    compiler = [
        kotlin_lifecycle(path)
        for path in sorted(store.glob("containers/*/state/tmp/kotlin-daemon.*.log"))
    ]
    (base / "data/evidence.json").write_text(
        json.dumps(
            {"daemons": daemons, "projects": projects, "compiler": compiler}, indent=2
        )
        + "\n"
    )


if __name__ == "__main__":
    for path in sys.argv[1:]:
        extract(Path(path))
