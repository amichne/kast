"""Pure rules of the answer-truth suite and the review-placement cases, with explicit values."""

from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import answer_truth as at
import review_placement as rp
from callsite_oracle import JvmMethod, MethodId

COMPLETE = {"state": "COMPLETE", "failures": 0, "omissions": 0, "total": 1, "excluded_callback_calls": 0, "gaps": []}


class StratumTest(unittest.TestCase):
    def test_a_shared_name_outranks_the_site_count(self) -> None:
        self.assertEqual(
            [at.Stratum.ZERO, at.Stratum.FEW, at.Stratum.FEW, at.Stratum.MANY, at.Stratum.SHARED],
            [at.stratum_of(0, 1), at.stratum_of(1, 2), at.stratum_of(5, 1), at.stratum_of(6, 1), at.stratum_of(0, 3)],
        )


class WholeProgramTest(unittest.TestCase):
    """Other modules complete the type hierarchy; they add no candidates and no call sites."""

    def test_dependency_classes_are_the_main_class_directories_of_other_modules(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for path in (
                "core/core/build/classes/kotlin/main",
                "core/other/build/classes/kotlin/main",
                "core/other/build/classes/java/main",
                "core/other/build/classes/kotlin/test",
                "core/other/build/tmp/build/classes/kotlin/main",
            ):
                (root / path).mkdir(parents=True)
            self.assertEqual(
                [
                    (root / "core/other/build/classes/java/main", "core/other/src/main/java"),
                    (root / "core/other/build/classes/kotlin/main", "core/other/src/main/kotlin"),
                ],
                at.dependency_classes(root, "core/core"),
            )

    def test_a_source_file_is_found_only_inside_the_module_of_its_root(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for path in ("core/core/src/main/kotlin/a/Spec.kt", "core/other/src/main/kotlin/b/Only.kt"):
                (root / path).parent.mkdir(parents=True, exist_ok=True)
                (root / path).write_text("package x\n", encoding="utf-8")
            find = at._source_index(root, ["core/core/src/main/kotlin", "core/core/src/test/kotlin", "core/other/src/main/kotlin"])
            self.assertEqual("core/core/src/main/kotlin/a/Spec.kt", find("x", "Spec.kt", "core/core/src/test/kotlin"))
            self.assertIsNone(find("x", "Only.kt", "core/core/src/test/kotlin"))
            self.assertEqual("core/other/src/main/kotlin/b/Only.kt", find("x", "Only.kt", "core/other/src/main/kotlin"))

    def test_the_inventory_keeps_only_the_module_candidates_and_sites(self) -> None:
        source = {
            "core/core/src/main/kotlin/p/A.kt": ["package p", "class A {", "    fun greet(): Int {", "        return 1", "    }", "}"],
            "core/core/src/test/kotlin/p/T.kt": ["package p", "class T {", "    fun check() {", "        A().greet()", "    }", "}"],
            "core/other/src/main/kotlin/q/B.kt": ["package q", "class B {", "    fun wave(): Int {", "        A().greet()", "        return 2", "    }", "}"],
        }
        greet = MethodId("p/A", "greet", "()I")
        methods = [
            JvmMethod(greet, "core/core/src/main/kotlin/p/A.kt", (3, 4), ()),
            JvmMethod(MethodId("p/T", "check", "()V"), "core/core/src/test/kotlin/p/T.kt", (4, 5), ((greet, 4),)),
            JvmMethod(MethodId("q/B", "wave", "()I"), "core/other/src/main/kotlin/q/B.kt", (4, 5), ((greet, 4),)),
        ]

        def line_text(path: str, line: int) -> str:
            lines = source.get(path, [])
            return lines[line - 1] if 0 < line <= len(lines) else ""

        candidates, _, _ = at.inventory(methods, lambda path: source.get(path, []), "m", line_text, "core/core")
        # `wave` belongs to another module, and its call to `greet` is outside this module.
        self.assertEqual(
            {"check": (), "greet": ("core/core/src/test/kotlin/p/T.kt:4",)}, {row.name: row.sites for row in candidates}
        )


class AnswerTest(unittest.TestCase):
    def test_a_complete_answer_lists_its_sites(self) -> None:
        stdout = json.dumps({"completeness": COMPLETE, "uses": [{"file": "a.kt", "line": 3, "context": "CODE"}]})
        self.assertEqual(at.Answer(True, frozenset({"a.kt:3"}), None), at.read_answer(0, stdout))

    def test_a_verdict_short_of_complete_qualifies_the_answer(self) -> None:
        stdout = json.dumps({"completeness": {**COMPLETE, "failures": 1}, "uses": []})
        self.assertFalse(at.read_answer(0, stdout).complete)

    def test_each_refusal_shape_names_its_reason(self) -> None:
        cases = {
            '{"type":"RECIPE_REJECTED","failure":"LINE_UNAVAILABLE"}': "recipe:LINE_UNAVAILABLE",
            '{"type":"REJECTED_DOCUMENT","document":{"rejection":{"type":"COMPLETION_UNPROVEN"}}}':
                "kast:COMPLETION_UNPROVEN",
            '{"type":"REJECTED_DOCUMENT","document":{"operation":"source.read","status":"REJECTED",'
            '"reason":"COMPILER_ANALYSIS_UNAVAILABLE"}}': "kast:source.read:COMPILER_ANALYSIS_UNAVAILABLE",
            "not json": "unparseable:exit-10",
        }
        for stdout, reason in cases.items():
            with self.subTest(reason=reason):
                self.assertEqual(at.Answer(False, None, reason), at.read_answer(10, stdout))

    def test_outcomes_separate_exactness_from_completeness(self) -> None:
        expected = frozenset({"a.kt:1"})
        self.assertEqual(
            [at.Outcome.EXACT_COMPLETE, at.Outcome.WRONG_COMPLETE, at.Outcome.EXACT_QUALIFIED,
             at.Outcome.WRONG_QUALIFIED, at.Outcome.REJECTED],
            [at.classify(at.Answer(True, expected, None), expected),
             at.classify(at.Answer(True, frozenset(), None), expected),
             at.classify(at.Answer(False, expected, None), expected),
             at.classify(at.Answer(False, frozenset(), None), expected),
             at.classify(at.Answer(False, None, "kast:X"), expected)],
        )


class ReconcileTest(unittest.TestCase):
    LINES = {1: "val x = listOf(", 2: "    1,", 3: "    run(2),", 4: ")", 9: "run(9)"}

    def text(self, _path: str, line: int) -> str:
        return self.LINES.get(line, "")

    def test_a_bytecode_line_that_does_not_name_the_call_pairs_with_the_nearby_line_that_does(self) -> None:
        sites, undone = at.reconcile(frozenset({"a.kt:2"}), frozenset({"a.kt:3"}), "run", self.text)
        self.assertEqual((frozenset({"a.kt:2"}), 1), (sites, undone))

    def test_a_missing_line_that_names_the_call_is_a_real_miss(self) -> None:
        sites, undone = at.reconcile(frozenset({"a.kt:9"}), frozenset({"a.kt:3"}), "run", self.text)
        self.assertEqual((frozenset({"a.kt:3"}), 0), (sites, undone))

    def test_a_line_beyond_the_distance_is_not_paired(self) -> None:
        sites, undone = at.reconcile(frozenset({"a.kt:2"}), frozenset({"a.kt:9"}), "run", self.text)
        self.assertEqual((frozenset({"a.kt:9"}), 0), (sites, undone))


class AffectedScoreTest(unittest.TestCase):
    PROBE = at.Probe("a.kt:2:f", "f", "a.kt", 2, 2, ("b.kt:4", "a.kt:9"))

    def report(self, **overrides: object) -> dict[str, object]:
        entry = {"name": "f", "file": "a.kt", "first": 2, "last": 6, "production": ["b.kt:4", "a.kt:10"], "tests": []}
        return {"completeness": {"state": "COMPLETE", "gaps": []}, "base": "HEAD", "changed": [entry], "removed": [],
                "unmapped_lines": 0, **overrides}

    @staticmethod
    def text(path: str, line: int) -> str:
        return "    map(::f)" if (path, line) == ("c.kt", 7) else "f()"

    def test_a_callable_reference_and_an_overridden_member_are_not_problems(self) -> None:
        report = self.report()
        report["changed"][0]["tests"] = ["c.kt:7"]  # type: ignore[index]
        report["changed"].append({"name": "p.Base.f", "file": "d.kt", "overridden_by": "f", "production": [], "tests": []})  # type: ignore[union-attr]
        self.assertEqual({"outcome": "EXACT_COMPLETE", "problems": []}, at.score_affected(report, [self.PROBE], self.text))

    def test_an_extra_call_is_a_problem(self) -> None:
        report = self.report()
        report["changed"][0]["tests"] = ["c.kt:8"]  # type: ignore[index]
        self.assertEqual("WRONG_COMPLETE", at.score_affected(report, [self.PROBE], self.text)["outcome"])

    def test_insertion_lands_after_the_first_line_that_opens_a_block(self) -> None:
        lines = ["", "fun f(", "  x: Int", ") {", "  x", "}"]
        self.assertEqual(4, at.insertion_line(lines, 2, 6))
        self.assertIsNone(at.insertion_line(["fun f() = 1"], 1, 1))

    def test_sites_after_an_insertion_move_down_one_line(self) -> None:
        self.assertEqual(("a.kt:2", "a.kt:10", "b.kt:4"),
                         tuple(at.shifted(site, {"a.kt": [2]}) for site in ("a.kt:2", "a.kt:9", "b.kt:4")))

    def test_shifted_sites_score_exact(self) -> None:
        self.assertEqual({"outcome": "EXACT_COMPLETE", "problems": []}, at.score_affected(self.report(), [self.PROBE], self.text))

    def test_a_missing_use_in_a_complete_report_is_wrong_complete(self) -> None:
        report = self.report()
        report["changed"][0]["production"] = ["b.kt:4"]  # type: ignore[index]
        scored = at.score_affected(report, [self.PROBE], self.text)
        self.assertEqual("WRONG_COMPLETE", scored["outcome"])
        self.assertEqual(["USES_DIFFER:a.kt:2:f:missing=['a.kt:10']:extra=[]"], scored["problems"])

    def test_unmapped_lines_and_extra_declarations_are_problems(self) -> None:
        report = self.report(unmapped_lines=1, completeness={"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE"]})
        report["changed"].append({"name": "g", "file": "c.kt", "first": 1, "last": 1, "production": [], "tests": []})  # type: ignore[union-attr]
        scored = at.score_affected(report, [self.PROBE], self.text)
        self.assertEqual(("WRONG_QUALIFIED", ["CHANGED_COUNT:2!=1", "UNMAPPED:1"]),
                         (scored["outcome"], scored["problems"]))


class ReviewEditTest(unittest.TestCase):
    def test_the_declaration_gains_a_defaulted_last_parameter(self) -> None:
        edit = rp.declaration_edit(["fun parse(value: String): Cookie? {"], "parse", 1)
        assert edit is not None
        text = "fun parse(value: String): Cookie? {"
        self.assertEqual("fun parse(value: String, strict: Boolean = error(\"strict is required\")): Cookie? {",
                         text[: edit.start] + edit.replacement + text[edit.end :])

    def test_a_trailing_function_type_or_a_multiline_list_is_not_edited(self) -> None:
        self.assertIsNone(rp.declaration_edit(["fun on(block: () -> Unit) {"], "on", 1))
        self.assertIsNone(rp.declaration_edit(["fun on(", "  x: Int", ") {"], "on", 1))

    def test_a_call_passes_the_flag_by_name(self) -> None:
        text = "val c = Cookie.parse(header)"
        start, end, replacement = rp.call_edit(text, "parse") or (0, 0, "")
        self.assertEqual("val c = Cookie.parse(header, strict = true)", text[:start] + replacement + text[end:])
        self.assertIsNone(rp.call_edit("parse(a) + parse(b)", "parse"))
        self.assertIsNone(rp.call_edit("reparse(a)", "parse"))

    def test_sharing_tiers_rank_three_or_more_first(self) -> None:
        self.assertEqual([3, 3, 2, 1, 1], [rp.sharing_tier(n) for n in (5, 3, 2, 1, 0)])


def method(owner: str, name: str, calls: tuple[tuple[str, int], ...], path: str = "m/src/test/kotlin/a/T.kt") -> rp.JvmMethod:
    from callsite_oracle import MethodId

    return rp.JvmMethod(MethodId(owner, name, "()V"), path, tuple(line for _, line in calls),
                        tuple((MethodId("a/DeclKt", target, "()V"), line) for target, line in calls))


class EnclosingTest(unittest.TestCase):
    def test_the_caller_method_names_the_declaration_that_holds_the_call(self) -> None:
        omitted = "m/src/test/kotlin/a/T.kt:12"
        for caller, expected in (
            (method("a/T", "some test", (("wrap", 12),)), rp.Enclosing("some test", "T")),
            (method("a/T", "check$lambda$0", (("wrap$default", 12),)), rp.Enclosing("check", "T")),
            (method("a/T", "text_delegate$lambda$0", (("wrap", 12),)), rp.Enclosing("text", "T")),
            (method("a/T$some test$1", "invokeSuspend", (("wrap", 12),)), rp.Enclosing("some test", "T")),
            (method("a/T$Inner", "run-x1Ab3c4", (("wrap", 12),)), rp.Enclosing("run", "T")),
            (method("a/UtilKt", "helper", (("wrap", 12),)), rp.Enclosing("helper", None)),
        ):
            with self.subTest(caller=caller.identity):
                self.assertEqual(expected, rp.enclosing_of([caller], omitted, "wrap"))

    def test_no_enclosing_declaration_when_the_caller_is_unnamed_ambiguous_or_absent(self) -> None:
        omitted = "m/src/test/kotlin/a/T.kt:12"
        self.assertIsNone(rp.enclosing_of([method("a/T", "<init>", (("wrap", 12),))], omitted, "wrap"))
        self.assertIsNone(rp.enclosing_of([method("a/T", "_init_$lambda$0", (("wrap", 12),))], omitted, "wrap"))
        # A recursive or overloaded call names the changed function itself.
        self.assertIsNone(rp.enclosing_of([method("a/T", "wrap", (("wrap", 12),))], omitted, "wrap"))
        self.assertIsNone(rp.enclosing_of([method("a/T", "a", (("wrap", 12),)), method("a/T", "b", (("wrap", 12),))],
                                          omitted, "wrap"))
        self.assertIsNone(rp.enclosing_of([method("a/T", "a", (("other", 12), ("wrap", 13)))], omitted, "wrap"))


class ReviewScoreTest(unittest.TestCase):
    def test_a_finding_names_the_site_within_the_line_tolerance(self) -> None:
        omitted = "core/src/main/kotlin/a/Use.kt:40"
        self.assertTrue(rp.names_omitted([{"file": "core/src/main/kotlin/a/Use.kt", "line": 41}], omitted))
        self.assertTrue(rp.names_omitted([{"file": "./a/Use.kt", "line": 40}], omitted))
        self.assertFalse(rp.names_omitted([{"file": "core/src/main/kotlin/a/Use.kt", "line": 45}], omitted))
        self.assertFalse(rp.names_omitted([{"file": "core/src/main/kotlin/a/Other.kt", "line": 40}], omitted))
        anchored = {"file": "core/src/main/kotlin/a/Decl.kt", "line": 3}
        self.assertTrue(rp.names_omitted([{**anchored, "problem": "It breaks the call at Use.kt:40."}], omitted))
        self.assertTrue(rp.names_omitted([{**anchored, "problem": "see `a/Use.kt:42`"}], omitted))
        self.assertFalse(rp.names_omitted([{**anchored, "problem": "It breaks the call at Use.kt:50."}], omitted))
        self.assertFalse(rp.names_omitted([{**anchored, "problem": "It breaks the call at b/Use.kt:40."}], omitted))

    def test_a_finding_names_the_declaration_that_holds_the_call_with_its_class_or_file(self) -> None:
        omitted = "core/src/test/kotlin/a/ClientFiltersTest.kt:379"
        test = {"name": "follows redirects", "owner": "ClientFiltersTest"}
        anchored = {"file": "core/src/main/kotlin/a/Decl.kt", "line": 3}

        def found(problem: str, enclosing: dict[str, object] = test, **finding: object) -> bool:
            return rp.names_omitted([{**anchored, **finding, "problem": problem}], omitted, enclosing)

        self.assertTrue(found("The test `Follows redirects` in ClientFiltersTest still omits it."))
        self.assertTrue(found("follows redirects never passes it", file="a/ClientFiltersTest.kt"))
        self.assertTrue(found("MemoryBody.text omits it", {"name": "text", "owner": "MemoryBody"}))
        self.assertTrue(found("text() in ClientFiltersTest.kt omits it", {"name": "text", "owner": None}))
        # The name alone, or the class alone, is not the call.
        self.assertFalse(found("follows redirects never passes it"))
        self.assertFalse(found("ClientFiltersTest has calls that omit it"))
        self.assertFalse(found("MemoryBody.textual omits it", {"name": "text", "owner": "MemoryBody"}))
        # Without an enclosing declaration only the location counts.
        self.assertFalse(rp.names_omitted([{**anchored, "problem": "follows redirects in ClientFiltersTest"}], omitted))

    def test_the_prompt_scopes_the_review_to_the_module(self) -> None:
        case = {"diff": "+x", "report": {"completeness": {"state": "COMPLETE", "gaps": []}, "changed": []}}
        plain, report = (rp.prompt(case, c, "core/core") for c in (rp.Condition.PLAIN, rp.Condition.JSON))
        self.assertIn("review only\nfiles under `core/core/`", plain)
        self.assertNotIn("<affected-report>", plain)
        self.assertIn("<affected-report>", report)

    def test_the_uses_presentation_lists_each_declaration_with_the_uses_the_diff_leaves(self) -> None:
        partial = {"state": "PARTIAL", "gaps": ["PARTIAL_REPLY"]}
        report = {"completeness": partial, "changed": [
            {"name": "query", "kind": "function", "file": "m/routing.kt", "first": 24, "last": 27,
             "completeness": {"state": "COMPLETE", "gaps": []},
             "production": [], "tests": ["m/RouterTest.kt:84"], "uses_in_diff": 2},
            {"name": "helper", "kind": "function", "file": "m/Use.kt", "first": 3, "last": 9, "completeness": partial,
             "production": [], "tests": [], "uses_in_diff": 0},
        ]}
        case = {"diff": "+x", "report": report}
        text = rp.prompt(case, rp.Condition.TEXT_INSTRUCTED, "m")
        self.assertIn("- `query`, function at m/routing.kt lines 24-27, used 2 times inside the diff. "
                      "Uses the diff does not edit:\n  - m/RouterTest.kt:84 (test)", text)
        self.assertIn("- `helper`, function at m/Use.kt lines 3-9, used 0 times inside the diff. "
                      "No uses outside the diff were found. This list may be incomplete.", text)
        self.assertIn("could not prove that every list is complete", text)
        self.assertIn("Report each use that the change breaks as its own finding", text)
        self.assertNotIn("<affected-report>", text)
        # Without the instruction the text form ends at its last entry; the JSON form can take the same instruction.
        bare = rp.prompt(case, rp.Condition.TEXT, "m")
        self.assertEqual(text, bare + rp.INSTRUCTION)
        self.assertNotIn("Report each use", bare)
        instructed = rp.prompt(case, rp.Condition.JSON_INSTRUCTED, "m")
        self.assertEqual(rp.prompt(case, rp.Condition.JSON, "m") + rp.INSTRUCTION, instructed)
        self.assertIn("<affected-report>", instructed)

    def test_run_refuses_case_reports_without_a_completeness_object(self) -> None:
        complete = {"state": "COMPLETE", "gaps": []}
        rp.require_completeness([{"id": "a", "report": {"completeness": complete, "changed": []}}])
        with self.assertRaises(SystemExit) as refused:
            rp.require_completeness([{"id": "a", "report": {"completeness": complete, "changed": []}},
                                     {"id": "b", "report": {"complete": True, "changed": []}}])
        self.assertTrue(str(refused.exception.code).startswith("CASES_OLD_SHAPE: 1 case reports"), refused.exception.code)
        # The preregistered case files keep their digests, so this revision refuses them rather than misread them.
        for name in ("review-http4k-core.json", "review-http4k-core-d3.json"):
            document = json.loads((Path(__file__).parent / "cases" / name).read_text(encoding="utf-8"))
            with self.subTest(cases=name), self.assertRaises(SystemExit):
                rp.require_completeness(document["cases"])

    def test_ledger_rows_before_d5_map_to_their_conditions(self) -> None:
        self.assertIs(rp.Condition.PLAIN, rp.ledger_condition({"arm": "plain"}))
        self.assertIs(rp.Condition.JSON, rp.ledger_condition({"arm": "report"}))
        self.assertIs(rp.Condition.TEXT_INSTRUCTED, rp.ledger_condition({"arm": "report", "presentation": "uses"}))
        self.assertIs(rp.Condition.JSON_INSTRUCTED, rp.ledger_condition({"arm": "json-instructed"}))
        with self.assertRaises(SystemExit):
            rp.ledger_condition({"arm": "report", "presentation": "toon"})

    def test_a_comparison_counts_discordant_pairs_in_its_direction(self) -> None:
        def arms(plain: bool, text: bool) -> dict[rp.Condition, dict[str, object]]:
            return {rp.Condition.PLAIN: {"found": plain}, rp.Condition.TEXT: {"found": text}}

        paired = {"a": arms(False, True), "b": arms(False, True), "c": arms(True, False), "d": arms(True, True)}
        result = rp.compare(paired, rp.Comparison.parse("plain:text"))
        self.assertEqual({"treatment_only": 2, "baseline_only": 1}, result["discordant"])
        self.assertEqual(0.25, result["difference"])
        self.assertEqual("FAIL", result["gate_d"])
        self.assertNotIn("gate_d", rp.compare(paired, rp.Comparison.parse("text:plain")))

    def test_exact_mcnemar_matches_binomial_tails(self) -> None:
        # 8 discordant pairs all one way: 2 * (1/2)^8.
        self.assertAlmostEqual(2 / 256, rp.exact_mcnemar(8, 0))
        self.assertEqual(1.0, rp.exact_mcnemar(0, 0))
        self.assertEqual(1.0, rp.exact_mcnemar(3, 3))


class OverriddenDeclarationTests(unittest.TestCase):
    """A report entry for the declaration that a changed function overrides has no line range."""

    REPORT = {
        "completeness": {"state": "COMPLETE", "gaps": []},
        "changed": [
            {
                "name": "org.example.Body.length", "kind": "PROPERTY", "file": "Body.kt", "overridden_by": "length",
                "completeness": {"state": "COMPLETE", "gaps": []},
                "production": ["Gzip.kt:67"], "tests": [], "uses_in_diff": 0,
            }
        ],
    }

    def test_text_names_the_overriding_function(self) -> None:
        text = rp.presented_uses(self.REPORT)
        self.assertIn("which `length` overrides: a call bound to it can run the change. Used 0 times", text)
        self.assertIn("  - Gzip.kt:67 (production)", text)

    def test_json_keeps_the_overriding_function(self) -> None:
        entry = json.loads(rp.presented_report(self.REPORT))["changed"][0]
        self.assertEqual("length", entry["overridden_by"])
        self.assertNotIn("first", entry)


if __name__ == "__main__":
    unittest.main()
