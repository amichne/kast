"""Check paired outcomes, distinct tests, and time charged to failed attempts."""

import unittest

import change_impact as impact
import impact_report as report
from name_frequency import Arm
from overload_workspaces import POET


def record(case, arm, ms, exact=True):
    answer = "\n".join(f"{k} {t} {d}" for (k, t), d in sorted(case.expected.items()))
    if not exact:
        answer = "\n".join(answer.splitlines()[1:])
    query = 50 if arm == Arm.KAST else 0
    return {
        "case": case.name, "arm": arm.value, "answer": answer, "commands": "4", "output_bytes": "1200",
        "main": "rev", "kast": "1", "revision": POET.revision, "tree": POET.tree, "model": "owner",
        "session_ms": str(ms-query), "total_ms": str(ms), "query_ms": str(query),
        "complete_reports": "5" if query else "0", "task_sha256": impact.fingerprint(case, arm),
    }


class ReportTest(unittest.TestCase):
    def test_time_per_success_uses_failures_and_exposes_when_undefined(self):
        first, second = list(impact.catalog().values())[:2]
        rows = [record(first, Arm.SOURCE, 500, False), record(second, Arm.SOURCE, 300),
                record(first, Arm.KAST, 300), record(second, Arm.KAST, 250)]
        pairs = report.paired(rows, [first.name, second.name], impact)
        result = report.summarize(pairs)
        self.assertEqual(1, result["kast_only"])
        self.assertEqual(800, result["source"]["ms_per_exact"])
        self.assertEqual(275, result["kast"]["ms_per_exact"])
        self.assertEqual(100, result["kast"]["query_ms"])
        self.assertEqual(1, result["source"]["missed"])
        self.assertEqual(1, result["both_exact"])
        self.assertEqual(300, result["both_source_ms"])
        self.assertIsNone(report.summarize(pairs[:1])["source"]["ms_per_exact"])

    def test_rejects_missing_duplicated_mismatched_or_undercharged_pairs(self):
        case = next(iter(impact.catalog().values()))
        source = record(case, Arm.SOURCE, 300)
        kast = record(case, Arm.KAST, 250)
        for rows in ([source], [source, source, kast], [source, dict(kast, task_sha256="wrong")],
                     [source, dict(kast, model="other")], [source, dict(kast, main="different")],
                     [source, dict(kast, total_ms="200")], [source, dict(kast, revision="old")]):
            with self.subTest(rows=len(rows)), self.assertRaises(ValueError):
                report.paired(rows, [case.name], impact)
