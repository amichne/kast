"""Compare the quality and delivery time of paired CI plans, with one vote per set of changes."""

import argparse
import csv
import json
import math
from pathlib import Path
from statistics import mean, median

import ci_routes as routes
import impact_report as report
from name_frequency import Arm


def paired(rows: list[dict], names: list[str]) -> list[report.Pair]:
    return report.paired(rows, names, study=routes)


def aggregate(items: list[report.Observation], cold_ms: int = 0) -> dict:
    if cold_ms < 0:
        raise ValueError("Expected non-negative elapsed time")
    elapsed = sum(i.total_ms for i in items)
    exact = sum(i.grade.exact for i in items)
    totals = {k: sum(getattr(i.grade, k) for i in items)
              for k in ("required", "valid", "missed", "extra", "invalid", "broken", "long")}
    return {
        "attempts": len(items), "exact": exact, **totals, "mean_quality": mean(i.grade.quality for i in items),
        "timeouts": sum(i.timed_out for i in items), "total_ms": elapsed, "median_ms": median(i.total_ms for i in items),
        "query_ms": sum(i.query_ms for i in items), "complete_reports": sum(i.complete_reports for i in items),
        "commands": sum(i.commands for i in items), "output_bytes": sum(i.output_bytes for i in items),
        "ms_per_exact": elapsed / exact if exact else None,
        "proofs_per_minute": 60_000 * totals["valid"] / elapsed, "setup_ms": cold_ms,
        "proofs_per_minute_with_setup": 60_000 * totals["valid"] / (elapsed + cold_ms),
    }


def summarize(pairs: list[report.Pair], cold_ms: int = 0) -> dict:
    both = [(s, k) for s, k in pairs if s.grade.exact and k.grade.exact]
    differences = [k.grade.quality - s.grade.quality for s, k in pairs]
    return {
        "source": aggregate([s for s, _ in pairs]), "kast": aggregate([k for _, k in pairs], cold_ms),
        "quality": {**report.signs(differences), "mean_change": mean(differences), "median_change": median(differences)},
        "exact": report.signs([k.grade.exact - s.grade.exact for s, k in pairs]),
        "both_exact": len(both), "both_source_ms": sum(s.total_ms for s, _ in both),
        "both_kast_ms": sum(k.total_ms for _, k in both),
        "time": report.signs([s.total_ms - k.total_ms for s, k in pairs]),
        "median_time_ratio": median(k.total_ms / s.total_ms for s, k in pairs),
    }


def analyze(rows: list[dict], phase: str, cold_ms: int) -> dict:
    if phase == "screen":
        names = routes.screen()
        result = aggregate(list(report.index(rows, names, (Arm.SOURCE,), study=routes).values()))
        misses = len(names) - result["exact"]
        result["optimistic_minimum"] = math.ceil(6 * len(names) / misses) if misses else None
        return result
    names = routes.screen()[:1] if phase == "tracer" else list(routes.catalog())
    pairs = paired(rows, names)
    result = summarize(pairs, cold_ms)
    if phase == "comparison":
        screen = set(routes.screen())
        result["outside_screen"] = summarize([p for p in pairs if p[0].case.name not in screen], cold_ms)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("table", type=Path)
    parser.add_argument("--phase", choices=("screen", "tracer", "comparison"), default="comparison")
    parser.add_argument("--cold-ms", type=int, default=0)
    args = parser.parse_args()
    with args.table.open() as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    print(json.dumps(analyze(rows, args.phase, args.cold_ms), indent=2))


if __name__ == "__main__":
    main()
