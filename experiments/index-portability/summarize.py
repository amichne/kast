"""Summarize IntelliJ indexing diagnostics for one Kast workspace run.

Usage: python3 -I summarize.py DIAGNOSTIC_DIR LABEL OUTPUT_JSON

DIAGNOSTIC_DIR is a workspace state's `log/indexing-diagnostic` directory. Every session file is read, because a run
has a project-open scan and a later scan after the Gradle import. Files queued for indexing are grouped by provider
class (JDK, library, module, other), the measure that says whether dependency indexes survived.
"""

import json
import pathlib
import sys
from collections import Counter


def provider_class(name: str) -> str:
    if name.startswith("Library "):
        return "library"
    if name.startswith("JDK "):
        return "jdk"
    if name.startswith("Module "):
        return "module"
    return "other"


def summarize(directory: pathlib.Path, label: str) -> dict:
    sessions = []
    scanned = Counter()
    queued = Counter()
    providers = Counter()
    indexed_total = 0
    for path in sorted(directory.rglob("diagnostic-*.json")):
        history = json.loads(path.read_text()).get("projectIndexingActivityHistory", {})
        times = history.get("times", {})
        statistics = history.get("scanningStatistics")
        session = {
            "file": path.name,
            "reason": times.get("scanningReason"),
            "type": times.get("scanningType"),
            "start": times.get("updatingStart"),
            "end": times.get("updatingEnd"),
            "wallSeconds": round(times.get("totalWallTimeWithPauses", 0) / 1e9, 1),
            "dumbSeconds": round(times.get("dumbWallTimeWithPauses", 0) / 1e9, 1),
            "fileCount": history.get("fileCount"),
        }
        if statistics is not None:
            session["kind"] = "scan"
            for entry in statistics:
                name = entry.get("providerName", "")
                kind = provider_class(name)
                scanned[kind] += entry.get("numberOfScannedFiles", 0)
                count = entry.get("numberOfFilesForIndexing", 0)
                queued[kind] += count
                if count:
                    providers[name[:160]] += count
        else:
            session["kind"] = "index"
            indexed_total += sum(p.get("totalNumberOfIndexedFiles", 0) for p in history.get("fileProviderStatistics", []))
        sessions.append(session)
    return {
        "label": label,
        "sessions": sessions,
        "scannedByClass": dict(scanned),
        "queuedByClass": dict(queued),
        "indexedTotal": indexed_total,
        "topQueuedProviders": providers.most_common(25),
    }


def main() -> int:
    if len(sys.argv) != 4:
        print("usage: summarize.py DIAGNOSTIC_DIR LABEL OUTPUT_JSON", file=sys.stderr)
        return 2
    directory = pathlib.Path(sys.argv[1])
    if not directory.is_dir():
        print(f"MISSING_DIAGNOSTICS: {directory} is not a directory", file=sys.stderr)
        return 2
    summary = summarize(directory, sys.argv[2])
    if not summary["sessions"]:
        print(f"MISSING_DIAGNOSTICS: no diagnostic-*.json under {directory}", file=sys.stderr)
        return 2
    pathlib.Path(sys.argv[3]).write_text(json.dumps(summary, indent=2))
    print(f"## {summary['label']}")
    print(f"- queued by class: {summary['queuedByClass']}")
    print(f"- scanned by class: {summary['scannedByClass']}")
    print(f"- indexed total: {summary['indexedTotal']}")
    for session in summary["sessions"]:
        print(
            f"- {session['kind']} {session['type'] or ''} {session['start']} wall={session['wallSeconds']}s "
            f"dumb={session['dumbSeconds']}s {json.dumps(session['fileCount'])}"
        )
    print("- top queued providers:")
    for name, count in summary["topQueuedProviders"][:10]:
        print(f"  - {count} {name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
