"""Compare the quality and delivery time of paired CI plans, with one vote per set of changes."""

import argparse
import csv
import json
import math
import re
from collections import Counter
from pathlib import Path
from statistics import mean, median

import ci_routes as routes
import impact_report as report
import optional_cli
from name_frequency import Arm
from navigation import Record

type RoutePair = report.Pair[routes.Case, routes.Grade]


def paired(rows: list[dict], names: list[str]) -> list[RoutePair]:
    return report.paired(rows, names, study=routes)


def invoke_check(rows: list[dict], *, core: bool) -> dict:
    """Secondary quality check on a validated ledger. Use the same exclusion set for both arms."""
    with routes.invoke_key(core).open() as stream:
        excluded = {r["case"]: set() if r["excluded"] == "-" else set(r["excluded"].split())
                    for r in csv.DictReader(stream, delimiter="\t")}
    grades = {}
    for row in rows:
        case = routes.lookup(row["case"])
        name = case.name.replace("ready-", "routes-").replace("choice-", "routes-")
        grade = routes.unambiguous(case, row["answer"], excluded[name])
        grades.setdefault(row["arm"], {})[case.name] = grade
    result = {}
    for arm, items in grades.items():
        result[arm] = {k: sum(getattr(g, k) for g in items.values())
                       for k in ("required", "valid", "missed", "extra", "invalid", "broken", "long", "exact")}
        result[arm]["mean_quality"] = mean(g.quality for g in items.values())
    if "kast" in grades:
        delta = [g.quality - grades["source"][n].quality for n, g in grades["kast"].items()]
        result["quality"] = {**report.signs(delta), "mean_change": mean(delta)}
    return result


def support(rows: list[dict], queries: list[dict]) -> dict[str, int]:
    """Audit the reports alone, separately from the correctness of submitted proofs."""
    pending = {(q["case"], q["label"]): q for q in queries}
    if len(pending) != len(queries):
        raise ValueError("Repeated walk")
    totals = {"complete": 0, "partial_only": 0, "unmatched": 0}
    for row in rows:
        if row["arm"] != Arm.KAST.value:
            continue
        case = routes.lookup(row["case"])
        evidence = {"COMPLETE": set(), "PARTIAL": set()}
        elapsed = complete = 0
        for label, _ in case.labelled:
            q = pending.pop((case.name, label), None)
            if (not q or q["state"] not in evidence or q["main"] != row["main"] or q["kast"] != row["kast"]
                    or int(q["milliseconds"]) < 0):
                raise ValueError(f"Missing or inconsistent walk for {case.name} {label}")
            elapsed += int(q["milliseconds"])
            complete += q["state"] == "COMPLETE"
            if q["shortest_tests"] != "-":
                evidence[q["state"]].update(q["shortest_tests"].split())
        full = evidence["COMPLETE"]
        either = full | evidence["PARTIAL"]
        if (not either <= case.expected.keys() or complete != int(row["complete_reports"])
                or elapsed != int(row["query_ms"])):
            raise ValueError(f"Inconsistent walk coverage for {case.name}")
        totals["complete"] += len(full)
        totals["partial_only"] += len(either - full)
        totals["unmatched"] += len(case.expected) - len(either)
    if pending:
        raise ValueError("Unexpected walk receipts")
    return totals


def compare_walks(first: list[dict], repeat: list[dict]) -> dict:
    """Compare the evidence after both walk inventories have passed support()."""
    def index(rows):
        walks = {(q["case"], q["label"]): q for q in rows}
        if len(walks) != len(rows) or any(not re.fullmatch(r"-|[a-f0-9]{64}", q.get("record_sha256", ""))
                                           for q in rows):
            raise ValueError("Duplicate walk or invalid record digest")
        return walks

    before, after = index(first), index(repeat)
    if not before or before.keys() != after.keys():
        raise ValueError("Expected the same changes in both runs")
    changed, unverifiable = {}, []
    same = 0
    for key in sorted(before):
        a, b = before[key], after[key]
        name = "/".join(key)
        fields = [k for k in ("state", "gaps", "limitations", "shortest_tests") if a[k] != b[k]]
        missing = "-" in (a["record_sha256"], b["record_sha256"])
        if missing:
            unverifiable.append(name)
        elif a["record_sha256"] != b["record_sha256"]:
            fields.append("record_sha256")
        if fields:
            changed[name] = fields
        elif not missing:
            same += 1
    return {"walks": len(before), "unchanged": same, "changed": changed, "unverifiable": unverifiable}


