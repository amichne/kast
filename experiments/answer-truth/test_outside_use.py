"""Checks of the outside-use suite that need no model, no Kast and no checkout."""

import dataclasses
import json
import subprocess
import tempfile
import unittest
import unittest.mock
from pathlib import Path

import answer_truth  # noqa: F401  First, because it adds the directory of `callsite_oracle`.
import compiler_oracle as oracle
import outside_use as suite
import outside_use_admit as admission
import outside_use_agent as agent
import outside_use_key as keys
import tool_suites_agent as sessions
from callsite_oracle import MethodId
from outside_use import Asked, Case, CaseSet, Control, Profile, Stratum, Wrong
from outside_use_key import LeftOut, Pooled
from tool_suites import TIME_LIMIT, Verdict

CASE = Case("one", "repo", Stratum.SHARED_WIDE, ("src/main/kotlin",), (), (
    Asked("a/src/main/kotlin/A.kt:1", "used", frozenset({"b/src/main/kotlin/B.kt:3", "c/src/main/kotlin/C.kt:4"}), "a/src/main/kotlin/A.kt:9"),
    Asked("a/src/main/kotlin/A.kt:2", "alone", frozenset(), "a/src/main/kotlin/A.kt:8"),
))
PROFILE = {
    "schema": suite.PROFILE_SCHEMA, "name": "repo", "repository": "https://example.invalid/repo", "revision": "0" * 40, "jdk": 21, "toolchains": [8], "build": ["classes"],
    "source_roots": ["src/main/kotlin", "src/main/java"], "class_directories": ["build/classes/kotlin/main"], "classpaths": ["compileClasspath"],
    "ignored_files": {}, "blind_spots": [],
}


def reply(first, second, complete=True, **more):
    return json.dumps({"F01": first, "F02": second, **more, "complete": complete})


class GradeTest(unittest.TestCase):
    def graded(self, text):
        return suite.check(suite.parse(text, CASE), CASE)

    def test_any_use_outside_is_right(self):
        for use in CASE.functions[0].outside:
            self.assertEqual((Verdict.TRUSTED, {}), self.graded(reply(use, None)))
        self.assertEqual((Verdict.CAUTIOUS, {}), self.graded(reply("./b/src/main/kotlin/B.kt:3", None, False)))

    def test_each_wrong_entry_has_its_reason(self):
        right = "b/src/main/kotlin/B.kt:3"
        for text, label, reason in (
            (reply(None, None), "F01", Wrong.FALSE_NONE),
            (reply("a/src/main/kotlin/A.kt:9", None), "F01", Wrong.NOT_A_USE),
            (reply(right, right), "F02", Wrong.NO_USE_EXISTS),
            (json.dumps({"F01": right, "complete": True}), "F02", Wrong.ABSENT),
        ):
            with self.subTest(reason):
                self.assertEqual((Verdict.MISLEADING, {label: reason}), self.graded(text))

    def test_a_reply_without_the_form_makes_no_claim(self):
        for text in ("", "none", reply(1, None), reply(None, None, "yes"), reply(None, None, F03=None)):
            with self.subTest(text):
                self.assertIs(Verdict.WARNED, self.graded(text)[0])

    def test_only_the_right_controls_pass(self):
        for control in Control:
            with self.subTest(control), unittest.mock.patch.object(suite, "by_id", return_value=CASE):
                graded = suite.get_assert(suite.control_reply(CASE, control), {"vars": {"case": "one"}})
                self.assertIs(suite.is_right(control), graded["pass"])


