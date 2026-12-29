"""A selected but poorly explained test can still execute changed code."""

import unittest

import ci_routes as routes
import route_execution as trace


class ExecutionTest(unittest.TestCase):
    def test_frozen_outcomes_match_and_include_the_debugger_example(self):
        plain = trace.load(trace.HERE / "routes-entries-plain.tsv")
        traced = trace.load(trace.HERE / "routes-entries.tsv")
        concrete = set(trace.targets().values()) - {"routes-03/F03"}
        entries = trace.compare(plain, traced, concrete)
        self.assertEqual(825, len(plain))
        self.assertEqual(848, sum(int(n) for n, _ in plain.values() if n.isdecimal()))
        self.assertEqual(concrete, entries.keys())
        self.assertIn("T298", entries["routes-01/F03"])
        results = [trace.coverage(c, "", entries) for c in routes.catalog().values()]
        self.assertEqual(9210, sum(r["required_entered"] for r in results))
        self.assertEqual(10641, sum(r["entered"] for r in results))

    def test_probe_uses_kotlin_offsets_and_keeps_the_original_line_numbers(self):
        text = "// 🦊\nfun x() = 42\nfun y() { call() }\n"
        result = trace.instrument(text, [("a", "expression", 16, 18), ("b", "block", 27, 37)])
        self.assertEqual(3, result.count("\n"))
        self.assertIn('kotlin.run { probe.Trace.hit("a"); 42 }', result)
        self.assertIn('fun y() { probe.Trace.hit("b");  call() }', result)
        with self.assertRaises(ValueError):
            trace.instrument(text, [("a", "block", 16, 18)])
        with self.assertRaises(ValueError):
            trace.instrument(text, [("a", "expression", 16, 18), ("b", "expression", 16, 18)])

    def test_compare_requires_the_same_test_results_and_fresh_processes(self):
        plain = {"T001": ("2", "-"), "T002": ("ignored", "-")}
        traced = {"T001": ("2", "routes-01/F02"), "T002": ("ignored", "-")}
        self.assertEqual({"routes-01/F02": {"T001"}}, trace.compare(plain, traced, {"routes-01/F02"}))
        for bad in [{"T001": traced["T001"]}, dict(traced, T001=("1", "-")),
                    dict(traced, T002=("ignored", "routes-01/F02")), dict(traced, T001=("2", "other"))]:
            with self.assertRaises(ValueError):
                trace.compare(plain, bad, {"routes-01/F02"})
        with self.assertRaises(ValueError):
            trace.compare(traced, traced, {"routes-01/F02"})

    def test_runtime_overlap_distinguishes_omissions_from_bad_proofs(self):
        case = routes.lookup("routes-01")
        first, second = sorted(case.expected)[:2]
        outside = min(case.graph.tests.keys() - case.expected.keys())
        hits = {"routes-01/F01": {first, second}, "routes-01/F02": {second},
                "routes-01/F03": {outside}, "routes-02/F01": {outside}}
        answer = f"{first} F05 K001:1\n{outside} F02 K001:1\n"
        result = trace.coverage(case, answer, hits)
        self.assertEqual(2, result["required_entered"])
        self.assertEqual(3, result["entered"])
        self.assertEqual([second], result["omitted_entered"])
        self.assertEqual(["F02"], result["uncovered"])
        self.assertEqual(3, result["observed_changes"])
        missing = trace.coverage(case, "", hits)
        self.assertEqual([first, second], missing["omitted_entered"])
        self.assertEqual(["F01", "F02", "F03"], missing["uncovered"])
