"""Keep search guidance and Kast access distinct on the date and time sample."""

import csv
import unittest
from dataclasses import asdict, replace
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_repairs as study
import date_repairs as dates
from agent_navigation import Runner
from test_agent_repairs import attempt


def attempts(slots):
    return [replace(attempt(*slot, 100), id=key) for key, slot in slots.items()]


class DateRepairTest(unittest.TestCase):
    def test_fresh_only_after_sol_miss_on_the_same_snapshot(self):
        slots = dates.screen_slots()
        self.assertEqual(len(slots), 42)
        self.assertEqual(slots["q010a"], ("isoweek", 1, Runner.SOL, "source"))
        self.assertEqual(slots["q070f"], ("tzcontext", 3, Runner.LUNA, "source"))
        rows = attempts(slots)
        rows[1] = replace(rows[1], grade="TEST_FAILED", failed=1, passed=9)
        self.assertFalse(dates.trial_slots(rows))
        with self.assertRaises(ValueError):
            dates.trial_slots(rows[1:])
        rows[7] = replace(rows[7], grade="TEST_FAILED", failed=1, passed=9)
        trials = dates.trial_slots(rows)
        self.assertEqual(len(trials), 18)
        self.assertEqual(trials["z021a"], ("construct", 1, Runner.LUNA, "checklist"))
        self.assertEqual(trials["z022a"], ("construct", 2, Runner.SOL, "assisted"))
        fresh = attempts(trials)
        with self.assertRaises(ValueError):
            study.check_schedule([rows[7], *fresh[1:]], trials)
        with self.assertRaises(ValueError):
            study.check_schedule([replace(fresh[0], policy="assisted"), *fresh[1:]], trials)

    def test_checklist_does_not_have_kast_access(self):
        task = study.Task("isoweek", "kotlinx-datetime", dates.BASES["isoweek"], "1" * 40,
                          "COMPILE_FAILED", 0, 560, 1, "b" * 64, "c" * 64, "d" * 64, "e" * 64, "f" * 64)
        dates.check_control(task)
        row = replace(attempt("isoweek", 1, Runner.SOL, "checklist", 100), passed=560)
        row.check(task)
        called = replace(row, semantic=5, shell=row.shell - 5, queries="find=0")
        with self.assertRaises(ValueError):
            called.check(task)
        replace(called, policy="assisted").check(task)
        for change in ({"task": "construct"}, {"skipped": 2}, {"passed": 541}, {"project": "http4k"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                dates.check_control(replace(task, **change))

    def test_checklist_can_help_even_if_adding_kast_doesnt(self):
        rows = [attempt("parse", r, Runner.SOL, arm, cost, r <= successes)
                for arm, cost, successes in [("source", 100, 1), ("checklist", 80, 3), ("assisted", 90, 2)]
                for r in study.ROUNDS]
        observed = [study.compare(rows, Runner.SOL, after, before) for before, after in dates.CONTRASTS]
        self.assertEqual([(r.baseline_verified, r.treatment_verified) for r in observed], [(3, 2), (1, 2), (1, 3)])
        self.assertAlmostEqual(observed[0].ratio, 90 / 80)
        self.assertAlmostEqual(observed[1].ratio, 90 / 100)
        self.assertAlmostEqual(observed[2].ratio, 80 / 100)
        with self.assertRaises(ValueError):
            study.compare(rows, Runner.SOL, "assisted", "optional")

    def test_read_all_screens_before_trials_and_reject_mixed_installations(self):
        def write(path, rows):
            with path.open("w", newline="") as stream:
                writer = csv.DictWriter(stream, fieldnames=asdict(rows[0]).keys(), delimiter="\t")
                writer.writeheader()
                writer.writerows(map(asdict, rows))

        controls = [
            study.Task(task, "kotlinx-datetime", dates.BASES[task], "f" * 40, "TEST_FAILED", 1,
                       dates.BASELINE[task] + 1, 1, "b" * 64, "c" * 64, "d" * 64, "e" * 64, "f" * 64)
            for task in dates.TASKS
        ]

        def passing(slots):
            return [replace(a, public="COMPILED", passed=dates.BASELINE[a.task] + 1) for a in attempts(slots)]

        with TemporaryDirectory() as tmp:
            directory = Path(tmp)
            write(directory / "date-tasks.tsv", controls)
            screened = passing(dates.screen_slots())
            write(directory / "date-runs.tsv", screened)
            self.assertEqual(dates.load(directory), (screened, []))
            trial_path = directory / "date-trials.tsv"
            trial_path.touch()
            with self.assertRaises(ValueError):
                dates.load(directory)
            screened[0] = replace(screened[0], grade="TEST_FAILED", failed=1, passed=dates.BASELINE["isoweek"])
            write(directory / "date-runs.tsv", screened)
            fresh = passing(dates.trial_slots(screened))
            write(trial_path, fresh)
            self.assertEqual(dates.load(directory), (screened, fresh))
            write(trial_path, [replace(a, version="0.0.2") for a in fresh])
            with self.assertRaisesRegex(ValueError, "different Kast"):
                dates.load(directory)
