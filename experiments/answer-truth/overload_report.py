"""Recompute migration outcomes and paired productivity from the saved edits, including failed work."""

import argparse
import csv
import hashlib
import json
import math
from dataclasses import dataclass
from pathlib import Path
from statistics import median

import overload_migration as m
from name_frequency import Arm
from overload_workspaces import PROJECTS, project_for
from review_placement import exact_mcnemar


@dataclass(frozen=True)
class Observation:
    batch: m.Batch
    grade: m.Grade
    compiled: bool
    total_ms: int
    query_ms: int
    commands: int
    output_bytes: int


def read(row: dict) -> Observation:
    batch = m.lookup(row["case"])
    arm = Arm(row["arm"])
    project = project_for(batch)
    result = m.grade(batch, m.Patch.decode(row["patch"]))
    elapsed, query, total = (int(row[k]) for k in ("session_ms", "query_ms", "total_ms"))
    if ((row["revision"], row["tree"]) != (project.revision, project.tree)
            or row["task_sha256"] != hashlib.sha256(m.instructions(batch, arm).encode()).hexdigest()
            or query < 0 or elapsed <= 0 or total != elapsed + query
            or (arm is Arm.SOURCE) != (query == 0)
            or row["compiled"] not in ("True", "False", "invalid")
            or (result.exact and row["compiled"] != "True")):
        raise ValueError(f"Inconsistent evidence for {batch.name} {arm.value}")
    return Observation(batch, result, row["compiled"] == "True", total, query,
                       int(row["commands"]), int(row["output_bytes"]))


def index(rows: list[dict], names: list[str], arms: tuple[Arm, ...]) -> dict:
    keys = {(name, arm) for name in names for arm in arms}
    records = {(r["case"], Arm(r["arm"])): read(r) for r in rows}
    if keys != set(records) or len(records) != len(rows):
        raise ValueError("Expected one observation per planned case and arm")
    if len({(r["main"], r["kast"], r["model"]) for r in rows}) != 1:
        raise ValueError("Mixed agent or Kast versions")
    return records


def pairs(rows: list[dict], names: list[str]) -> list[tuple[Observation, Observation]]:
    records = index(rows, names, (Arm.SOURCE, Arm.KAST))
    return [(records[name, Arm.SOURCE], records[name, Arm.KAST]) for name in names]


def costs(items: list[Observation]) -> dict:
    total = sum(r.total_ms for r in items)
    exact = sum(r.grade.exact for r in items)
    return {
        "exact": exact, "attempts": len(items), "targets": sum(len(r.batch.targets) for r in items),
        "exact_targets": sum(r.grade.exact_targets for r in items),
        "required": sum(len(r.batch.edits) for r in items),
        "missed": sum(r.grade.missing for r in items), "extra": sum(r.grade.extra for r in items),
        "invalid": sum(r.grade.invalid for r in items),
        "compiled": sum(r.compiled for r in items),
        "compiled_but_wrong": sum(r.compiled and not r.grade.exact for r in items),
        "total_ms": total, "query_ms": sum(r.query_ms for r in items),
        "median_ms": median(r.total_ms for r in items),
        "ms_per_exact": round(total / exact) if exact else None,
        "commands": sum(r.commands for r in items), "output_bytes": sum(r.output_bytes for r in items),
    }


def summary(items: list[tuple[Observation, Observation]]) -> dict:
    wins = sum(k.grade.exact and not s.grade.exact for s, k in items)
    losses = sum(s.grade.exact and not k.grade.exact for s, k in items)
    both = [(s, k) for s, k in items if s.grade.exact and k.grade.exact]
    faster = sum(k.total_ms < s.total_ms for s, k in items)
    slower = sum(k.total_ms > s.total_ms for s, k in items)
    return {
        "source": costs([s for s, _ in items]), "kast": costs([k for _, k in items]),
        "kast_only": wins, "source_only": losses, "mcnemar_p": exact_mcnemar(wins, losses),
        "both_exact": len(both), "both_source_ms": sum(s.total_ms for s, _ in both),
        "both_kast_ms": sum(k.total_ms for _, k in both),
        "kast_faster": faster, "source_faster": slower, "time_sign_p": exact_mcnemar(faster, slower),
        "median_time_ratio": median(k.total_ms / s.total_ms for s, k in items),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("table", type=Path)
    parser.add_argument("--builders", action="store_true")
    parser.add_argument("--phase", choices=("screen", "tracer", "comparison"), default="comparison")
    args = parser.parse_args()
    with args.table.open(encoding="utf-8") as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    if args.phase == "screen":
        names = m.builder_screen() if args.builders else m.screen(m.catalog().values())
        result = costs(list(index(rows, names, (Arm.SOURCE,)).values()))
        misses = len(names) - result["exact"]
        result["optimistic_minimum"] = math.ceil(6 * len(names) / misses) if misses else None
    else:
        names = list(m.builders() if args.builders else m.catalog())
        if args.phase == "tracer":
            names = ["kotlinpoet-JvmAnnotationsTest" if args.builders else "gson-fromJson"]
        observations = pairs(rows, names)
        result = summary(observations)
        if args.phase == "comparison" and not args.builders:
            result["projects"] = {
                p: summary([pair for pair in observations if pair[0].batch.project == p]) for p in PROJECTS
            }
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
