"""Admit alternate compiler proofs while rejecting fabricated, disconnected or longer routes."""

import unittest
from dataclasses import replace
from pathlib import Path
from tempfile import TemporaryDirectory

import ci_routes as routes
import impact_session
from name_frequency import Arm


class RoutesTest(unittest.TestCase):
    def test_new_optional_deliveries_reuse_the_full_admitted_family_and_the_six_faults(self):
        self.assertEqual(list(routes.catalog()), [n.replace("choice-", "routes-") for n in routes.choice_catalog()])
        self.assertEqual(len(routes.catalog()), len(routes.generate_choice_tests()))
        controls = impact_session.route_controls(choice=True)
        self.assertEqual(12, len(controls))
        for row in controls:
            self.assertTrue(row["case"].startswith("choice-"))
            case = routes.lookup(row["case"])
            self.assertEqual(row["arm"] == "source", routes.score(case, row["answer"]).exact)

    def setUp(self):
        # T001 has two equally short proofs to different changes, plus one longer path.
        # Two calls on the same line can lead to different functions.
        events = (
            "D\tsrc/main/A.kt:1\tf\tfalse\nD\tsrc/main/A.kt:5\tg\tfalse\n"
            "D\tsrc/main/B.kt:1\thelp\tfalse\nD\tsrc/main/B.kt:9\tother\tfalse\n"
            "D\tsrc/test/C.kt:1\ttest\ttrue\nD\tsrc/test/C.kt:10\tdirect\ttrue\n"
            "D\tsrc/test/C.kt:15\tunrelated\ttrue\n"
            "C\tsrc/test/C.kt:1\tsrc/main/B.kt:1\t3\nC\tsrc/test/C.kt:1\tsrc/main/B.kt:9\t3\n"
            "C\tsrc/main/B.kt:1\tsrc/main/A.kt:1\t2\nC\tsrc/main/B.kt:9\tsrc/main/A.kt:5\t10\n"
            "C\tsrc/main/B.kt:9\tsrc/main/B.kt:1\t11\nC\tsrc/main/B.kt:1\tsrc/main/B.kt:9\t4\n"
            "C\tsrc/test/C.kt:10\tsrc/main/A.kt:1\t12\nC\tsrc/test/C.kt:10\tsrc/main/B.kt:9\t13\n"
        )
        with TemporaryDirectory() as tmp:
            raw, key = Path(tmp) / "events", Path(tmp) / "key"
            raw.write_text(events)
            routes.freeze(raw, key)
            graph = routes.read(key)
        self.case = routes.make_case(graph, "trial", ["src/main/A.kt:1", "src/main/A.kt:5"])
        self.direct = "T002 F01 K003:12\n"
        self.correct = "T001 F01 K003:3 K002:2\n" + self.direct

    def test_ties_to_different_changes_and_same_line_calls(self):
        self.assertEqual({"T001": 2, "T002": 1}, self.case.expected)
        for answer in (self.correct, self.direct + "T001 F02 K003:3 K002:10", routes.example(self.case)):
            self.assertTrue(routes.score(self.case, answer).exact)
        self.assertNotIn("evidence/", routes.instructions(self.case, Arm.SOURCE))
        self.assertIn("evidence/", routes.instructions(self.case, Arm.KAST))

    def test_compare_content_across_builds_without_depending_on_ref_strings_or_order(self):
        def walk(root="f", helper="h", caller="c"):
            return {"walk": {"subject": root}, "records": [
                {"ref": caller, "name": "test", "depth": 2, "edge": {"from": helper, "site": {"line": 3}}},
                {"ref": helper, "name": "call", "depth": 1, "edge": {"from": root, "site": {"line": 2}}},
            ]}
        expected = routes.record_digest(walk())
        other = walk("a", "b", "x")
        other["records"].reverse()
        self.assertEqual(expected, routes.record_digest(other))
        other["records"].append(other["records"][0])
        self.assertNotEqual(expected, routes.record_digest(other))
        for change in ({"signature": "overload"}, {"depth": 3}, {"edge": {"from": "f", "site": {"line": 3}}},
                       {"edge": {"from": "h", "site": {"line": 4}}}):
            changed = walk()
            changed["records"][0].update(change)
            self.assertNotEqual(expected, routes.record_digest(changed))
        with self.assertRaises(ValueError):
            routes.record_digest(walk(helper="c"))

    def test_walk_support_requires_connected_refs_and_a_shortest_compiler_path(self):
        def edge(caller, name, callee, file, line):
            return {"file": file, "ref": caller, "name": name,
                    "edge": {"from": callee, "site": {"file": file, "line": line}}}

        first = edge("helper", "help", "root", "src/main/B.kt", 2)
        second = edge("one", "test", "helper", "src/test/C.kt", 3)
        direct = edge("two", "direct", "root", "src/test/C.kt", 12)
        walk = {"walk": {"subject": "root"}, "records": [second, direct, first]}
        self.assertEqual({"T001", "T002"}, routes.walk_support(self.case, "F01", walk))
        for changed in (dict(first, ref="unconnected"), dict(first, name="other"),
                        edge("helper", "help", "root", "src/main/B.kt", 4)):
            walk["records"] = [changed, second, direct]
            self.assertEqual({"T002"}, routes.walk_support(self.case, "F01", walk))
        walk["records"] = [edge("helper", "other", "root", "src/main/B.kt", 10), second,
                           edge("two", "direct", "helper", "src/test/C.kt", 13)]
        # T002 is two calls from F02 but reaches F01 directly.
        self.assertEqual({"T001"}, routes.walk_support(self.case, "F02", walk))

    def test_larger_test_inventories_preserve_four_digit_ids(self):
        graph = self.case.graph
        revised = replace(graph, tests={"T1001": graph.tests["T001"], "T002": graph.tests["T002"]})
        case = routes.make_case(revised, "more", list(self.case.targets.values()))
        self.assertTrue(routes.score(case, self.correct.replace("T001", "T1001")).exact)
        self.assertFalse(routes.score(case, self.correct).exact)

    def test_implicit_invoke_check_removes_affected_tests_from_both_sides(self):
        # The implicit edge can precede or follow ordinary edges and form a longer alternative.
        key = self.case
        implicit = {"src/main/B.kt:1": {"src/test/C.kt:15"}, "src/main/A.kt:1": {"src/main/B.kt:1"}}
        excluded = routes.through_invoke(key, implicit)
        self.assertEqual({"T001", "T002", "T003"}, excluded)
        self.assertEqual(set(), routes.through_invoke(key, {}))
        answer = self.direct + "T003 F01 K003:16 K002:2\n"
        self.assertFalse(routes.score(key, answer).exact)
        self.assertTrue(routes.unambiguous(key, answer, {"T001", "T003"}).exact)
        self.assertFalse(routes.unambiguous(key, answer + "bad", {"T001", "T003"}).exact)
        self.assertEqual(1, routes.unambiguous(key, answer, {"T003"}).missed)

    def test_implicit_paths_over_four_calls_do_not_exclude_a_test(self):
        # T003 needs its implicit call plus four more calls to reach a target.
        implicit = {"a": {"src/test/C.kt:15"}, "b": {"a"}, "c": {"b"}, "d": {"c"},
                    "src/main/A.kt:1": {"d"}}
        self.assertNotIn("T003", routes.through_invoke(self.case, implicit))
        implicit["src/main/A.kt:1"].add("c")
        self.assertIn("T003", routes.through_invoke(self.case, implicit))
    def test_secondary_sets_maximize_unseen_coverage_before_workload(self):
        def item(name, tests):
            return replace(self.case, name=name, roots=(replace(self.case.roots[0], tests=tests),))
        one, two = item("one", {"a": 1, "b": 2}), item("two", {"b": 4, "c": 4})
        three = item("three", {"b": 2, "d": 3})
        selected = routes.diverse([one, two, three], 2)
        self.assertEqual(["two", "three"], [case.name for case in selected])
        three = item("three", {"b": 2, "c": 3})
        self.assertEqual(["two", "one"], [c.name for c in routes.diverse([three, two, one], 2)])
        with self.assertRaises(ValueError):
            routes.diverse([three], 2)

    def test_bad_sites_wrong_files_or_endpoints_cannot_claim_a_proof(self):
        for row in ("T001 F02 K003:3 K002:2", "T001 F01 K001:3 K002:2", "T001 F01 K003:3 K002:4",
                    "T001 F01 K003:3 K002:88", "T001 F01 K002:2", "T001 F09 K003:3 K002:2"):
            grade = routes.score(self.case, self.direct + row)
            with self.subTest(row=row):
                self.assertFalse(grade.exact)
                self.assertEqual(1, grade.broken)
                self.assertEqual(1, grade.valid)
                self.assertEqual((1, 0, 0, 0), grade.valid_by_depth)

    def test_distinguish_longer_from_disconnected_and_charge_extra_or_invalid_rows(self):
        grade = routes.score(self.case, "T001 F01 K003:3 K002:11 K002:2\nT002 F02 K003:13 K002:10")
        self.assertEqual((0, 0, 2, 0), (grade.valid, grade.broken, grade.long, grade.missed))
        self.assertTrue(grade.exact_selection)
        self.assertFalse(grade.exact)
        extra = routes.score(self.case, self.correct + "T003 F01 K003:16\nbroken")
        self.assertEqual((2, 1, 1, 0.5), (extra.valid, extra.extra, extra.invalid, extra.quality))
        self.assertFalse(extra.exact_selection)
        self.assertEqual(1, routes.score(self.case, self.direct).missed)
        duplicate = routes.score(self.case, self.correct + self.direct)
        self.assertFalse(duplicate.exact)
        self.assertEqual((1, 1), (duplicate.valid, duplicate.invalid))
        self.assertEqual((0, 1, 0, 0), duplicate.valid_by_depth)
        self.assertEqual(0, routes.score(self.case, "").valid)

    def test_registered_population_and_positive_controls(self):
        cases = list(routes.catalog().values())
        self.assertEqual(18, len(cases))
        self.assertEqual(90, len({(r.file, r.line) for c in cases for r in c.roots}))
        self.assertEqual(10331, sum(len(c.expected) for c in cases))
        self.assertEqual(25971, sum(sum(c.expected.values()) for c in cases))
        self.assertEqual(5018, sum(d >= 3 for c in cases for d in c.expected.values()))
        self.assertEqual(6, len(set(routes.screen())))
        for case, test in zip(cases, routes.generate_tests(), strict=True):
            self.assertEqual(5, len({r.file for r in case.roots}))
            self.assertGreater(sum(r.direct_lines for r in case.roots), 56)
            self.assertEqual({"case_id", "task"}, set(test["vars"]))
            good = routes.example(case)
            expected = tuple(list(case.expected.values()).count(i) for i in range(1, 5))
            self.assertEqual(expected, routes.score(case, good).valid_by_depth)
            self.assertTrue(routes.get_assert(good, test)["pass"])
            self.assertFalse(routes.get_assert(good.split("\n", 1)[1], test)["pass"])
            self.assertNotEqual(routes.fingerprint(case, Arm.SOURCE), routes.fingerprint(case, Arm.KAST))

    def test_offline_promptfoo_controls_distinguish_different_mistakes(self):
        controls = impact_session.route_controls()
        self.assertEqual(12, len(controls))
        for row in controls:
            grade = routes.score(routes.catalog()[row["case"]], row["answer"])
            self.assertEqual(grade.exact, row["arm"] == Arm.SOURCE.value)
        negatives = [routes.score(routes.catalog()[r["case"]], r["answer"]) for r in controls[1::2]]
        self.assertEqual([1, 1, 1, 1, 1, 1], [negatives[0].missed, negatives[1].extra, negatives[2].broken,
                                               negatives[3].long, negatives[4].invalid, negatives[5].broken])
