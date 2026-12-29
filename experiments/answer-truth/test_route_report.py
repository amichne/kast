"""Protect the case-level unit, unsuccessful attempts and measured wall clock."""

import json
import unittest

import ci_routes as routes
import route_report as report
from name_frequency import Arm
from overload_workspaces import POET


def receipt(case, arm, elapsed=10_000, *, omit=False):
    body = routes.example(case)
    query = 1000 if arm is Arm.KAST else 0
    return {
        "case": case.name, "arm": arm.value, "answer": body.split("\n", 1)[1] if omit else body,
        "main": "main", "kast": "release", "model": "sol", "revision": POET.revision, "tree": POET.tree,
        "commands": "3", "output_bytes": "1024", "session_ms": str(elapsed - query),
        "query_ms": str(query), "total_ms": str(elapsed), "timed_out": "0",
        "complete_reports": "5" if query else "0", "task_sha256": routes.fingerprint(case, arm),
    }


class RouteReportTest(unittest.TestCase):
    def test_optional_access_preserves_nonuse_and_includes_query_time_once(self):
        case = routes.lookup("choice-01")
        rows = [dict(receipt(case, arm), query_ms="0", complete_reports="0", navigation="[]",
                     session_ms="10000") for arm in Arm]
        result = report.analyze(rows, "tracer", 100, choice=True)
        self.assertEqual(0, result["navigation"]["users"])
        self.assertEqual(1, result["kast"]["attempts"])
        self.assertEqual(1.01, result["time_ratio_with_setup"])
        call = {"args": ["walk", "--name", "emit"], "exit": 10, "kind": "partial", "start_ns": 1,
                "end_ns": 15_000_001, "bytes": 120, "sha256": "a" * 64}
        help_row = dict(call, args=["walk", "--help"], kind="help", exit=0)
        rows[1]["navigation"] = json.dumps([help_row])
        self.assertEqual(0, report.analyze(rows, "tracer", 100, choice=True)["navigation"]["users"])
        rows[1]["navigation"] = json.dumps([help_row, dict(call, start_ns=16_000_000, end_ns=30_000_000)])
        result = report.analyze(rows, "tracer", 100, choice=True)
        self.assertEqual(1, result["navigation"]["users"])
        self.assertEqual(29, result["navigation"]["milliseconds"])
        self.assertEqual({"help": 1, "partial": 1}, result["navigation"]["kinds"])
        self.assertEqual(1.01, result["time_ratio_with_setup"])
        self.assertEqual(1, result["cases"][0]["answers"])
        for change in ({"query_ms": "1", "session_ms": "9999"}, {"complete_reports": "1"},
                       {"navigation": json.dumps([dict(call, kind="complete")])}):
            with self.assertRaises(ValueError):
                report.analyze([rows[0], {**rows[1], **change}], "tracer", 100, choice=True)
        with self.assertRaises(ValueError):
            report.analyze([{**rows[0], "navigation": rows[1]["navigation"]}, rows[1]], "tracer", 100, choice=True)

    def test_time_windows_include_every_startup_and_only_exact_deliveries(self):
        first, second, third = list(routes.catalog().values())[:3]
        rows = [receipt(first, Arm.SOURCE, 300000), receipt(first, Arm.KAST, 290000),
                receipt(second, Arm.SOURCE, 600001), receipt(second, Arm.KAST, 290001),
                receipt(third, Arm.SOURCE, omit=True), receipt(third, Arm.KAST, omit=True)]
        pairs = report.paired(rows, [first.name, second.name, third.name])
        result = report.summarize(pairs, cold_ms=10000)
        self.assertEqual(2, result["kast"]["no_omissions"])
        self.assertEqual({"95": 3, "99": 3}, result["kast"]["quality_at_least_percent"])
        sensitivity = result["setup_each_time"]
        self.assertEqual(320000 / 3, sensitivity["break_even_ms"])
        self.assertEqual({"5": {"source": 1, "kast": 1}, "10": {"source": 1, "kast": 2}},
                         sensitivity["exact_within_minutes"])
        self.assertEqual(0, report.summarize(pairs[2:])["setup_each_time"]["break_even_ms"])
        slower = report.paired([receipt(first, Arm.SOURCE), receipt(first, Arm.KAST, 10500)], [first.name])
        self.assertIsNone(report.summarize(slower)["setup_each_time"]["break_even_ms"])

    def test_quality_cutoffs_count_each_set_once_including_invalid_rows(self):
        first, second = list(routes.catalog().values())[:2]
        rows = [receipt(first, Arm.SOURCE), receipt(first, Arm.KAST),
                receipt(second, Arm.SOURCE), receipt(second, Arm.KAST)]
        # A malformed row increases the denominator even if every required test has a valid proof.
        rows[1]["answer"] += "junk\n" * 12
        rows[3]["answer"] += "junk\n" * 45
        pairs = report.paired(rows, [first.name, second.name])
        result = report.summarize(pairs)
        self.assertEqual({"95": 2, "99": 2}, result["source"]["quality_at_least_percent"])
        self.assertEqual({"95": 1, "99": 0}, result["kast"]["quality_at_least_percent"])
        self.assertEqual(2, result["kast"]["no_omissions"])
        self.assertEqual(0, result["kast"]["exact_selections"])

    def test_retains_a_decline_and_checks_the_other_pairs_without_it(self):
        cases = list(routes.catalog().values())[:2]
        rows = [receipt(c, arm) for c in cases for arm in Arm]
        rows[0].update(timed_out="1", total_ms="1500000", session_ms="1500000",
                       commands="0", output_bytes="0", answer="")
        pairs = report.paired(rows, [c.name for c in cases])
        self.assertEqual(1, report.summarize(pairs)["source"]["timeouts"])
        self.assertEqual(1510000, report.summarize(pairs)["source"]["total_ms"])
        result = report.without_timeouts(pairs, 500)
        assert result is not None
        self.assertEqual(1, result["source"]["attempts"])
        self.assertEqual(1, result["kast"]["attempts"])
        self.assertEqual(1, result["both_exact"])
        self.assertEqual(1.05, result["time_ratio_with_setup"])
        self.assertIsNone(report.without_timeouts(pairs[:1], 0))
        for change in ({"output_bytes": "10"}, {"timed_out": "0"}):
            with self.assertRaises(ValueError):
                report.paired([dict(rows[0], **change), rows[1]], [cases[0].name])

    def test_price_threshold_uses_verified_plans_and_first_use_charges_each_wait(self):
        first, second, third = list(routes.catalog().values())[:3]
        rows = [receipt(first, Arm.SOURCE, 13000, omit=True), receipt(first, Arm.KAST),
                receipt(second, Arm.SOURCE, 17000), receipt(second, Arm.KAST),
                receipt(third, Arm.SOURCE, 21000), receipt(third, Arm.KAST, omit=True)]
        pairs = report.paired(rows, [first.name, second.name, third.name])
        result = report.summarize(pairs, cold_ms=5000)
        self.assertEqual(1.0, result["break_even_spend_ratio"])
        self.assertEqual(2.0, report.summarize(pairs[:2])["break_even_spend_ratio"])
        self.assertIsNone(report.summarize(pairs[:1])["break_even_spend_ratio"])
        self.assertIsNone(report.summarize(pairs[2:])["break_even_spend_ratio"])
        self.assertEqual(35000 / 51000, result["time_ratio_with_setup"])
        self.assertEqual(45000 / 51000, result["setup_each_time"]["time_ratio"])
        self.assertEqual({"kast": 1, "source": 0, "faster_but_worse": 2, "same_time": 0},
                         result["setup_each_time"]["faster_without_quality_loss"])
        self.assertEqual(1, report.summarize(pairs[:1], cold_ms=3000)["setup_each_time"][
            "faster_without_quality_loss"]["same_time"])

    def test_stability_compares_the_same_cases_without_counting_repeats_as_new_pairs(self):
        first, second, third = list(routes.catalog().values())[:3]
        cases = [first.name, second.name, third.name]
        initial = [receipt(first, Arm.SOURCE, 20000, omit=True), receipt(first, Arm.KAST),
                   receipt(second, Arm.SOURCE), receipt(second, Arm.KAST, 15000),
                   receipt(third, Arm.SOURCE, 16000), receipt(third, Arm.KAST, omit=True)]
        repeat = [receipt(first, Arm.SOURCE, 19000, omit=True), receipt(first, Arm.KAST),
                  receipt(second, Arm.SOURCE), receipt(second, Arm.KAST, 13000),
                  receipt(third, Arm.SOURCE, 16000, omit=True), receipt(third, Arm.KAST)]
        result = report.stability(initial, list(reversed(repeat)), cases)
        self.assertEqual(3, result["sets"])
        self.assertEqual(1, result["kast"]["higher_quality_twice"])
        self.assertEqual(2, result["kast"]["faster_twice"])
        self.assertEqual(1, result["kast"]["faster_without_loss_twice"])
        self.assertEqual(2, result["kast"]["exact_twice"])
        self.assertEqual(1, result["source"]["exact_twice"])
        self.assertEqual(1, result["source"]["faster_without_loss_twice"])
        with self.assertRaises(ValueError):
            report.stability(initial, initial, cases)
        with self.assertRaises(ValueError):
            report.stability(initial, repeat[:-1], cases)
        with self.assertRaises(ValueError):
            report.stability(initial, [dict(row, model="changed") for row in repeat], cases)

    def test_repeat_reports_the_same_subset_with_four_actual_submissions(self):
        first, second = list(routes.catalog().values())[:2]
        names = [first.name, second.name]
        initial = [receipt(first, Arm.SOURCE, 15000), receipt(first, Arm.KAST),
                   receipt(second, Arm.SOURCE), receipt(second, Arm.KAST)]
        repeat = [receipt(first, Arm.SOURCE, 13000), receipt(first, Arm.KAST),
                  receipt(second, Arm.SOURCE), receipt(second, Arm.KAST)]
        initial[2].update(timed_out="1", total_ms="1500000", session_ms="1500000", answer="")
        result = report.stability(initial, repeat, names)
        self.assertEqual(2, result["sets"])
        self.assertEqual(2, result["kast"]["exact_twice"])
        both = result["four_submissions"]
        self.assertEqual(1, both["sets"])
        self.assertEqual(1, both["kast"]["exact_twice"])
        self.assertEqual(1, both["kast"]["faster_without_loss_twice"])
        repeat[1].update(timed_out="1", total_ms="1501000", session_ms="1500000", answer="")
        self.assertEqual(0, report.stability(initial, repeat, names)["four_submissions"]["sets"])

    def test_compare_walks_separates_record_changes_from_coverage_and_missing_digests(self):
        first = [{"case": "routes-01", "label": label, "record_sha256": "a" * 64,
                  "state": "COMPLETE", "gaps": "-", "limitations": "-", "shortest_tests": "T001",
                  "milliseconds": "100", "sha256": "b" * 64} for label in ("F01", "F02", "F03", "F04")]
        repeat = [dict(row, milliseconds="200", sha256="c" * 64) for row in first]
        repeat[1].update(state="PARTIAL", gaps="LIMIT", limitations="STATIC", shortest_tests="-")
        repeat[2]["record_sha256"] = "d" * 64
        first[3]["record_sha256"] = repeat[3]["record_sha256"] = "-"
        result = report.compare_walks(first, list(reversed(repeat)))
        self.assertEqual(4, result["walks"])
        self.assertEqual(1, result["unchanged"])
        self.assertEqual({"routes-01/F02": ["state", "gaps", "limitations", "shortest_tests"],
                          "routes-01/F03": ["record_sha256"]}, result["changed"])
        self.assertEqual(["routes-01/F04"], result["unverifiable"])
        for other in (repeat[:-1], repeat + [repeat[0]], [dict(r, record_sha256="") for r in repeat]):
            with self.assertRaises(ValueError):
                report.compare_walks(first, other)

    def test_report_support_counts_tests_once_and_preserves_partial_status(self):
        case = next(iter(routes.catalog().values()))
        tests = sorted(case.expected)[:3]
        row = receipt(case, Arm.KAST)
        row["complete_reports"] = "1"
        ids = [" ".join(tests[:2]), " ".join(tests[1:]), tests[0], "-", "-"]
        queries = [
            {"case": case.name, "main": row["main"], "kast": row["kast"], "milliseconds": "200",
             "label": label, "state": "COMPLETE" if label == "F01" else "PARTIAL", "shortest_tests": tests}
            for (label, _), tests in zip(case.labelled, ids, strict=True)
        ]
        self.assertEqual({"complete": 2, "partial_only": 1, "unmatched": len(case.expected) - 3},
                         report.support([row], queries))
        for change in ({"milliseconds": "10"}, {"label": "F04"}, {"shortest_tests": "T999"},
                       {"state": "PARTIAL"}, {"main": "other"}, {"kast": "other"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                report.support([row], [dict(queries[0], **change), *queries[1:]])
        with self.assertRaises(ValueError):
            report.support([row], queries[:-1])

    def test_productivity_separates_fast_but_worse_work_and_charges_every_attempt(self):
        cases = list(routes.catalog().values())[:4]
        rows = []
        for case, (source_time, kast_time, error) in zip(
            cases, [(20000, 10000, None), (30000, 12000, Arm.KAST), (11000, 18000, None),
                    (17000, 17000, Arm.SOURCE)], strict=True
        ):
            rows.extend([receipt(case, Arm.SOURCE, source_time, omit=error is Arm.SOURCE),
                         receipt(case, Arm.KAST, kast_time, omit=error is Arm.KAST)])
        pairs = report.paired(rows, [c.name for c in cases])
        result = report.summarize(pairs, cold_ms=5000)
        self.assertEqual({"kast": 1, "source": 1, "faster_but_worse": 1, "same_time": 1},
                         result["faster_without_quality_loss"])
        self.assertAlmostEqual(3 * 3_600_000 / 78000, result["source"]["exact_per_hour"])
        self.assertAlmostEqual(3 * 3_600_000 / 57000, result["kast"]["exact_per_hour"])
        self.assertAlmostEqual(3 * 3_600_000 / 62000, result["kast"]["exact_per_hour_with_setup"])
        self.assertEqual(0, report.summarize(pairs[1:2])["kast"]["exact_per_hour"])

    def test_charge_queries_and_all_attempts_even_where_one_success_is_missing(self):
        first, second = list(routes.catalog().values())[:2]
        rows = [receipt(first, Arm.SOURCE, 20000, omit=True), receipt(first, Arm.KAST),
                receipt(second, Arm.SOURCE, 30000), receipt(second, Arm.KAST, 12000)]
        pairs = report.paired(rows, [first.name, second.name])
        result = report.summarize(pairs, cold_ms=5000)
        self.assertEqual(1, result["quality"]["kast_better"])
        self.assertEqual(1, result["quality"]["tied"])
        self.assertEqual(1, result["source"]["exact_selections"])
        self.assertEqual(2, result["kast"]["exact_selections"])
        self.assertEqual(1, result["selection"]["kast_better"])
        self.assertEqual(1, result["both_exact"])
        self.assertEqual((30000, 12000), (result["both_source_ms"], result["both_kast_ms"]))
        self.assertEqual(50000, result["source"]["ms_per_exact"])
        self.assertEqual(11000, result["kast"]["ms_per_exact"])
        self.assertEqual(2000, result["kast"]["query_ms"])
        expected = len(first.expected) + len(second.expected)
        self.assertEqual(expected - 1, result["source"]["valid"])
        bins = result["source"]["depths"]
        self.assertEqual([1, 2, 3, 4], [row["calls"] for row in bins])
        self.assertEqual(expected, sum(row["required"] for row in bins))
        self.assertEqual(expected - 1, sum(row["valid"] for row in bins))
        lost = next(row for row in bins if row["required"] != row["valid"])
        self.assertEqual(first.expected[min(first.expected)], lost["calls"])
        self.assertEqual(60000 * expected / 27000, result["kast"]["proofs_per_minute_with_setup"])
        self.assertAlmostEqual(0.44, result["time_ratio"])
        self.assertAlmostEqual(0.54, result["time_ratio_with_setup"])
        self.assertEqual([0.4, 0.5], result["leave_one_out_time_ratio"])
        self.assertEqual([0.0, 1.0 - (len(first.expected) - 1) / len(first.expected)],
                         result["leave_one_out_quality_change"])
        self.assertIsNone(report.summarize(pairs[:1])["leave_one_out_time_ratio"])
        self.assertEqual(2, len(report.by_case(pairs)))
        details = report.by_case(pairs)[0]
        self.assertEqual(first.name, details["case"])
        self.assertEqual(1000, details["query_ms"])
        self.assertEqual(20000, details["source_ms"])
        self.assertEqual(10000, details["kast_ms"])
        self.assertEqual(1, details["source_missed"])
        self.assertEqual(0, details["kast_missed"])
        self.assertNotIn("answer", details)
        self.assertIsNone(report.summarize(pairs[:1])["source"]["ms_per_exact"])

    def test_reject_mixed_builds_missing_rows_and_unearned_credit_after_timeout(self):
        first = next(iter(routes.catalog().values()))
        src, kast = receipt(first, Arm.SOURCE), receipt(first, Arm.KAST)
        for other in ([kast, kast], [], [dict(kast, timed_out="1", session_ms="1500000", total_ms="1501000")],
                      [dict(kast, model="other")], [dict(kast, query_ms="0")], [dict(kast, task_sha256="other")],
                      [dict(kast, main="other")], [dict(kast, revision="other")]):
            with self.subTest(n=len(other)), self.assertRaises(ValueError):
                report.paired([src, *other], [first.name])
        kast.update(timed_out="1", session_ms="1500000", total_ms="1501000", answer="")
        pairs = report.paired([src, kast], [first.name])
        result = report.summarize(pairs)
        self.assertEqual(0, result["kast"]["valid"])
        self.assertEqual(1, result["kast"]["timeouts"])
        self.assertEqual(1, result["quality"]["source_better"])
        self.assertEqual(1501000, result["kast"]["total_ms"])