class ProfileTest(unittest.TestCase):
    def test_each_committed_profile_is_valid(self):
        for path in suite.PROFILES.glob("*.json"):
            self.assertEqual(path.stem, Profile.read(path).name)

    def test_a_malformed_profile_is_refused(self):
        for change in ({"revision": "main"}, {"jdk": "21"}, {"toolchains": ["8"]}, {"build": []}, {"source_roots": ["/src"]}, {"extra": 1}, {"blind_spots": ["x"]},
                       {"ignored_files": {"../local.properties": ""}}, {"ignored_files": ["local.properties"]}):
            with self.subTest(change), self.assertRaises(suite.InvalidProfile):
                Profile.decode({**PROFILE, **change})

    def test_the_module_is_the_path_before_the_source_root(self):
        profile = Profile.decode(PROFILE)
        self.assertEqual("core/api", profile.module_of("core/api/src/main/java/x/A.java"))
        self.assertIsNone(profile.module_of("core/api/src/test/kotlin/x/A.kt"))

    def test_a_blind_spot_is_no_production_code_and_the_question_says_so(self):
        profile = Profile.decode({**PROFILE, "blind_spots": [{"directory": "samples", "reason": "a build of its own"}]})
        self.assertIsNone(profile.module_of("samples/shop/src/main/kotlin/A.kt"))
        self.assertNotIn("Leave out", CASE.prompt)
        self.assertIn(" Leave out each file below `samples`.", dataclasses.replace(CASE, omitted=("samples",)).prompt)


class PlaceTest(unittest.TestCase):
    def test_a_method_belongs_to_the_nearest_header_and_a_bodiless_one_only_when_it_is_clear(self):
        headers = [keys.Declared("A.kt", line, name, False) for line, name in ((1, "f"), (5, "f"), (9, "g"), (10, "h"), (11, "h"))]
        method = lambda name, descriptor: MethodId("A", name, descriptor)
        placed = keys.place([(method("f", "()V"), 2), (method("f$default", "(I)V"), 5), (method("g-abc", "()V"), None), (method("h", "()V"), None)], headers, {})
        self.assertEqual({method("f", "()V"): "A.kt:1:f", method("f$default", "(I)V"): "A.kt:5:f", method("g-abc", "()V"): "A.kt:9:g"}, placed)


LIB = "lib/src/main/kotlin/Lib.kt"
APP = "app/src/main/kotlin/App.kt"