def aggregate(items: list[report.Observation[routes.Case, routes.Grade]], cold_ms: int = 0) -> dict:
    if cold_ms < 0:
        raise ValueError("Expected non-negative elapsed time")
    elapsed = sum(i.total_ms for i in items)
    exact = sum(i.grade.exact for i in items)
    totals = {k: sum(getattr(i.grade, k) for i in items)
              for k in ("required", "valid", "missed", "extra", "invalid", "broken", "long")}
    depths = Counter(d for i in items for d in i.case.expected.values())
    return {
        "attempts": len(items), "exact": exact, **totals, "mean_quality": mean(i.grade.quality for i in items),
        "exact_selections": sum(i.grade.exact_selection for i in items),
        "no_omissions": sum(i.grade.missed == 0 for i in items),
        "quality_at_least_percent": {
            str(cutoff): sum(i.grade.quality >= cutoff / 100 for i in items) for cutoff in (95, 99)
        },
        "depths": [{"calls": d, "required": depths[d], "valid": sum(i.grade.valid_by_depth[d-1] for i in items)}
                   for d in range(1, routes.DEPTH + 1)],
        "timeouts": sum(i.timed_out for i in items), "total_ms": elapsed, "median_ms": median(i.total_ms for i in items),
        "query_ms": sum(i.query_ms for i in items), "complete_reports": sum(i.complete_reports for i in items),
        "commands": sum(i.commands for i in items), "output_bytes": sum(i.output_bytes for i in items),
        "ms_per_exact": elapsed / exact if exact else None,
        "exact_per_hour": 3_600_000 * exact / elapsed,
        "exact_per_hour_with_setup": 3_600_000 * exact / (elapsed + cold_ms),
        "proofs_per_minute": 60_000 * totals["valid"] / elapsed, "setup_ms": cold_ms,
        "proofs_per_minute_with_setup": 60_000 * totals["valid"] / (elapsed + cold_ms),
    }


def by_case(pairs: list[RoutePair]) -> list[dict]:
    """One short audit row per case. Keep full submissions in the replay ledger."""
    result = []
    for source, kast in pairs:
        line: Record = {"case": source.case.name, "tests": source.grade.required}
        for label, arm in (("source", source), ("kast", kast)):
            for field in ("valid", "missed", "extra", "broken", "long", "invalid", "quality", "exact_selection", "exact"):
                line[f"{label}_{field}"] = getattr(arm.grade, field)
            line[f"{label}_ms"] = arm.total_ms
            line[f"{label}_commands"] = arm.commands
        line.update(query_ms=kast.query_ms, complete_reports=kast.complete_reports,
                    time_ratio=kast.total_ms / source.total_ms)
        result.append(line)
    return result


def bounds(values: list[float]) -> list[float] | None:
    return [min(values), max(values)] if values else None


def faster_without_quality_loss(pairs: list[RoutePair], wait_ms: int = 0) -> dict[str, int]:
    """Count strictly faster deliveries, distinguishing quality ties from a quality tradeoff."""
    result = {"kast": 0, "source": 0, "faster_but_worse": 0, "same_time": 0}
    for source, kast in pairs:
        if source.total_ms == kast.total_ms + wait_ms:
            result["same_time"] += 1
        elif kast.total_ms + wait_ms < source.total_ms:
            result["kast" if kast.grade.quality >= source.grade.quality else "faster_but_worse"] += 1
        else:
            result["source" if source.grade.quality >= kast.grade.quality else "faster_but_worse"] += 1
    return result


def stability(initial: list[dict], repeat: list[dict], names: list[str]) -> dict:
    """Count which paired results recur when launch order reverses. Keep one vote per change set."""
    first = paired(initial, names)
    second = paired(repeat, names)
    if first == second:
        raise ValueError("Refusing to compare a run with itself")
    if initial[0]["model"] != repeat[0]["model"]:
        raise ValueError("The repeat must use the same agent")
    matched = list(zip(first, second, strict=True))
    result = recurring(matched)
    result["four_submissions"] = recurring([
        runs for runs in matched if not any(arm.timed_out for pair in runs for arm in pair)
    ])
    return result


