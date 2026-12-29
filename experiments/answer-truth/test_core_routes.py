"""Keep the http4k transfer experiment independent of the two other call-path samples."""

import hashlib
import tempfile
import unittest
from pathlib import Path

import ci_routes as routes
import impact_session
import overload_workspaces as workspaces
import route_report
from name_frequency import Arm
from test_route_report import receipt


class CoreRouteTest(unittest.TestCase):
    def test_extra_compiler_events_never_enter_the_primary_graph(self):
        case = routes.lookup("core-02")
        g = case.graph
        invoke = next(node for node in case.targets.values() if g.names[node] == "invoke")
        test = g.tests["T001"]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "calls.tsv"
            raw = f"D\t{test}\texample\ttrue\nI\t{test}\t{invoke}\t17\n"
            implicit = impact_session.split_invokes(raw, path, g)
            self.assertEqual(f"D\t{test}\texample\ttrue\n", path.read_text())
            self.assertEqual({invoke: {test}}, implicit)
            with self.assertRaises(ValueError):
                impact_session.split_invokes(raw.replace(invoke, test), path.with_suffix(".wrong"), g)

    def test_sensitivity_regrades_both_arms_without_discarding_a_case(self):
        case = routes.lookup("core-10")
        rows = [receipt(case, arm) for arm in Arm]
        result = route_report.invoke_check(rows, core=True)
        self.assertEqual(98, result["source"]["required"])
        self.assertEqual(98, result["kast"]["valid"])
        self.assertEqual(1, result["quality"]["tied"])
        self.assertEqual(1, result["kast"]["exact"])
        self.assertEqual(1, result["source"]["exact"])
        self.assertEqual(1, route_report.invoke_check(rows[:1], core=True)["source"]["exact"])

    def test_http4k_workload_has_four_deep_roots_and_no_reused_changes(self):
        cases = routes.core_catalog()
        self.assertEqual(10, len(cases))
        self.assertEqual(50, len(set().union(*(c.targets.values() for c in cases.values()))))
        self.assertEqual(1892, sum(len(c.expected) for c in cases.values()))
        self.assertEqual(3733, sum(sum(c.expected.values()) for c in cases.values()))
        self.assertEqual(610, len(set().union(*(c.expected for c in cases.values()))))
        for case, spec in zip(cases.values(), routes.generate_core_tests(), strict=True):
            with self.subTest(case=case.name):
                self.assertGreater(len(set().union(*(case.graph.sites[n] for n in case.targets.values()))), 56)
                self.assertEqual(5, len({root.file for root in case.roots}))
                self.assertGreaterEqual(sum(max(r.tests.values()) >= 3 for r in case.roots), 4)
                self.assertEqual(754, len(routes.inventory(case).splitlines()))
                self.assertIn("http4k", spec["vars"]["task"])
                self.assertNotIn("KotlinPoet", spec["vars"]["task"])
                self.assertEqual(("core", workspaces.HTTP4K), impact_session.workspace(case))
                self.assertTrue(routes.get_assert(routes.example(case), spec)["pass"])

    def test_frozen_key_screen_and_offline_controls(self):
        self.assertEqual("66fcd2f731d4af37051130108694eeb39141c7e981b076e1ae27f25ecbe7bbf4",
                         hashlib.sha256(routes.CORE_KEY.read_bytes()).hexdigest())
        self.assertEqual(["core-10", "core-09", "core-08", "core-06", "core-03", "core-02"], routes.core_screen())
        controls = impact_session.route_controls(core=True)
        self.assertEqual(12, len(controls))
        for row in controls:
            self.assertEqual(row["arm"] == "source", routes.score(routes.lookup(row["case"]), row["answer"]).exact)

    def test_tracer_has_its_own_checkout_and_both_arms(self):
        case = routes.lookup("core-10")
        project = workspaces.HTTP4K
        rows = [dict(receipt(case, arm), revision=project.revision, tree=project.tree) for arm in Arm]
        result = route_report.analyze(rows, "tracer", 1500, core=True)
        self.assertEqual(1, result["both_exact"])
        self.assertEqual(99, result["kast"]["required"])
        self.assertEqual(1500, result["kast"]["setup_ms"])
        with self.assertRaises(ValueError):
            route_report.analyze(rows, "tracer", 0)
        with self.assertRaises(ValueError):
            route_report.analyze(rows, "tracer", 0, java_setup={"lang": 0, "gson": 0}, core=True)
