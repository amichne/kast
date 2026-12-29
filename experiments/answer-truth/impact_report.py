"""Account for every planned test impact review, including unsuccessful attempts and query startup."""

import argparse
import csv
import json
import math
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path
from statistics import median

import change_impact as impact
import ci_routes as routes
from impact_session import Study, workspace
from name_frequency import Arm
from review_placement import exact_mcnemar


@dataclass(frozen=True)
class Observation[C, G]:
    case: C
    grade: G
    total_ms: int
    query_ms: int
    commands: int
    output_bytes: int
    complete_reports: int
    timed_out: bool


def observation[C: impact.Case | routes.Case, G](row: dict, study: Study[C, G]) -> Observation[C, G]:
    case = study.lookup(row["case"])
    _, project = workspace(case)
    arm = Arm(row["arm"])
    supplied = arm is Arm.KAST and not case.name.startswith("choice-")
    grade = study.score(case, row["answer"])
    timeout = int(row.get("timed_out", "0"))
    elapsed, query, total, commands, size, complete = (
        int(row[k]) for k in ("session_ms", "query_ms", "total_ms", "commands", "output_bytes", "complete_reports"))
    if (row["task_sha256"] != study.fingerprint(case, arm)
            or (row["revision"], row["tree"]) != (project.revision, project.tree)
            or total != elapsed + query or elapsed <= 0 or query < 0 or commands < 0 or size < 0
            or (commands == 0 and (not timeout or size != 0))
            or timeout not in (0, 1) or elapsed > 1_500_000 or (timeout and (elapsed != 1_500_000 or row["answer"]))
            or supplied != (query > 0)
            or not 0 <= complete <= (len(case.roots) if supplied else 0)):
        raise ValueError(f"Inconsistent inputs for {case.name} {arm.value}")
    return Observation(case, grade, total, query, commands, size, complete, bool(timeout))


def index[C: impact.Case | routes.Case, G](
    rows: list[dict], names: list[str], arms: tuple[Arm, ...], study: Study[C, G],
) -> dict[tuple[str, Arm], Observation[C, G]]:
    records = {(r["case"], Arm(r["arm"])): observation(r, study) for r in rows}
    if set(records) != {(name, arm) for name in names for arm in arms} or len(rows) != len(records):
        raise ValueError("Require one receipt per planned case and arm")
    if len({(r["main"], r["kast"], r["model"]) for r in rows}) != 1:
        raise ValueError("Mixed agents or Kast builds")
    return records


type Pair[C, G] = tuple[Observation[C, G], Observation[C, G]]


def paired[C: impact.Case | routes.Case, G](
    rows: list[dict], names: list[str], study: Study[C, G],
) -> list[Pair[C, G]]:
    records = index(rows, names, (Arm.SOURCE, Arm.KAST), study)
    return [(records[n, Arm.SOURCE], records[n, Arm.KAST]) for n in names]


def aggregate(items: list[Observation[impact.Case, impact.Grade]]) -> dict:
    exact = sum(x.grade.exact for x in items)
    elapsed = sum(x.total_ms for x in items)
    return {
        "exact": exact, "attempts": len(items),
        "exact_functions": sum(x.grade.exact_functions for x in items),
        "functions": sum(len(x.case.roots) for x in items),
        "expected_pairs": sum(len(x.case.expected) for x in items),
        "missed": sum(x.grade.missed for x in items), "extra": sum(x.grade.extra for x in items),
        "wrong_depth": sum(x.grade.wrong_depth for x in items), "invalid": sum(x.grade.invalid for x in items),
        "exact_unions": sum(not (x.grade.omitted_tests or x.grade.unnecessary_tests or x.grade.invalid) for x in items),
        "required_tests": sum(len({t for _, t in x.case.expected}) for x in items),
        "omitted_tests": sum(x.grade.omitted_tests for x in items),
        "unnecessary_tests": sum(x.grade.unnecessary_tests for x in items),
        "total_ms": elapsed, "query_ms": sum(x.query_ms for x in items),
        "median_ms": median(x.total_ms for x in items), "ms_per_exact": elapsed / exact if exact else None,
        "commands": sum(x.commands for x in items), "output_bytes": sum(x.output_bytes for x in items),
        "complete_reports": sum(x.complete_reports for x in items),
    }


def signs(differences: list[float]) -> dict:
    positive = sum(d > 0 for d in differences)
    negative = sum(d < 0 for d in differences)
    return {"kast_better": positive, "source_better": negative,
            "tied": len(differences) - positive - negative, "sign_p": exact_mcnemar(positive, negative)}


def summarize(pairs: list[Pair[impact.Case, impact.Grade]]) -> dict:
    same = [(s, k) for s, k in pairs if s.grade.exact and k.grade.exact]
    wins = sum(k.grade.exact and not s.grade.exact for s, k in pairs)
    losses = sum(s.grade.exact and not k.grade.exact for s, k in pairs)
    accuracy, elapsed = defaultdict(int), defaultdict(int)
    for s, k in pairs:
        file = s.case.roots[0].file
        accuracy[file] += k.grade.exact - s.grade.exact
        elapsed[file] += s.total_ms - k.total_ms
    return {
        "source": aggregate([s for s, _ in pairs]), "kast": aggregate([k for _, k in pairs]),
        "kast_only": wins, "source_only": losses, "mcnemar_p": exact_mcnemar(wins, losses),
        "both_exact": len(same), "both_source_ms": sum(s.total_ms for s, _ in same),
        "both_kast_ms": sum(k.total_ms for _, k in same),
        "median_time_ratio": median(k.total_ms / s.total_ms for s, k in pairs),
        "time": signs([s.total_ms - k.total_ms for s, k in pairs]),
        "accuracy_by_file": signs(list(accuracy.values())), "time_by_file": signs(list(elapsed.values())),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("table", type=Path)
    parser.add_argument("--phase", choices=("screen", "tracer", "comparison"), default="comparison")
    args = parser.parse_args()
    with args.table.open() as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    if args.phase == "screen":
        names = impact.screen()
        result = aggregate(list(index(rows, names, (Arm.SOURCE,), impact).values()))
        misses = len(names) - result["exact"]
        result["optimistic_minimum"] = math.ceil(6 * len(names) / misses) if misses else None
    else:
        names = impact.screen()[:1] if args.phase == "tracer" else list(impact.catalog())
        result = summarize(paired(rows, names, impact))
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