def recurring(matched: list[tuple[RoutePair, RoutePair]]) -> dict:
    result: Record = {"sets": len(matched)}
    for i, label in enumerate(("source", "kast")):
        exact = better = faster = without_loss = 0
        for runs in matched:
            exact += all(pair[i].grade.exact for pair in runs)
            better += all(pair[i].grade.quality > pair[1 - i].grade.quality for pair in runs)
            quicker = all(pair[i].total_ms < pair[1 - i].total_ms for pair in runs)
            faster += quicker
            without_loss += quicker and all(pair[i].grade.quality >= pair[1 - i].grade.quality for pair in runs)
        result[label] = {"exact_twice": exact, "higher_quality_twice": better, "faster_twice": faster,
                         "faster_without_loss_twice": without_loss}
    return result


def summarize(pairs: list[RoutePair], cold_ms: int = 0) -> dict:
    both = [(s, k) for s, k in pairs if s.grade.exact and k.grade.exact]
    differences = [k.grade.quality - s.grade.quality for s, k in pairs]
    source = aggregate([s for s, _ in pairs])
    kast = aggregate([k for _, k in pairs], cold_ms)
    ratios, changes = [], []
    if len(pairs) > 1:
        for i, (s, k) in enumerate(pairs):
            ratios.append((kast["total_ms"] - k.total_ms) / (source["total_ms"] - s.total_ms))
            changes.append(mean(differences[:i] + differences[i+1:]))
    result = {
        "source": source, "kast": kast,
        # For equal cost per exact plan, total spend must scale with the number delivered.
        "break_even_spend_ratio": kast["exact"] / source["exact"] if source["exact"] and kast["exact"] else None,
        "time_ratio": kast["total_ms"] / source["total_ms"],
        "time_ratio_with_setup": (kast["total_ms"] + cold_ms) / source["total_ms"],
        "leave_one_out_time_ratio": bounds(ratios), "leave_one_out_quality_change": bounds(changes),
        "quality": {**report.signs(differences), "mean_change": mean(differences), "median_change": median(differences)},
        "exact": report.signs([k.grade.exact - s.grade.exact for s, k in pairs]),
        "selection": report.signs([k.grade.exact_selection - s.grade.exact_selection for s, k in pairs]),
        "both_exact": len(both), "both_source_ms": sum(s.total_ms for s, _ in both),
        "both_kast_ms": sum(k.total_ms for _, k in both),
        "time": report.signs([s.total_ms - k.total_ms for s, k in pairs]),
        "faster_without_quality_loss": faster_without_quality_loss(pairs),
        "median_time_ratio": median(k.total_ms / s.total_ms for s, k in pairs),
    }
    if len({s.case.project for s, _ in pairs}) == 1:
        spare_ms = source["total_ms"] - kast["total_ms"]
        result["setup_each_time"] = {
            "break_even_ms": spare_ms / len(pairs) if spare_ms >= 0 else None,
            # Descriptive cutoffs only. Participants had the full task allowance.
            "exact_within_minutes": {
                str(minutes): {
                    "source": sum(s.grade.exact and s.total_ms <= minutes * 60000 for s, _ in pairs),
                    "kast": sum(k.grade.exact and k.total_ms + cold_ms <= minutes * 60000 for _, k in pairs),
                } for minutes in (5, 10)
            },
            "time_ratio": (kast["total_ms"] + len(pairs) * cold_ms) / source["total_ms"],
            "faster_without_quality_loss": faster_without_quality_loss(pairs, cold_ms),
        }
    return result


def without_timeouts(pairs: list[RoutePair], cold_ms: int) -> dict | None:
    """Keep only pairs with two on-time submissions. Never replace a missing submission."""
    complete = [(s, k) for s, k in pairs if not (s.timed_out or k.timed_out)]
    return summarize(complete, cold_ms) if complete else None


