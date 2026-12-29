"""Use the same impact assertion for direct calls, shortest distances and duplicate evidence."""

import hashlib
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import change_impact as impact
import impact_session as delivery
from name_frequency import Arm


class ImpactTest(unittest.TestCase):
    def test_partial_walk_receipt_reports_actual_coverage_and_rejects_changed_metadata(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "evidence").mkdir()
            raw = json.dumps({"walk": {"relation": "CALLERS", "depth": 3}, "records": [{}, {}],
                              "completeness": {"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE"]},
                              "unproven": {"limitations": ["WORK_LIMIT_REACHED"]}}).encode()
            (root / "evidence/F01.json").write_bytes(raw)
            row = {"label": "F01", "exit": "10", "milliseconds": "1300", "bytes": str(len(raw)),
                   "state": "PARTIAL", "sha256": hashlib.sha256(raw).hexdigest()}
            receipt = delivery.walk_receipt(root, row, 3)
            self.assertEqual(2, receipt["records"])
            self.assertEqual("NOT_EXHAUSTIVE", receipt["gaps"])
            self.assertEqual("WORK_LIMIT_REACHED", receipt["limitations"])
            for bad in (dict(row, exit="0"), dict(row, state="COMPLETE"), dict(row, bytes="3"),
                        dict(row, sha256="other"), dict(row, milliseconds="-1")):
                with self.assertRaises(ValueError):
                    delivery.walk_receipt(root, bad, 3)
            with self.assertRaises(ValueError):
                delivery.walk_receipt(root, row, 4)

    def test_unresolved_graph_endpoints_and_duplicate_definitions_are_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            graph = root / "graph.tsv"
            declaration = "D\tsrc/main/A.kt:1\tload\tfalse\n"
            for wrong in (declaration, "C\tsrc/main/A.kt:1\tmissing:2\t6\n"):
                graph.write_text(declaration + wrong)
                with self.assertRaises(ValueError):
                    impact.select(graph, root / "key", root / "inventory")

    def test_shortest_distance_survives_two_paths_a_cycle_and_the_depth_bound(self):
        callers = {"change": {"a", "b"}, "a": {"b", "test"}, "b": {"a", "c"}, "c": {"test", "x"}, "x": {"tooFar"}}
        self.assertEqual({"a": 1, "b": 1, "c": 2, "test": 2, "x": 3}, impact.walk("change", callers))

    def test_right_test_wrong_distance_and_right_test_wrong_root_both_fail(self):
        case = impact.Case("trial", (
            impact.Root("f", "src/main/F.kt", 11, 10, {"T001": 1, "T002": 3}),
            impact.Root("g", "src/main/F.kt", 21, 51, {"T003": 2}),
        ))
        with patch.object(impact, "catalog", return_value={"trial": case}):
            [test] = impact.generate_tests()
            self.assertNotIn("T003", test["vars"]["task"])
            self.assertNotIn("evidence/", impact.instructions(case, Arm.SOURCE))
            self.assertIn("evidence/", impact.instructions(case, Arm.KAST))
            correct = "F02 T003 2\nF01 T001 1\nF01 T002 3\n"
            self.assertTrue(impact.get_assert(correct, test)["pass"])
            for wrong in (correct.replace("T002 3", "T002 2"), correct.replace("F02", "F01"),
                          correct + "F02 T001 1", correct + "F02 T003 2", correct[11:], "", "none"):
                with self.subTest(answer=wrong):
                    self.assertFalse(impact.get_assert(wrong, test)["pass"])
            shifted = impact.score(case, correct.replace("T002 3", "T002 2"))
            self.assertEqual((0, 0, 1), (shifted.missed, shifted.extra, shifted.wrong_depth))

    def test_frozen_cases_clear_both_solved_sizes_without_reusing_a_root(self):
        cases = list(impact.catalog().values())
        self.assertEqual(25, len(cases))
        self.assertEqual(125, len({(r.file, r.line) for c in cases for r in c.roots}))
        self.assertEqual(13955, sum(len(c.expected) for c in cases))
        self.assertEqual(10425, sum(d > 1 for c in cases for d in c.expected.values()))
        self.assertEqual(6, len(impact.screen()))
        with impact.TESTS.open() as stream:
            tests = [row.split("\t", 1)[0] for row in stream.read().splitlines()[1:]]
        self.assertEqual([f"T{i:03}" for i in range(1, 826)], tests)
        known = set(tests)
        for c in cases:
            self.assertEqual(5, len(c.roots))
            self.assertGreater(sum(r.direct_lines for r in c.roots), 56)
            self.assertGreater(len(c.expected), 56)
            self.assertTrue(all(test in known and depth in (1, 2, 3) for (_, test), depth in c.expected.items()))
