"""Analyze the pilot: still-bound sites per arm per task, the paired difference and its exact sign test.

The unit is the task. Each task has one episode per arm. The primary measure is the number of must-migrate
sites that are still bound to the old declaration after the patch. The test is the exact two-sided sign test
on the pairs whose counts differ, as the protocol fixed before the first pilot episode.

Usage:
  python analysis.py report --records DIR [--out results.json]

DIR holds one directory per episode, named TASK.ARM, with `episode.json` and `grade.json`.
"""

from __future__ import annotations

import argparse
import json
import math
import sys
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path

ARMS = ("source", "kast")
ALPHA = 0.05


class AnalysisError(SystemExit):
    def __init__(self, name: str, detail: str):
        super().__init__(f"{name}: {detail}")
        self.name = name


@dataclass(frozen=True)
class SignTest:
    """The exact two-sided sign test on the pairs that differ."""

    source_worse: int  # Pairs where the source arm left more sites bound.
    kast_worse: int
    ties: int
    p_value: float


def sign_test(differences: Sequence[int]) -> SignTest:
    """`differences` are source minus kast, one per task. With no pair that differs, p is 1."""
    source_worse = sum(1 for value in differences if value > 0)
    kast_worse = sum(1 for value in differences if value < 0)
    n = source_worse + kast_worse
    if n == 0:
        return SignTest(0, 0, len(differences), 1.0)
    k = min(source_worse, kast_worse)
    tail = sum(math.comb(n, i) for i in range(k + 1)) / 2 ** n
    return SignTest(source_worse, kast_worse, len(differences) - n, min(1.0, 2 * tail))


def pairs_for_significance(alpha: float = ALPHA) -> int:
    """The fewest pairs that differ, all in one direction, that give p below alpha."""
    n = 1
    while 2 * 0.5 ** n >= alpha:
        n += 1
    return n


def tasks_needed(discordant: int, tasks: int, alpha: float = ALPHA) -> int | None:
    """Tasks that give enough differing pairs at the pilot's rate, if every such pair favors one arm."""
    if discordant == 0:
        return None
    return math.ceil(pairs_for_significance(alpha) * tasks / discordant)


def load(records: Path) -> dict[str, dict[str, dict[str, object]]]:
    """Each task's episodes by arm. An episode needs its episode record and its grade."""
    rows: dict[str, dict[str, dict[str, object]]] = {}
    for directory in sorted(path for path in records.iterdir() if path.is_dir()):
        episode_file, grade_file = directory / "episode.json", directory / "grade.json"
        if not episode_file.is_file() or not grade_file.is_file():
            raise AnalysisError("INCOMPLETE_EPISODE", f"{directory} needs episode.json and grade.json")
        episode = json.loads(episode_file.read_text(encoding="utf-8"))
        grade = json.loads(grade_file.read_text(encoding="utf-8"))
        if episode["task"] != grade["task"] or episode["arm"] not in ARMS:
            raise AnalysisError("MISMATCHED_EPISODE", f"{directory} holds records of different tasks or an unknown arm")
        arms = rows.setdefault(str(episode["task"]), {})
        if episode["arm"] in arms:
            raise AnalysisError("DUPLICATE_EPISODE", f"{episode['task']} has two {episode['arm']} episodes")
        arms[str(episode["arm"])] = {"episode": episode, "grade": grade}
    return rows


def row(task: str, arms: Mapping[str, Mapping[str, object]]) -> dict[str, object]:
    out: dict[str, object] = {"task": task}
    for arm in ARMS:
        episode, grade = arms[arm]["episode"], arms[arm]["grade"]
        assert isinstance(episode, dict) and isinstance(grade, dict)
        counts = grade["must_migrate_counts"]
        out[arm] = {
            "void": episode["void"], "end": episode["end"], "patch_state": grade["patch_state"], "basis": grade["basis"],
            "must_migrate": grade["must_migrate"], "still_bound": grade["still_bound"],
            "missed_untouched": counts["MISSED"] + counts["UNCHANGED_LINE"], "edited_still_bound": counts["STILL_BOUND"],
            "differs_from_fix": len(grade["differs_from_fix"]), "new_uses": len(grade["new_uses"]),
            "total_tokens": episode["trace"]["total_tokens"], "output_tokens": episode["trace"]["output_tokens"],
            "tool_calls": episode["trace"]["tool_calls"], "kast_tool_calls": episode["trace"]["kast_tool_calls"],
            "seconds": episode["phases"]["participant_seconds"], "account": grade["account"]["state"],
        }
    return out


def report(records: Path) -> dict[str, object]:
    loaded = load(records)
    incomplete = sorted(task for task, arms in loaded.items() if set(arms) != set(ARMS))
    if incomplete:
        raise AnalysisError("INCOMPLETE_PAIR", f"these tasks lack an arm: {', '.join(incomplete)}")
    rows = [row(task, arms) for task, arms in sorted(loaded.items())]
    voided = [r["task"] for r in rows if any(r[arm]["void"] is not None for arm in ARMS)]  # type: ignore[index]
    kept = [r for r in rows if r["task"] not in voided]
    differences = [int(r["source"]["still_bound"]) - int(r["kast"]["still_bound"]) for r in kept]  # type: ignore[index]
    test = sign_test(differences)
    discordant = test.source_worse + test.kast_worse
    totals = {arm: {key: sum(int(r[arm][key]) for r in kept) for key in  # type: ignore[index]
                    ("still_bound", "missed_untouched", "edited_still_bound", "differs_from_fix", "total_tokens", "output_tokens", "tool_calls")}
              for arm in ARMS}
    ratios = [r["kast"]["total_tokens"] / r["source"]["total_tokens"] for r in kept if r["source"]["total_tokens"]]  # type: ignore[index]
    return {
        "schema": "kast.eval.site-migration.results.v1",
        "tasks": len(rows), "analyzed_pairs": len(kept), "voided_tasks": voided, "rows": rows, "differences": differences,
        "sign_test": {"source_worse": test.source_worse, "kast_worse": test.kast_worse, "ties": test.ties,
                      "p_value": round(test.p_value, 6), "alpha": ALPHA, "pairs_needed_one_direction": pairs_for_significance()},
        "tasks_needed_at_pilot_rate": tasks_needed(discordant, len(kept)),
        "tasks_where_source_left_none": sum(1 for r in kept if int(r["source"]["still_bound"]) == 0),  # type: ignore[index]
        "totals": totals,
        "token_ratio_geometric_mean": round(math.exp(sum(math.log(x) for x in ratios) / len(ratios)), 3) if ratios else None,
        "accounts_equal_to_oracle": sum(1 for r in kept if r["kast"]["account"] == "EQUAL"),  # type: ignore[index]
    }


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    report_parser = commands.add_parser("report")
    report_parser.add_argument("--records", type=Path, required=True)
    report_parser.add_argument("--out", type=Path)
    arguments = parser.parse_args(argv)
    result = report(arguments.records)
    text = json.dumps(result, indent=1, sort_keys=True)
    if arguments.out is not None:
        arguments.out.write_text(text + "\n", encoding="utf-8")
    print(text)


if __name__ == "__main__":
    main(sys.argv[1:])
