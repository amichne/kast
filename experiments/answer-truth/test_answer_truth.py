"""Pure rules of the answer-truth suite and the review-placement cases, with explicit values."""

from __future__ import annotations

import json
import unittest

import answer_truth as at
import review_placement as rp

COMPLETE = {"type": "complete", "status": "complete", "exhaustive": True, "failures": 0, "omissions": 0,
            "evidence_complete": True}


class StratumTest(unittest.TestCase):
    def test_a_shared_name_outranks_the_site_count(self) -> None:
        self.assertEqual(
            [at.Stratum.ZERO, at.Stratum.FEW, at.Stratum.FEW, at.Stratum.MANY, at.Stratum.SHARED],
            [at.stratum_of(0, 1), at.stratum_of(1, 2), at.stratum_of(5, 1), at.stratum_of(6, 1), at.stratum_of(0, 3)],
        )


class AnswerTest(unittest.TestCase):
    def test_a_complete_answer_lists_its_sites(self) -> None:
        stdout = json.dumps({"verdict": COMPLETE, "sites": [{"file": "a.kt", "line": 3, "context": "CODE"}]})
        self.assertEqual(at.Answer(True, frozenset({"a.kt:3"}), None), at.read_answer(0, stdout))

    def test_a_verdict_short_of_complete_qualifies_the_answer(self) -> None:
        stdout = json.dumps({"verdict": {**COMPLETE, "failures": 1}, "sites": []})
        self.assertFalse(at.read_answer(0, stdout).complete)

    def test_each_refusal_shape_names_its_reason(self) -> None:
        cases = {
            '{"type":"recipe_rejected","reason":"LINE_UNAVAILABLE"}': "recipe:LINE_UNAVAILABLE",
            '{"type":"rejected_document","document":{"rejection":{"type":"COMPLETION_UNPROVEN"}}}':
                "kast:COMPLETION_UNPROVEN",
            '{"type":"rejected_document","document":{"operation":"source.read","status":"rejected",'
            '"reason":"compiler-analysis-unavailable"}}': "kast:source.read:compiler-analysis-unavailable",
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
        return {"type": "affected", "complete": True, "changed": [entry], "unmapped_lines": 0, **overrides}

    def test_insertion_lands_after_the_first_line_that_opens_a_block(self) -> None:
        lines = ["", "fun f(", "  x: Int", ") {", "  x", "}"]
        self.assertEqual(4, at.insertion_line(lines, 2, 6))
        self.assertIsNone(at.insertion_line(["fun f() = 1"], 1, 1))

    def test_sites_after_an_insertion_move_down_one_line(self) -> None:
        self.assertEqual(("a.kt:2", "a.kt:10", "b.kt:4"),
                         tuple(at.shifted(site, {"a.kt": [2]}) for site in ("a.kt:2", "a.kt:9", "b.kt:4")))

    def test_shifted_sites_score_exact(self) -> None:
        self.assertEqual({"outcome": "EXACT_COMPLETE", "problems": []}, at.score_affected(self.report(), [self.PROBE]))

    def test_a_missing_use_in_a_complete_report_is_wrong_complete(self) -> None:
        report = self.report()
        report["changed"][0]["production"] = ["b.kt:4"]  # type: ignore[index]
        scored = at.score_affected(report, [self.PROBE])
        self.assertEqual("WRONG_COMPLETE", scored["outcome"])
        self.assertEqual(["USES_DIFFER:a.kt:2:f:missing=['a.kt:10']:extra=[]"], scored["problems"])

    def test_unmapped_lines_and_extra_declarations_are_problems(self) -> None:
        report = self.report(unmapped_lines=1, complete=False)
        report["changed"].append({"name": "g", "file": "c.kt", "first": 1, "last": 1, "production": [], "tests": []})  # type: ignore[union-attr]
        scored = at.score_affected(report, [self.PROBE])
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

    def test_exact_mcnemar_matches_binomial_tails(self) -> None:
        # 8 discordant pairs all one way: 2 * (1/2)^8.
        self.assertAlmostEqual(2 / 256, rp.exact_mcnemar(8, 0))
        self.assertEqual(1.0, rp.exact_mcnemar(0, 0))
        self.assertEqual(1.0, rp.exact_mcnemar(3, 3))


if __name__ == "__main__":
    unittest.main()
