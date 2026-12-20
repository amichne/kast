"""Select earlier KotlinPoet issues on separate source attempts and compare only fresh runs."""

from pathlib import Path

import agent_repairs as study
from agent_navigation import Runner

# Local commits use the original kotlinpoet/src trees and a common build setup.
# The upstream revisions and source tree IDs are in the prompt record.
EARLY = "0fc62a68c122faf827bb9e50d324dc34279be571"
LATE = "66fca6ab45c1a2dbdea77b535c99e2f23806fca6"
SNAPSHOTS = {
    EARLY: ("contexts", "reflection", "statements"),
    LATE: ("annotated", "field", "value", "recursive", "blocks"),
}
TASKS = tuple(name for group in SNAPSHOTS.values() for name in group)
CONTRASTS = (("source", "focused"), ("source", "brief"), ("focused", "brief"))


def screen_slots() -> dict[str, study.Slot]:
    return {
        f"x{n:02d}0{letter}": (task, i // 2 + 1, Runner.SOL if (n + i) % 2 else Runner.LUNA, "source")
        for n, task in enumerate(TASKS, 1)
        for i, letter in enumerate("abcdef")
    }


def trial_slots(rows: list[study.Attempt]) -> dict[str, study.Slot]:
    study.check_schedule(rows, screen_slots())
    selected = {a.task for a in rows if (a.model, a.effort) == Runner.SOL.value and not a.verified}
    order = {"source": "source", "optional": "brief", "directed": "focused"}
    return {
        "y" + key[1:]: (task, r, runner, order[slot])
        for key, (task, r, runner, slot) in study.assignments(TASKS).items()
        if task in selected
    }


def check_control(task: study.Task) -> None:
    if task.task not in SNAPSHOTS.get(task.base, ()):
        raise ValueError(f"Unexpected source for {task.task}")
    if task.skipped != 40 or task.passed < (890 if task.base == EARLY else 929):
        raise ValueError(f"Check the size of the regression suite for {task.task}")
    task.check_control("KotlinPoet", task.base)


def load(directory: Path = study.DATA) -> tuple[list[study.Attempt], list[study.Attempt]]:
    controls = study.records(directory / "screen-tasks.tsv", study.Task)
    if tuple(t.task for t in controls) != TASKS:
        raise ValueError("Expected all screened issues in order")
    for task in controls:
        check_control(task)
    by_name = {t.task: t for t in controls}
    screen = study.records(directory / "screen-runs.tsv", study.Attempt)
    for a in screen:
        a.check(by_name[a.task])
    slots = trial_slots(screen)
    path = directory / "screen-trials.tsv"
    if not slots:
        if path.exists():
            raise ValueError("No issues qualified")
        return screen, []
    trials = study.records(path, study.Attempt)
    study.check_schedule(trials, slots)
    for a in trials:
        a.check(by_name[a.task])
        if (a.kast_commit, a.version) != (screen[0].kast_commit, screen[0].version):
            raise ValueError("The two stages used different Kast installations")
    return screen, trials


if __name__ == "__main__":
    screen, trials = load()
    study.check_commands(screen + trials, study.records(study.DATA / "screen-queries.tsv", study.Command))
    print("Kast", screen[0].version, screen[0].kast_commit)
    for name in TASKS:
        print(name, {model.name: sum(a.verified for a in screen if a.task == name
                                    and (a.model, a.effort) == model.value) for model in Runner})
    print("Fresh comparisons", sorted({a.task for a in trials}))
    if trials:
        for runner in Runner:
            for baseline, treatment in CONTRASTS:
                print(runner.name, baseline, treatment, study.compare(trials, runner, treatment, baseline))
