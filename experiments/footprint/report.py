"""One CSV row per trial and phase. Check evidence first and retain the compressed raw traces."""

from __future__ import annotations

import argparse
import csv
import itertools
import json
import math
import re
import sys
from collections import defaultdict
from pathlib import Path
from statistics import median

from check import check, open_samples

ROLES = (
    "host",
    "coordinator",
    "gradle",
    "kotlin",
    "watcher",
    "worker",
    "cli",
    "control",
    "recipe",
    "wrapper",
    "other",
)
MIB = 1024 * 1024


def gc_totals(path):
    # Only summaries with an elapsed duration. The gc,start log also says "Pause".
    duration = None
    automatic = []
    explicit = []
    shrinking = []
    periodic = []
    kinds = []
    for line in path.read_text().splitlines():
        end = re.match(r"^\[([0-9.]+)s\]\[gc,exit", line)
        if end:
            duration = float(end[1])
        match = re.search(r"GC\(\d+\) Pause (\w+) .*?([0-9.]+)ms$", line)
        if match:
            kinds.append(match[1])
            ms = float(match[2])
            if "(Diagnostic Command)" in line:
                explicit.append(ms)
            else:
                automatic.append(ms)
                if "(JBR shrinking GC)" in line:
                    shrinking.append(ms)
                if "(G1 Periodic Collection)" in line:
                    periodic.append(ms)
    return {
        "uptime_s": duration,
        "pauses": len(kinds),
        "young": kinds.count("Young"),
        "full": kinds.count("Full"),
        "total_ms": sum(automatic) + sum(explicit),
        "max_ms": max(automatic + explicit, default=0),
        "excluding_probe_ms": sum(automatic),
        "excluding_probe_max_ms": max(automatic, default=0),
        "excluding_probe_per_minute": 60 * len(automatic) / duration
        if duration
        else None,
        "diagnostic_count": len(explicit),
        "diagnostic_ms": sum(explicit),
        "shrinking_count": len(shrinking),
        "shrinking_ms": sum(shrinking),
        "periodic_count": len(periodic),
        "periodic_ms": sum(periodic),
    }


def resident_cost(series):
    """Trapezoidal integral of simultaneous PSS, in MiB seconds."""
    values = [(s["t"], sum(p["pss"] for p in s["processes"])) for s in series]
    return sum(
        (t1 - t0) * (start + end) / (2 * 1024)
        for (t0, start), (t1, end) in itertools.pairwise(values)
    )


def measurements(directory):
    data = directory / "data"
    errors = check(directory)
    if errors:
        raise ValueError(directory.name, errors)
    events = list(map(json.loads, (data / "events.jsonl").read_text().splitlines()))
    existing = {
        (p["pid"], p["start"])
        for event in events
        if event["name"] == "without-kast"
        for p in event["processes"]
    }
    traces = defaultdict(list)
    with open_samples(data) as stream:
        for sample in map(json.loads, stream):
            traces[sample["name"]].append(sample)
    for event in events:
        stage = event["name"]
        if stage not in traces:
            continue
        series = traces[stage]
        usage = event.get("accounted", event)
        durations = event.get("durations", [])
        last = series[-1]
        group = last["group"]
        baseline = sum(
            p["pss"] for p in last["processes"] if (p["pid"], p["start"]) in existing
        )
        yield dict(
            trial=directory.name,
            stage=stage,
            boundary_accounting=int("accounted" in event),
            seconds=event["seconds"],
            foreground_s=durations[0] if durations else None,
            paired_s=durations[1] if len(durations) == 2 else None,
            cpu_s=usage["cpu_seconds"],
            core_percent=100 * usage["cpu_seconds"] / max(event["seconds"], 0.001),
            peak_mib=event["peak"]["pss"] / 1024,
            end_mib=event["end"]["pss"] / 1024,
            pss_mib_seconds=resident_cost(series),
            end_processes=len(last["processes"]),
            end_threads=event["end"]["threads"],
            prior_processes_end_mib=baseline / 1024,
            other_processes_end_mib=(event["end"]["pss"] - baseline) / 1024,
            private_mib=event["end"]["private"] / 1024,
            shared_pss_mib=(event["end"]["pss"] - event["end"]["private"]) / 1024,
            anon_mib=event["end"]["anon"] / 1024,
            file_mib=event["end"]["file"] / 1024,
            max_processes=event["max_processes"],
            max_threads=event["max_threads"],
            read_mib=usage["read"] / MIB if "accounted" in event else None,
            written_mib=usage["write"] / MIB if "accounted" in event else None,
            major_faults=usage["faults"],
            group_peak_mib=event["group_peak"] / MIB,
            group_end_mib=group["current"] / MIB,
            group_anon_mib=group["anon"] / MIB,
            group_file_mib=group["file"] / MIB,
            group_inactive_file_mib=group["inactive_file"] / MIB,
            **{
                role + "_end_mib": sum(
                    p["pss"] for p in last["processes"] if p["role"] == role
                )
                / 1024
                for role in ROLES
            },
        )


