"""A separate source-only screen determines which issues receive fresh three-way trials."""

from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

import agent_repairs as study
from agent_navigation import Runner


@dataclass(frozen=True)
class Sample:
    stem: str
    tasks: tuple[str, ...]
    screen_prefix: str
    trial_prefix: str
    policies: tuple[str, str, str]
    check_control: Callable[[study.Task], None]

    def screen_slots(self) -> dict[str, study.Slot]:
        return {
            f"{self.screen_prefix}{n:02d}0{letter}": (
                task, i // 2 + 1, Runner.SOL if (n + i) % 2 else Runner.LUNA, "source"
            )
            for n, task in enumerate(self.tasks, 1)
            for i, letter in enumerate("abcdef")
        }

    def trial_slots(self, rows: list[study.Attempt]) -> dict[str, study.Slot]:
        study.check_schedule(rows, self.screen_slots())
        selected = {a.task for a in rows if (a.model, a.effort) == Runner.SOL.value and not a.verified}
        order = dict(zip(study.POLICIES, self.policies, strict=True))
        return {
            self.trial_prefix + key[1:]: (task, r, runner, order[slot])
            for key, (task, r, runner, slot) in study.assignments(self.tasks).items()
            if task in selected
        }

    def load(self, directory: Path = study.DATA) -> tuple[list[study.Attempt], list[study.Attempt]]:
        controls = study.records(directory / f"{self.stem}-tasks.tsv", study.Task)
        if tuple(t.task for t in controls) != self.tasks:
            raise ValueError("Expected all screened issues in order")
        for task in controls:
            self.check_control(task)
        by_name = {t.task: t for t in controls}
        screen = study.records(directory / f"{self.stem}-runs.tsv", study.Attempt)
        for a in screen:
            a.check(by_name[a.task])
        slots = self.trial_slots(screen)
        path = directory / f"{self.stem}-trials.tsv"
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

    def report(self, contrasts: tuple[tuple[str, str], ...]) -> None:
        screen, trials = self.load()
        commands = study.records(study.DATA / f"{self.stem}-queries.tsv", study.Command)
        study.check_commands(screen + trials, commands)
        print("Kast", screen[0].version, screen[0].kast_commit)
        for name in self.tasks:
            print(name, {model.name: sum(a.verified for a in screen if a.task == name
                                        and (a.model, a.effort) == model.value) for model in Runner})
        print("Fresh comparisons", sorted({a.task for a in trials}))
        if trials:
            for runner in Runner:
                for baseline, treatment in contrasts:
                    print(runner.name, baseline, treatment, study.compare(trials, runner, treatment, baseline),
                          study.sensitivity(trials, runner, treatment, baseline))
