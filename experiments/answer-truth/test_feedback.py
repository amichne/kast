"""The public check and the search instructions vary independently."""

import unittest
from dataclasses import replace

import agent_repairs as study
from agent_navigation import Runner
from test_agent_repairs import attempt


class PublicFeedback(unittest.TestCase):
    def test_new_assignments_use_the_original_rotation_with_six_new_cells(self):
        slots = study.feedback_assignments()
        self.assertEqual(len(slots), 36)
        original = study.assignments(study.TASKS)
        self.assertFalse(set(slots) & set(original))
        for key, slot in slots.items():
            issue, number, runner, policy = original["r" + key[1:]]
            self.assertEqual(issue, "aliases")
            expected = {"source": "source", "optional": "checklist", "directed": "assisted"}[policy]
            self.assertEqual(slot, (issue, number, runner, expected))
            self.assertEqual(slots["u" + key[1:]], slots["v" + key[1:]])

    def test_only_the_suite_group_can_receive_test_results(self):
        for prefix, conditions in (("u", ("COMPILED", "COMPILE_FAILED,COMPILED")),
                                   ("v", ("PASS", "TEST_FAILED,PASS"))):
            for status in (*conditions, "COMPILE_FAILED", "-"):
                row = replace(attempt("aliases", 1, Runner.SOL, "checklist", 120),
                              id=prefix + "171a", public=status, checked=int(status != "-"))
                study.check_feedback(row)
            for status in (("TEST_FAILED", "PASS") if prefix == "u" else ("COMPILED", "PASS,COMPILED")):
                with self.subTest(prefix=prefix, public=status), self.assertRaises(ValueError):
                    study.check_feedback(replace(row, public=status))
        with self.assertRaises(ValueError):
            study.check_feedback(replace(row, id="f171a"))

    def test_feedback_contrasts_hold_policy_and_runner_constant(self):
        rows = []
        for key, (name, r, runner, policy) in study.feedback_assignments().items():
            tests = key.startswith("v")
            passes = runner == Runner.SOL and policy == "assisted" and tests and r > 1
            tokens = 100 * (r + 1) if tests else 50 * (r + 1)
            row = attempt(name, r, runner, policy, tokens, passes)
            rows.append(replace(row, id=key, public="TEST_FAILED,PASS" if tests else "COMPILED"))
        with self.assertRaises(ValueError):
            study.compare(rows, Runner.SOL, "assisted", "checklist")
        result = study.compare_feedback(rows, Runner.SOL, "assisted")
        self.assertEqual((result.baseline_verified, result.treatment_verified), (0, 2))
        self.assertAlmostEqual(result.ratio, 2)
        self.assertEqual(result.tokens_per_verified, (None, 450))
        self.assertEqual(study.compare_feedback(rows, Runner.LUNA, "assisted").treatment_verified, 0)
        self.assertEqual(study.compare_feedback(rows, Runner.SOL, "checklist").treatment_verified, 0)
        with self.assertRaises(ValueError):
            study.compare_feedback(rows[1:], Runner.SOL, "checklist")
        with self.assertRaises(ValueError):
            study.compare_feedback(rows, Runner.SOL, "directed")

    def test_only_graded_success_after_a_failed_first_check_is_recovery(self):
        row = attempt("aliases", 1, Runner.LUNA, "assisted", 300)
        rows = [replace(row, public=status, grade="PASS" if verified else "TEST_FAILED")
                for status, verified in [("TEST_FAILED,PASS", True), ("COMPILE_FAILED", True),
                                         ("TEST_FAILED,PASS", False), ("COMPILE_FAILED", False),
                                         ("PASS", False), ("PASS,TEST_FAILED", True), ("-", True)]]
        self.assertEqual(study.recoveries(rows, "TEST_FAILED"), (1, 2))
        self.assertEqual(study.recoveries(rows, "COMPILE_FAILED"), (1, 2))
        self.assertEqual(study.recoveries([], "COMPILE_FAILED"), (0, 0))
        with self.assertRaises(ValueError):
            study.recoveries(rows, "PASS")
