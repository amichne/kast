"""Controls for the separate source screen and fresh backports."""

import unittest
from dataclasses import replace

import agent_repairs as study
import repair_screen as screen
from agent_navigation import Runner
from test_agent_repairs import attempt


def sessions(slots):
    return [replace(attempt(*slot, 300), id=key) for key, slot in slots.items()]


class ScreenTest(unittest.TestCase):
    def test_screen_is_balanced_and_uses_only_source(self):
        slots = screen.screen_slots()
        self.assertEqual(len(slots), 6 * len(screen.TASKS))
        self.assertEqual(slots["x010a"], ("contexts", 1, Runner.SOL, "source"))
        self.assertEqual(slots["x020f"], ("reflection", 3, Runner.SOL, "source"))
        for task in screen.TASKS:
            self.assertEqual({v[1:] for v in slots.values() if v[0] == task},
                             {(r, runner, "source") for r in study.ROUNDS for runner in Runner})
        rows = sessions(slots)
        self.assertEqual(screen.trial_slots(rows), {})
        with self.assertRaises(ValueError):
            screen.trial_slots(rows[:-1])

    def test_luna_miss_cannot_select_an_issue_or_reuse_a_screen_observation(self):
        rows = sessions(screen.screen_slots())
        for n in (1, 7):
            rows[n] = replace(rows[n], grade="TEST_FAILED", failed=1, passed=9)
        slots = screen.trial_slots(rows)
        self.assertEqual(len(slots), 18)
        self.assertEqual({v[0] for v in slots.values()}, {"reflection"})
        self.assertEqual(slots["y021a"], ("reflection", 1, Runner.LUNA, "brief"))
        self.assertEqual(slots["y021b"], ("reflection", 1, Runner.SOL, "brief"))
        self.assertEqual(slots["y022a"], ("reflection", 2, Runner.SOL, "focused"))
        fresh = sessions(slots)
        with self.assertRaises(ValueError):
            study.check_schedule([rows[7], *fresh[1:]], slots)
        for runner in Runner:
            for before, after in screen.CONTRASTS:
                value = study.compare(fresh, runner, after, before)
                self.assertEqual((value.pairs, value.both, value.ratio), (3, 3, 1))

    def test_reject_source_switch_or_reduced_regression_set(self):
        task = study.Task("contexts", "KotlinPoet", screen.EARLY, "1" * 40, "COMPILE_FAILED",
                          0, 916, 40, "b" * 64, "c" * 64, "d" * 64, "e" * 64, "f" * 64)
        screen.check_control(task)
        for change in ({"base": screen.LATE}, {"task": "field"}, {"skipped": 39}, {"passed": 889},
                       {"project": "http4k"}, {"reference": "bad"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                screen.check_control(replace(task, **change))
