"""Keep the transfer sample independent of Kotlin outcomes and grade actual Java call sites."""

import hashlib
import unittest

import ci_routes as routes
import impact_report
import impact_session
import route_report
from name_frequency import Arm
from overload_workspaces import PROJECTS
from test_route_report import receipt


class JavaRouteTest(unittest.TestCase):
    def test_replay_discriminates_altered_java_paths_and_records_separate_setup(self):
        controls = impact_session.route_controls(java=True)
        self.assertEqual(12, len(controls))
        for row in controls:
            case = routes.lookup(row["case"])
            self.assertEqual(row["arm"] == "source", routes.score(case, row["answer"]).exact)
        rows = []
        for name in routes.java_tracers():
            item = routes.lookup(name)
            project = PROJECTS[item.project]
            for arm in Arm:
                rows.append(dict(receipt(item, arm), revision=project.revision, tree=project.tree))
        summary = route_report.analyze(rows, "tracer", 0, java_setup={"gson": 12000, "lang": 22000})
        self.assertEqual(34000, summary["kast"]["setup_ms"])
        self.assertEqual(12000, summary["gson"]["kast"]["setup_ms"])
        self.assertNotIn("setup_each_time", summary)
        self.assertEqual(3.2, summary["lang"]["setup_each_time"]["time_ratio"])
        self.assertEqual(1, summary["lang"]["both_exact"])
        with self.assertRaises(ValueError):
            route_report.analyze(rows[:2], "tracer", 0, java_setup={"gson": 12000, "lang": 22000})

    def test_reject_wrong_project_even_with_right_task_and_answer(self):
        for name in routes.java_tracers():
            case = routes.lookup(name)
            row = receipt(case, Arm.SOURCE)
            with self.assertRaises(ValueError):
                impact_report.observation(row, routes)
            project = PROJECTS[case.project]
            self.assertEqual((case.project, project), impact_session.workspace(case))
            row.update(revision=project.revision, tree=project.tree)
            self.assertTrue(impact_report.observation(row, routes).grade.exact)

    def test_graph_digests_and_screen_are_fixed(self):
        expected = {
            "gson": "0080748f2d6de4da9195deb6a67bcff0eba024215c94af5c9b2641616f39379a",
            "lang": "6ed09e304d411f4300e21977b7520c9a9c09234394d75c0366f4e24f149156b4",
        }
        for project, digest in expected.items():
            self.assertEqual(digest, hashlib.sha256(routes.java_key(project).read_bytes()).hexdigest())
        self.assertEqual(["gson-02", "gson-08", "lang-21", "lang-10", "lang-11", "lang-01"], routes.java_screen())
        self.assertEqual(["gson-10", "lang-37"], routes.java_tracers())

    def test_project_specific_prompts_inventories_and_graphs(self):
        cases = routes.java_catalog()
        self.assertEqual(18, len(cases))
        self.assertEqual(10941, sum(len(c.expected) for c in cases.values()))
        self.assertEqual(29932, sum(sum(c.expected.values()) for c in cases.values()))
        self.assertEqual(90, len(set().union(*(c.targets.values() for c in cases.values()))))
        for case, spec in zip(cases.values(), routes.generate_java_tests(), strict=True):
            with self.subTest(case=case.name):
                self.assertGreater(len(set().union(*(case.graph.sites[n] for n in case.targets.values()))), 56)
                self.assertGreater(len(routes.inventory(case).splitlines()), 1000)
                self.assertIn("Java", spec["vars"]["task"])
                self.assertNotIn("Kotlin", spec["vars"]["task"])
                self.assertNotIn("evidence/", spec["vars"]["task"])
                self.assertIn("evidence/", routes.instructions(case, Arm.KAST))
                self.assertTrue(routes.get_assert(routes.example(case), spec)["pass"])
