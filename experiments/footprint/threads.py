"""Passive per-thread CPU deltas for an existing idle interval in a running trial."""

import argparse
import collections
import json
import os
import time
from pathlib import Path

from meter import counters
from probe import watches


def threads(pid):
    observed = {}
    for task in Path(f"/proc/{pid}/task").glob("*"):
        try:
            name, info = (task / "stat").read_text().rsplit(")", 1)
            fields = info.split()
            switches = {
                k.rstrip(":"): int(v)
                for k, v in (
                    line.split()
                    for line in (task / "status").read_text().splitlines()
                    if line.startswith(
                        ("voluntary_ctxt_switches:", "nonvoluntary_ctxt_switches:")
                    )
                )
            }
            observed[(task.name, fields[19])] = (
                name.split("(", 1)[1],
                {
                    "ticks": int(fields[11]) + int(fields[12]),
                    "user_ticks": int(fields[11]),
                    "system_ticks": int(fields[12]),
                    **switches,
                },
            )
        except (FileNotFoundError, ProcessLookupError):
            continue
    return observed


def thread_delta(start, end):
    totals = collections.defaultdict(collections.Counter)
    for key, (name, after) in end.items():
        before = start.get(key, ("", {}))[1]
        for counter, value in after.items():
            delta = value - before.get(counter, 0)
            if delta:
                totals[counter][name] += delta
    return {"ticks": {}, **totals}


def process_io(pid):
    try:
        return counters(Path(f"/proc/{pid}/io"))
    except (FileNotFoundError, ProcessLookupError):
        return {}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--seconds", type=int, default=60)
    args = parser.parse_args()
    data = args.directory / "data"
    (ready,) = [
        row
        for row in map(json.loads, (data / "events.jsonl").read_text().splitlines())
        if row["name"] == "ready"
    ]
    before = {p["pid"]: threads(p["pid"]) for p in ready["processes"]}
    io_start = {pid: process_io(pid) for pid in before}
    start = time.monotonic()
    time.sleep(args.seconds)
    results = []
    for p in ready["processes"]:
        pid = p["pid"]
        if not Path(f"/proc/{pid}").exists():
            continue
        fields = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
        if int(fields[19]) != p["start"]:
            continue
        io_end = process_io(pid)
        io_delta = {k: io_end[k] - v for k, v in io_start[pid].items() if k in io_end}
        results.append(
            {
                "role": p["role"],
                "io": io_delta,
                "inotify": watches(pid),
                **thread_delta(before[pid], threads(pid)),
            }
        )
    (data / "threads.json").write_text(
        json.dumps(
            {
                "seconds": time.monotonic() - start,
                "hz": os.sysconf("SC_CLK_TCK"),
                "results": results,
            },
            indent=2,
        )
        + "\n"
    )


if __name__ == "__main__":
    main()
