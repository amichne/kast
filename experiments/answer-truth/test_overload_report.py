"""Use the case as the unit for exact outcomes and include every attempt in delivery time."""

import unittest

from name_frequency import Arm
import overload_migration as m
import overload_report as report
from overload_session import control
from overload_workspaces import PROJECTS


def row(b, arm, ms=100, query=0, fail=False):
    patch = m.Patch(frozenset() if fail else b.edits)
    project = PROJECTS[b.project]
    return dict(**control(b, arm, patch), session_ms=str(ms), query_ms=str(query), total_ms=str(ms + query),
                commands="3", output_bytes="500", compiled="True", revision=project.revision,
                tree=project.tree, main="main", kast="1", model="Sol")


class ResultTest(unittest.TestCase):
    def test_failed_work_is_charged_once_and_complete_pairs_are_reported_separately(self):
        first, second = list(m.catalog().values())[:2]
        rows = [
            row(first, Arm.KAST, 50, 20), row(first, Arm.SOURCE, 100, fail=True),
            row(second, Arm.SOURCE, 200), row(second, Arm.KAST, 250, 30),
        ]
        pairs = report.pairs(rows, [first.name, second.name])
        result = report.summary(pairs)
        self.assertEqual((1, 0), (result["kast_only"], result["source_only"]))
        self.assertEqual(300, result["source"]["ms_per_exact"])
        self.assertEqual(175, result["kast"]["ms_per_exact"])
        self.assertEqual(1, result["both_exact"])
        self.assertEqual(280, result["both_kast_ms"])
        self.assertEqual(200, result["both_source_ms"])
        self.assertEqual(1, result["source"]["compiled_but_wrong"])
        self.assertIsNone(report.summary(pairs[:1])["source"]["ms_per_exact"])

    def test_missing_duplicate_version_drift_or_ignored_query_cost_invalidates_pair(self):
        b = next(iter(m.catalog().values()))
        source, kast = row(b, Arm.SOURCE), row(b, Arm.KAST, query=10)
        for rows in ([source], [source, source, kast], [source, kast, kast],
                     [source, dict(kast, kast="2")], [source, dict(kast, total_ms="100")],
                     [source, dict(kast, task_sha256="changed")], [source, dict(kast, compiled="False")]):
            with self.subTest(n=len(rows)), self.assertRaises(ValueError):
                report.pairs(rows, [b.name])