def analyze(rows: list[dict], phase: str, cold_ms: int, *, java_setup: dict[str, int] | None = None,
            core: bool = False, ready: bool = False, choice: bool = False) -> dict:
    if sum((core, ready, choice, java_setup is not None)) > 1:
        raise ValueError("Select only one family")
    if choice:
        if phase == "screen":
            raise ValueError("The optional comparison uses the original source screen")
        screen = [name.replace("routes-", "choice-") for name in routes.screen()]
        tracer = screen[:1]
        cases = routes.choice_catalog()
    elif ready:
        screen = routes.ready_screen()
        tracer = screen[:1]
        cases = routes.ready_catalog()
    elif core:
        screen = routes.core_screen()
        tracer = screen[:1]
        cases = routes.core_catalog()
    elif java_setup is None:
        screen = routes.screen()
        tracer = screen[:1]
        cases = routes.catalog()
    else:
        if cold_ms or java_setup.keys() != routes.JAVA.keys() or min(java_setup.values()) < 0:
            raise ValueError("Count startup for each Java workspace separately")
        cold_ms = sum(java_setup.values())
        screen = routes.java_screen()
        tracer = routes.java_tracers()
        cases = routes.java_catalog()
    if phase == "screen":
        result = aggregate(list(report.index(rows, screen, (Arm.SOURCE,), study=routes).values()))
        misses = len(screen) - result["exact"]
        result["optimistic_minimum"] = math.ceil(6 * len(screen) / misses) if misses else None
        return result
    names = tracer if phase == "tracer" else list(cases)
    pairs = paired(rows, names)
    result = summarize(pairs, cold_ms)
    if java_setup is not None:
        for project, ms in java_setup.items():
            result[project] = summarize([p for p in pairs if p[0].case.project == project], ms)
    if phase == "comparison":
        result["outside_screen"] = summarize([p for p in pairs if p[0].case.name not in screen], cold_ms)
        if result["source"]["timeouts"] or result["kast"]["timeouts"]:
            result["both_submitted"] = without_timeouts(pairs, cold_ms)
    result["cases"] = by_case(pairs)
    if choice:
        result["navigation"] = optional_cli.usage(rows, result["cases"])
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("table", type=Path)
    parser.add_argument("--phase", choices=("screen", "tracer", "comparison"), default="comparison")
    parser.add_argument("--cold-ms", type=int, default=0)
    parser.add_argument("--by-case", type=Path, help="Write per-case totals to a new TSV for paired runs")
    parser.add_argument("--queries", type=Path, help="Audit shortest proofs available in complete and partial walks")
    parser.add_argument("--repeat", type=Path, help="Check how often the KotlinPoet outcomes recurred in a fresh pass")
    parser.add_argument("--repeat-queries", type=Path, help="Compare walk records after validating both passes")
    family = parser.add_mutually_exclusive_group()
    family.add_argument("--java", nargs=2, metavar=("GSON_MS", "LANG_MS"), type=int,
                        help="Analyze the Java replication with the two measured setup times")
    family.add_argument("--core", action="store_true", help="Analyze the http4k Kotlin cases")
    family.add_argument("--ready", action="store_true", help="Analyze the compiler-access check")
    family.add_argument("--choice", action="store_true", help="Analyze optional navigation, including non-use")
    args = parser.parse_args()
    with args.table.open() as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    setup = dict(zip(routes.JAVA, args.java, strict=True)) if args.java else None
    if args.choice and (args.queries or args.repeat):
        parser.error("Optional navigation keeps all queries inside the session ledger")
    result = analyze(rows, args.phase, args.cold_ms, java_setup=setup, core=args.core, ready=args.ready,
                     choice=args.choice)
    if not args.java:
        result["without_implicit_invoke"] = invoke_check(rows, core=args.core)
    if args.repeat_queries and not (args.repeat and args.queries):
        parser.error("--repeat-queries needs --repeat and --queries")
    repeat = []
    if args.repeat:
        if args.phase != "comparison" or args.java or args.core or args.ready:
            parser.error("--repeat needs the two full KotlinPoet comparisons")
        with args.repeat.open() as stream:
            repeat = list(csv.DictReader(stream, delimiter="\t"))
        result["stability"] = stability(rows, repeat, list(routes.catalog()))
    if args.queries:
        if args.phase == "screen":
            parser.error("--queries needs both arms")
        with args.queries.open() as stream:
            queries = list(csv.DictReader(stream, delimiter="\t"))
        result["walk_support"] = support(rows, queries)
        if args.repeat_queries:
            with args.repeat_queries.open() as stream:
                second = list(csv.DictReader(stream, delimiter="\t"))
            result["repeat_walk_support"] = support(repeat, second)
            result["walk_comparison"] = compare_walks(queries, second)
    if args.by_case:
        if args.phase == "screen":
            parser.error("--by-case needs both arms")
        with args.by_case.open("x", newline="") as out:
            writer = csv.DictWriter(out, fieldnames=list(result["cases"][0]), delimiter="\t", lineterminator="\n")
            writer.writeheader()
            writer.writerows(result["cases"])
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