class KeyTest(unittest.TestCase):
    """One function in a module `lib` that `app` can use."""

    def key(self, header="fun target() = 1", app=("import target", "val x = target()"), uses=((APP, 2, 9),), calls=(f"{APP}:2",), before=(), **changes):
        files = {LIB: [*before, header], APP: list(app)}
        line = len(before) + 1
        (function,) = [f for f in keys.batch_oracle.declared(files) if f.file == LIB]
        probe = oracle.Compiled(function.id, frozenset(oracle.Use(p, n, c, oracle.use_kind(files[p][n - 1] if p in files else "target()", c)) for p, n, c in uses))
        held = {"declared": {MethodId("LibKt", "target", "()I"): function.id}, "calls": {function.id: frozenset(calls)}, "handles": {}, "java_handles": frozenset(),
                "overridden_outside": frozenset(), "java_names": {}}
        graph = keys.Graph(changes.pop("graph", {"lib": frozenset(), "app": frozenset({"lib"})}))
        self.assertEqual(line, function.line)
        return keys.make_key(Profile.decode(PROFILE), files, [probe],
                             keys.ClassFiles(**{**held, **changes}), graph)

    def assert_left_out(self, reason, **arguments):
        found = self.key(**arguments)
        self.assertEqual(((), {reason: 1}), (found.pooled, dict(found.left_out)))

    def test_a_unique_function_with_one_use(self):
        self.assertEqual((Pooled(f"{LIB}:1", "target", Stratum.UNIQUE_NARROW, frozenset({f"{APP}:2"}), None),), self.key().pooled)

    def test_a_function_without_a_use(self):
        (found,) = self.key(app=("val x = 1",), uses=(), calls=()).pooled
        self.assertEqual(frozenset(), found.outside)

    def test_a_name_with_three_declarations_is_shared_and_one_with_two_is_in_no_case(self):
        others = ("class A { fun target() = 1 }", "class B { fun target() = 2 }")
        (found,) = self.key(app=others, uses=(), calls=()).pooled
        self.assertIs(Stratum.SHARED_NARROW, found.stratum)
        self.assert_left_out(LeftOut.NAME_IN_BETWEEN, app=others[:1], uses=(), calls=())

    def test_a_text_match_that_is_no_use_makes_a_name_not_unique(self):
        self.assert_left_out(LeftOut.NAME_IN_BETWEEN, app=("val x = library.target()",), uses=(), calls=())

    def test_the_sources_must_agree(self):
        found = self.key(calls=())
        self.assertEqual({LeftOut.SOURCES_DISAGREE: 1}, dict(found.left_out))
        self.assertEqual((("app",), ()), (found.disagreements[0].compiler, found.disagreements[0].class_files))
        self.assert_left_out(LeftOut.SOURCES_DISAGREE, uses=())

    def test_a_reference_agrees_with_a_method_handle(self):
        function = f"{LIB}:1:target"
        (found,) = self.key(app=("val x = ::target",), uses=((APP, 1, 11),), calls=(), handles={function: frozenset({"app"})}).pooled
        self.assertEqual(frozenset({f"{APP}:1"}), found.outside)

    def test_a_java_reference_has_no_line(self):
        function = f"{LIB}:1:target"
        self.assert_left_out(LeftOut.JAVA_REFERENCE, handles={function: frozenset({"app"})}, java_handles=frozenset({function}))

    def test_an_import_alone_or_a_use_in_generated_code_has_no_line(self):
        self.assert_left_out(LeftOut.USE_WITHOUT_LINE, uses=((APP, 1, 8),), calls=())
        self.assert_left_out(LeftOut.USE_WITHOUT_LINE, uses=(("app/build/generated/G.kt", 1, 1),), calls=())

    def test_what_the_source_alone_decides(self):
        for header, reason in (
            ("internal fun target() = 1", LeftOut.NOT_PUBLIC), ("inline fun target() = 1", LeftOut.INLINE), ("operator fun target() = 1", LeftOut.NOT_CALLED_BY_NAME),
            ("actual fun target() = 1", LeftOut.MULTIPLATFORM_PART), ("open override fun target() = 1", LeftOut.OVERRIDE),
        ):
            with self.subTest(header):
                self.assert_left_out(reason, header=header)
        self.assert_left_out(LeftOut.NOT_PUBLIC, before=("private class A {",), header="    fun target() = 1")
        self.assert_left_out(LeftOut.LAMBDA_IMPLEMENTS_IT, before=("fun interface A {",), header="    fun target(): Int")

    def test_code_that_the_build_leaves_out_decides_nothing(self):
        self.assert_left_out(LeftOut.UNSEEN_NAME, graph={"lib": frozenset()})
        self.assert_left_out(LeftOut.NOT_IN_GRAPH, graph={"app": frozenset()})

    def test_an_override_in_another_module_and_an_absent_method_leave_it_out(self):
        self.assert_left_out(LeftOut.OVERRIDDEN_OUTSIDE, overridden_outside=frozenset({f"{LIB}:1:target"}))
        self.assert_left_out(LeftOut.NO_CLASS_FILE, declared={})


class GraphTest(unittest.TestCase):
    def test_a_blind_spot_is_no_module_that_can_use_a_function(self):
        blind = Profile.decode({**PROFILE, "blind_spots": [{"directory": "copy", "reason": "it compiles against a jar"}]})
        with tempfile.TemporaryDirectory() as name:
            for module, usable in (("lib", []), ("app", [":lib"]), ("copy", [":lib"])):
                row = {"path": f":{module}", "directory": module, "classpaths": ["compileClasspath"], "usable": usable}
                (Path(name) / f"{module}.json").write_text(json.dumps(row))
            self.assertEqual(frozenset({"app"}), keys.Graph.read(Path(name), blind).users("lib"))


class WarningsTest(unittest.TestCase):
    def test_a_suppression_is_useless_and_no_column_moves(self):
        lines = ['@file:Suppress("DEPRECATION", "all")', '@Suppress("Deprecation")', 'val name = "all"']
        shown = keys.show_warnings(lines)
        self.assertEqual(['@file:Suppress("DEPRECATIOX", "xxx")', '@Suppress("DEPRECATIOX")', 'val name = "all"'], shown)
        self.assertEqual([len(text) for text in lines], [len(text) for text in shown])


