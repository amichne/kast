import json
import tempfile
import unittest
from pathlib import Path

import analysis


def write(root: Path, task: str, arm: str, bound: int, tokens: int, void=None, account="ABSENT") -> None:
    directory = root / f"{task}.{arm}"
    directory.mkdir(parents=True)
    episode = {"task": task, "arm": arm, "void": void, "end": "COMPLETED", "phases": {"participant_seconds": 60.0},
               "trace": {"total_tokens": tokens, "output_tokens": 10, "tool_calls": 4, "kast_tool_calls": 0}}
    grade = {"task": task, "patch_state": "COMPILED", "basis": "COMPILER", "must_migrate": 12, "still_bound": bound,
             "must_migrate_counts": {"MISSED": bound, "UNCHANGED_LINE": 0, "STILL_BOUND": 0, "MIGRATED": 12 - bound, "EDITED_UNVERIFIED": 0},
             "differs_from_fix": [], "new_uses": [], "account": {"state": account}}
    (directory / "episode.json").write_text(json.dumps(episode))
    (directory / "grade.json").write_text(json.dumps(grade))


class SignTestTest(unittest.TestCase):
    def test_hand_computed_values(self):
        # Six pairs one way: 2 * (1/2)^6 = 0.03125. Five: 0.0625. Seven against one of eight: 2 * 9/256.
        self.assertAlmostEqual(0.03125, analysis.sign_test([1] * 6 + [0] * 4).p_value)
        self.assertAlmostEqual(0.0625, analysis.sign_test([2] * 5).p_value)
        self.assertAlmostEqual(18 / 256, analysis.sign_test([1] * 7 + [-1]).p_value)
        self.assertEqual(1.0, analysis.sign_test([0, 0, 0]).p_value)
        self.assertEqual(1.0, analysis.sign_test([1, -1]).p_value)
        self.assertEqual((2, 1, 3), (lambda t: (t.source_worse, t.kast_worse, t.ties))(analysis.sign_test([3, 1, -2, 0, 0, 0])))

    def test_six_pairs_one_way_are_the_fewest_for_alpha(self):
        self.assertEqual(6, analysis.pairs_for_significance())
        self.assertEqual(20, analysis.tasks_needed(3, 10))
        self.assertIsNone(analysis.tasks_needed(0, 10))


class ReportTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)

    def tearDown(self):
        self.directory.cleanup()

    def test_report_pairs_the_arms_and_leaves_out_a_voided_task(self):
        write(self.root, "t1", "source", 2, 100)
        write(self.root, "t1", "kast", 0, 200, account="EQUAL")
        write(self.root, "t2", "source", 0, 100)
        write(self.root, "t2", "kast", 0, 50)
        write(self.root, "t3", "source", 5, 100, void="KAST_IN_SOURCE_ARM")
        write(self.root, "t3", "kast", 0, 100)
        result = analysis.report(self.root)
        self.assertEqual((3, 2, ["t3"], [2, 0]), (result["tasks"], result["analyzed_pairs"], result["voided_tasks"], result["differences"]))
        self.assertEqual({"source_worse": 1, "kast_worse": 0, "ties": 1, "p_value": 1.0, "alpha": 0.05,
                          "pairs_needed_one_direction": 6}, result["sign_test"])
        self.assertEqual((12, 1, 1.0, 1), (result["tasks_needed_at_pilot_rate"], result["tasks_where_source_left_none"],
                                           result["token_ratio_geometric_mean"], result["accounts_equal_to_oracle"]))
        self.assertEqual(2, result["totals"]["source"]["still_bound"])

    def test_a_task_with_one_arm_is_a_named_error(self):
        write(self.root, "t1", "source", 2, 100)
        with self.assertRaises(analysis.AnalysisError) as raised:
            analysis.report(self.root)
        self.assertEqual("INCOMPLETE_PAIR", raised.exception.name)


if __name__ == "__main__":
    unittest.main()