def matched_ticks(samples):
    """Observed CPU ticks for identities present at consecutive samples, excluding waited child CPU."""
    result = 0
    previous = {}
    for processes in samples:
        current = {(p["pid"], p["start"]): p["ticks"] for p in processes}
        result += sum(
            current[key] - previous[key] for key in current.keys() & previous.keys()
        )
        previous = current
    return result


def role_peaks(directory):
    if errors := check(directory):
        raise ValueError(directory.name, errors)
    traces = defaultdict(list)
    with (directory / "data/events.jsonl").open() as stream:
        hz = next(
            row["hz"] for row in map(json.loads, stream) if row["name"] == "machine"
        )
    with open_samples(directory / "data") as stream:
        for sample in map(json.loads, stream):
            traces[sample["name"]].append(sample)
    for name, trace in traces.items():
        samples = [s["processes"] for s in trace]
        duration = trace[-1]["t"] - trace[0]["t"]
        peak = max(samples, key=lambda s: sum(p["pss"] for p in s))
        for role in sorted({p["role"] for s in samples for p in s}):
            rows = [[p for p in s if p["role"] == role] for s in samples]
            integral = resident_cost(
                [
                    {"t": s["t"], "processes": r}
                    for s, r in zip(trace, rows, strict=True)
                ]
            )
            yield {
                "trial": directory.name,
                "stage": name + "-" + role,
                "peak_mib": max(sum(p["pss"] for p in r) for r in rows) / 1024,
                "at_total_peak_mib": sum(p["pss"] for p in peak if p["role"] == role)
                / 1024,
                "end_mib": sum(p["pss"] for p in rows[-1]) / 1024,
                "average_mib": integral / duration if duration else None,
                "observed_core_percent": 100 * matched_ticks(rows) / (hz * duration)
                if duration
                else None,
                "max_processes": max(map(len, rows)),
                "max_threads": max(sum(p["threads"] for p in r) for r in rows),
            }


def series_summary(rows):
    """One summary per activity in one trial. Only explicit numeric repeats belong to the series."""
    groups = defaultdict(list)
    for row in rows:
        match = re.fullmatch(
            r"(query|warm|edit|changed|rename|concurrent)(?:-\d+)+", row["stage"]
        )
        if match:
            groups[match[1]].append(row)
    for name, group in groups.items():
        times = sorted(r["seconds"] for r in group)
        yield {
            "trial": group[0]["trial"],
            "stage": name,
            "commands": len(group),
            "seconds": median(times),
            "p95_seconds": times[math.ceil(len(times) * 0.95) - 1],
            "max_seconds": max(times),
            "peak_mib": median(r["peak_mib"] for r in group),
            "max_peak_mib": max(r["peak_mib"] for r in group),
            "cpu_s": median(r["cpu_s"] for r in group),
            "written_mib": median(r["written_mib"] for r in group)
            if all(r["written_mib"] is not None for r in group)
            else None,
        }