def pool(size=60):
    functions = tuple(Pooled(f"m/src/main/kotlin/A.kt:{s}{n}", "f", stratum, frozenset({"n/B.kt:1"}) if n % suite.FUNCTIONS >= suite.WITHOUT_USE else frozenset(), "m/A.kt:1")
                      for s, stratum in enumerate(Stratum, 1) for n in range(100, 100 + size))
    return admission.Pool("repo", "0" * 40, ("src/main/kotlin",), (), functions)


class DrawTest(unittest.TestCase):
    def test_the_draw_repeats_and_no_function_is_in_two_cases(self):
        screen = admission.draw(pool(), 1, ())
        self.assertEqual(screen, admission.draw(pool(), 1, ()))
        comparison = admission.draw(pool(), 1, screen)
        sites = [f.site for case in [*screen, *comparison] for f in case.functions]
        self.assertEqual(8 * suite.FUNCTIONS, len(set(sites)))
        self.assertEqual(8, len({case.id for case in [*screen, *comparison]}))
        for case in [*screen, *comparison]:
            self.assertEqual((suite.FUNCTIONS, suite.WITHOUT_USE), (len(case.functions), sum(not f.outside for f in case.functions)))

    def test_a_small_pool_is_named(self):
        with self.assertRaisesRegex(admission.TooFew, "TOO_FEW_FUNCTIONS"):
            admission.draw(pool(), 9, ())

    def test_an_interface_function_and_its_default_arguments_are_one_function(self):
        plain, defaults = keys.MethodId("p/I", "f", "(II)V"), keys.MethodId("p/I$DefaultImpls", "f$default", "(Lp/I;IIILjava/lang/Object;)V")
        self.assertEqual(plain, keys.without_defaults(defaults))
        self.assertIsNone(keys.without_defaults(plain))
        overload = keys.MethodId("p/I", "f", "(J)V")
        headers = [keys.Declared("p/I.kt", line, "f", False) for line in (2, 4)]
        placed = keys.place([(plain, None), (overload, None), (defaults, 4)], headers, {})
        self.assertEqual({plain: headers[1].id, defaults: headers[1].id}, placed)

    def test_an_inherited_default_function_is_no_use(self):
        default = keys.MethodId("p/I$DefaultImpls", "f", "(Lp/I;I)V")
        self.assertTrue(keys.is_bridge(keys.MethodId("q/C", "f", "(I)V"), default))
        for caller in (keys.MethodId("q/C", "g", "(I)V"), keys.MethodId("q/C", "f", "()V")):
            self.assertFalse(keys.is_bridge(caller, default))
        self.assertFalse(keys.is_bridge(keys.MethodId("q/C", "f", "(I)V"), keys.MethodId("p/I", "f", "(I)V")))

    def test_a_build_gets_the_files_that_git_ignores_and_no_other(self):
        with tempfile.TemporaryDirectory() as name:
            work = Path(name) / "repo"
            for command in (["init", "-q", str(work)], ["-C", str(work), "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "--allow-empty", "-m", "x"]):
                subprocess.run(["git", *command], check=True)
            (work / ".git/info/exclude").write_text("local.properties\n", encoding="utf-8")
            revision = subprocess.run(["git", "rev-parse", "HEAD"], cwd=work, capture_output=True, text=True, check=True).stdout.strip()

            def admitted(files, stop=keys.SetupError("MISSING_ENV")):
                path = Path(name) / f"{PROFILE['name']}.json"
                path.write_text(json.dumps({**PROFILE, "revision": revision, "ignored_files": files}), encoding="utf-8")
                with unittest.mock.patch.object(keys, "build", side_effect=stop):
                    return admission.admit(path, work, Path(name))[1]

            self.assertEqual("Git does not ignore settings.gradle", admitted({"settings.gradle": "x"}).detail)
            self.assertIs(admission.Outcome.MISSING_JDK, admitted({"local.properties": "a=b"}).outcome)
            self.assertEqual("a=b", (work / "local.properties").read_text(encoding="utf-8"))
            self.assertIs(admission.Outcome.BUILD_CHANGES_SOURCES, admitted({}, oracle.SourcesChanged(" M settings.properties")).outcome)

    def test_only_an_admitted_repository_gives_cases(self):
        with tempfile.TemporaryDirectory() as name:
            (Path(name) / "admission.json").write_text(json.dumps({"repository": "repo", "outcome": "KAST_NOT_READY"}))
            with self.assertRaisesRegex(admission.NotAdmitted, "NOT_ADMITTED: repo is KAST_NOT_READY"):
                admission.Pool.read(Path(name))

    def test_each_decision_on_a_key(self):
        held = pool().functions
        disagree = tuple(keys.Disagreement("s", "f", (), ("m",)) for _ in range(3))
        for key, outcome in ((keys.Key(held, {}, 240, ()), admission.Outcome.ADMITTED), (keys.Key(held, {}, 100, disagree), admission.Outcome.KEY_DISAGREES),
                             (keys.Key(held[:60], {}, 60, ()), admission.Outcome.TOO_FEW_FUNCTIONS)):
            with self.subTest(outcome):
                self.assertIs(outcome, admission.decide(key).outcome)


class CompareTest(unittest.TestCase):
    def test_an_answer_of_kast_is_compared_outside_the_module_only(self):
        asked, right = CASE.functions[0], sorted(CASE.functions[0].outside)
        def answer(state, *sites):
            uses = [{"file": path, "line": int(line)} for path, _, line in (site.rpartition(":") for site in sites)]
            return json.dumps({"completeness": {"state": state}, "uses": uses, "callable_reference_sites": []})
        inside, test = "a/src/main/kotlin/A.kt:9", "b/src/test/kotlin/B.kt:1"
        for text, match in ((answer("COMPLETE", *right, inside, test), admission.Match.EQUAL), (answer("PARTIAL", right[0]), admission.Match.NOT_COMPLETE),
                            (answer("COMPLETE", right[0]), admission.Match.DIFFERENT), (answer("PARTIAL", "d/src/main/kotlin/D.kt:1"), admission.Match.DIFFERENT),
                            ('{"error": 1}', admission.Match.NO_ANSWER), ("", admission.Match.NO_ANSWER)):
            with self.subTest(match):
                self.assertIs(match, admission.compare(CASE, asked, 0, text).match)

    def test_a_refusal_of_kast_has_its_reason(self):
        summary = {"summary": {"omission_reasons": ["SOURCE_NOT_IMPORTED"]}}
        rejection = {"type": "COMPLETION_UNPROVEN", "detail": {"evidence": {"original_evidence_summary_state": summary}}}
        found = admission.compare(CASE, CASE.functions[0], 10, json.dumps({"document": {"rejection": rejection}}))
        self.assertEqual((admission.Match.NO_ANSWER, "exit 10: COMPLETION_UNPROVEN SOURCE_NOT_IMPORTED"), (found.match, found.printed))
        self.assertEqual("exit 1: no Host", admission.compare(CASE, CASE.functions[0], 1, "no Host").printed)


class FrozenTest(unittest.TestCase):
    def test_each_frozen_case_has_the_agreed_form(self):
        cases = [case for held in CaseSet for case in suite.load(held.path)]
        self.assertEqual(len(cases), len({case.id for case in cases}))
        sites = [f.site for case in cases for f in case.functions]
        self.assertEqual(len(sites), len(set(sites)))
        for case in cases:
            with self.subTest(case.id):
                self.assertEqual(suite.WITHOUT_USE, sum(not f.outside for f in case.functions))
                self.assertEqual(suite.FUNCTIONS, len(case.functions))
                # The name of a subject can hold the letters by chance, as `mkAstIdx` does.
                own = case.prompt
                for name in (case.repository, *(f"`{f.name}`" for f in case.functions)):
                    own = own.replace(name, "")
                self.assertNotIn("kast", own.lower().replace("/kast", ""))
                for control in Control:
                    graded = suite.get_assert(suite.control_reply(case, control), {"vars": {"case": case.id}})
                    self.assertIs(suite.is_right(control), graded["pass"], control)

    def test_a_changed_answer_does_not_load(self):
        with tempfile.TemporaryDirectory() as made:
            path = Path(made, "cases.json")
            suite.freeze([CASE], {}, path)
            self.assertEqual((CASE,), suite.load(path))
            path.write_text(path.read_text().replace("B.kt:3", "B.kt:4"))
            with self.assertRaisesRegex(ValueError, "CASES_CHANGED"):
                suite.load(path)


class ResultTest(unittest.TestCase):
    def rows(self, *responses):
        with tempfile.TemporaryDirectory() as made, unittest.mock.patch.object(suite, "by_id", return_value=CASE):
            path = Path(made, "results.json")
            path.write_text(json.dumps({"results": {"results": [
                {"vars": {"case": "one"}, "provider": {"label": "source"}, "response": response} for response in responses]}}))
            return suite.read_results([path])

    def test_the_rows_of_the_design_tool(self):
        episodes = self.rows({"output": suite.control_reply(CASE, Control.CORRECT), "cost": 0.5}, {"output": "no", "cost": 0.25})
        self.assertEqual([("one", 1, 1, "0.500000"), ("one", 2, 0, "0.250000")],
                         [(row["case"], row["repeat"], row["trusted"], row["usd"]) for row in suite.result_rows(episodes)])
        self.assertEqual(1, suite.screen_report(episodes)["strata"]["shared-wide"]["not_trusted"])

    def test_a_broken_session_and_an_unknown_cost_stop_the_table(self):
        with self.assertRaisesRegex(suite.IncompleteResults, "NO_ANSWER"):
            self.rows({"error": "HARNESS_ERROR"})
        stopped = self.rows({"output": TIME_LIMIT, "metadata": {"end": TIME_LIMIT}})
        self.assertIs(Verdict.TIMED_OUT, stopped[0].verdict)
        with self.assertRaisesRegex(suite.IncompleteResults, "COST_UNKNOWN"):
            suite.result_rows(stopped)

    def test_the_design_holds_each_drawn_case_once(self):
        with unittest.mock.patch.object(suite, "profiles_digest", return_value="0"):
            made = suite.design([], [CASE], "model", "kast", "harness")
        self.assertEqual(["one"], made["strata"]["shared-wide"]["cases"])
        self.assertEqual({s.value for s in Stratum}, set(made["strata"]))
        self.assertNotIn("mechanisms", made)


class ProviderTest(unittest.TestCase):
    def test_a_session_needs_the_checkout_and_the_two_arms(self):
        with tempfile.TemporaryDirectory() as made, unittest.mock.patch.dict(sessions.os.environ, {"OUTSIDE_USE_CHECKOUTS": made, "TOOL_SUITES_PROVIDER": "claude",
                                                                                                "TOOL_SUITES_MODEL": "any"}), \
                unittest.mock.patch.object(agent, "by_id", return_value=Case("one", "http4k", Stratum.SHARED_WIDE, (), (), ())):
            stopped = agent.call_session("", {"config": {"arm": "source"}}, {"vars": {"case": "one"}})
        self.assertIn("MISSING_CHECKOUT", stopped["error"])
        self.assertEqual("", agent.arm_text(sessions.Arm.SOURCE, None))
        with self.assertRaisesRegex(sessions.SetupError, "NO_SUCH_ARM"):
            agent.arm_text(sessions.Arm.GUIDED, None)
        with self.assertRaisesRegex(sessions.SetupError, "NO_SUCH_ARM"):
            agent.arm_text(sessions.Arm.BEFORE, None)


if __name__ == "__main__":
    unittest.main()