def code_mib(row):
    if row.get("code_format") == "single-total":
        return row["code_kib"] / 1024
    if segments := row.get("segments_kib"):
        return sum(int(used) for _, used, _, _ in segments) / 1024
    # Early diagnostic captures did not separate the total from the code heap lines.
    return None


def jvms(directory):
    """One observation per jcmd heap reading. Only instrumented JVMs have NMT categories."""
    with (directory / "data/events.jsonl").open() as stream:
        for row in map(json.loads, stream):
            if "heap" not in row or "native" not in row:
                continue
            proc = row["process"]
            heap = dict(row["heap"])
            if len(heap) == 1 and len(row["heap"]) == 2 and "used" in heap:
                # Original Parallel GC observations retain the two generation sizes in order.
                heap["used"] = sum(int(value) for _, value in row["heap"])
            meta = dict(row.get("metaspace", []))
            memory = {
                f"{name.lower().replace(' ', '_')}_{kind}_mib": int(size) / 1024
                for name, reserved, committed in row["native"]
                for kind, size in (("reserved", reserved), ("committed", committed))
            }
            yield {
                "trial": directory.name,
                "stage": row["name"] + "-" + row["role"],
                "pss_mib": proc["pss"] / 1024,
                "anon_mib": proc["anon"] / 1024,
                "threads": proc["threads"],
                **{
                    f"heap_{field}_mib": int(heap[field]) / 1024
                    if field in heap
                    else None
                    for field in ("reserved", "committed", "used")
                },
                "code_used_mib": code_mib(row),
                **{
                    f"total_meta_{field}_mib": int(meta[field]) / 1024
                    if field in meta
                    else None
                    for field in ("reserved", "committed", "used")
                },
                **{
                    k: memory.get(k)
                    for k in (
                        "class_committed_mib",
                        "metaspace_committed_mib",
                        "code_committed_mib",
                        "thread_reserved_mib",
                        "thread_committed_mib",
                        "gc_committed_mib",
                        "symbol_committed_mib",
                        "other_committed_mib",
                        "native_memory_tracking_committed_mib",
                    )
                },
            }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directories", nargs="+", type=Path)
    parser.add_argument(
        "--median",
        action="store_true",
        help="group matching stages across these trials",
    )
    output = parser.add_mutually_exclusive_group()
    output.add_argument(
        "--jvm",
        action="store_true",
        help="heap, code and Native Memory Tracking in MiB",
    )
    output.add_argument(
        "--roles",
        action="store_true",
        help="per-role PSS including simultaneous contribution at the total peak",
    )
    output.add_argument(
        "--series",
        action="store_true",
        help="summarize repeated queries and edits per trial",
    )
    output.add_argument(
        "--gc", action="store_true", help="per Host JVM totals from diagnostic GC logs"
    )
    args = parser.parse_args()
    rows = []
    for directory in args.directories:
        if args.gc:
            for path in sorted((directory / "data").glob("gc-*.log")):
                rows.append(
                    {
                        "trial": directory.name,
                        "jvm": path.stem,
                        **gc_totals(path),
                    }
                )
        elif args.jvm:
            rows.extend(jvms(directory))
        elif args.roles:
            rows.extend(role_peaks(directory))
        elif args.series:
            rows.extend(series_summary(measurements(directory)))
        else:
            rows.extend(measurements(directory))
    if not rows:
        parser.error("no measurements")
    if args.median:
        if args.gc:
            parser.error("select a single output format")
        groups = defaultdict(list)
        for row in rows:
            groups[row["stage"]].append(row)
        rows = [
            dict(
                stage=stage,
                n=len(group),
                **{
                    k: median(r[k] for r in group)
                    if all(r[k] is not None for r in group)
                    else None
                    for k in group[0]
                    if k not in ("stage", "trial")
                },
            )
            for stage, group in groups.items()
        ]
    writer = csv.DictWriter(sys.stdout, fieldnames=list(rows[0]), lineterminator="\n")
    writer.writeheader()
    for row in rows:
        writer.writerow(
            {k: round(v, 3) if isinstance(v, float) else v for k, v in row.items()}
        )


if __name__ == "__main__":
    main()
