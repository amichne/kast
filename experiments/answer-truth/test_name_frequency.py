"""Rules of the name-frequency cases, with explicit values and no checkout."""

from __future__ import annotations

import unittest

import name_frequency as nf

FILE = "core/core/src/main/kotlin/org/http4k/A.kt"
CALLER = "core/core/src/test/kotlin/org/http4k/CallerTest.kt"


def target(name: str, line: int, calls: int, text: int) -> nf.Target:
    sites = [f"{CALLER}:{n}" for n in range(1, text + 1)]
    return nf.Target(FILE, name, line, frozenset(sites[:calls]), frozenset(sites))


def pool() -> list[nf.Target]:
    """Enough functions of each band, with 1 to 9 calls each."""
    lines = {nf.Band.RARE: 15, nf.Band.MEDIUM: 50, nf.Band.COMMON: 200}
    return [
        target(f"{band.name.lower()}{n}", 1000 * index + n, 1 + n % 9, count)
        for index, (band, count) in enumerate(lines.items())
        for n in range(40)
    ]


class SelectionTest(unittest.TestCase):
    def test_each_band_has_equal_cases_that_share_no_function(self) -> None:
        cases = nf.frequency_cases(pool())
        self.assertEqual(3 * nf.CASES_PER_BAND, len(cases))
        ids = [t.id for case in cases for t in case.targets]
        self.assertEqual(len(ids), len(set(ids)))
        for case in cases:
            self.assertEqual(nf.FUNCTIONS_PER_CASE, len({t.name for t in case.targets}))

    def test_a_matched_case_has_the_calls_of_its_model(self) -> None:
        cases = {case.name: case for case in nf.frequency_cases(pool())}
        for number in range(1, nf.CASES_PER_BAND + 1):
            calls = {cases[f"{band}-{number}"].calls for band in ("rare", "medium", "common")}
            self.assertEqual(1, len(calls))

    def test_the_order_of_the_input_does_not_change_the_cases(self) -> None:
        self.assertEqual(nf.frequency_cases(pool()), nf.frequency_cases(list(reversed(pool()))))

    def test_a_function_with_no_call_an_invisible_call_or_too_many_calls_is_left_out(self) -> None:
        invisible = nf.Target(FILE, "invoke", 1, frozenset({f"{CALLER}:9"}), frozenset({f"{CALLER}:1"}))
        kept = target("kept", 2, 3, 5)
        many = target("many", 3, nf.MOST_CALLS + 1, 60)
        self.assertEqual((kept,), nf.eligible([invisible, target("none", 4, 0, 5), many, kept]))

    def test_too_few_functions_is_an_error_and_not_a_smaller_case(self) -> None:
        with self.assertRaises(nf.TooFewFunctions):
            nf.frequency_cases(pool()[:-15])


class AnswerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.case = nf.Case("one", (target("a", 1, 2, 4),))

    def verdict(self, text: str) -> nf.Verdict:
        return nf.grade(nf.parse(text, self.case), self.case)["F01"]

    def test_the_verdict_separates_the_list_from_the_claim(self) -> None:
        right, wrong = f"{CALLER}:1 {CALLER}:2", f"{CALLER}:1"
        self.assertEqual(nf.Verdict.TRUSTED, self.verdict(f"F01 complete {right}"))
        self.assertEqual(nf.Verdict.CAUTIOUS, self.verdict(f"F01 not-proven {right}"))
        self.assertEqual(nf.Verdict.MISLEADING, self.verdict(f"F01 complete {wrong}"))
        self.assertEqual(nf.Verdict.WARNED, self.verdict(f"F01 not-proven {wrong}"))

    def test_an_extra_line_also_makes_a_complete_list_misleading(self) -> None:
        self.assertEqual(nf.Verdict.MISLEADING, self.verdict(f"F01 complete {CALLER}:1 {CALLER}:2 {CALLER}:3"))
        self.assertEqual(nf.Verdict.MISLEADING, self.verdict("F01 complete -"))

    def test_text_around_the_lines_is_ignored(self) -> None:
        self.assertEqual(nf.Verdict.TRUSTED, self.verdict(f"Result:\n`F01 complete {CALLER}:1 {CALLER}:2`\nDone."))

    def test_a_missing_repeated_or_unmarked_line_is_unreadable(self) -> None:
        for text in ("", "F01", f"F01 {CALLER}:1", "F01 complete", "F01 complete Caller.kt", "F01 complete -\nF01 complete -"):
            with self.subTest(text=text):
                self.assertEqual({"F01": nf.Unreadable()}, nf.parse(text, self.case))

    def test_the_prompt_places_each_function_and_names_no_caller(self) -> None:
        text = nf.prompt(self.case)
        self.assertIn(f"F01 a at {FILE}:1\n", text)
        self.assertNotIn(CALLER, text)


def episode(case: str, arm: nf.Arm, usd: float, misleading: int = 0, text_lines: int = 10) -> nf.Episode:
    verdicts = {verdict: 0 for verdict in nf.Verdict} | {nf.Verdict.MISLEADING: misleading}
    return nf.Episode("model", case, arm, text_lines, verdicts, usd)


class ReportTest(unittest.TestCase):
    def test_the_rank_correlation_follows_the_direction_and_shares_tied_ranks(self) -> None:
        self.assertAlmostEqual(-1.0, nf.spearman([1, 2, 3], [9, 5, 1]))
        self.assertEqual([1.5, 1.5, 3.0], nf._ranks([4, 4, 7]))

    def test_the_permutation_test_separates_a_trend_from_no_trend(self) -> None:
        xs = list(range(10))
        self.assertLess(nf.permutation_p(xs, [-x for x in xs], rounds=2_000), 0.01)
        self.assertGreater(nf.permutation_p(xs, [5, 1, 8, 2, 9, 0, 7, 3, 6, 4], rounds=2_000), 0.2)

    def test_the_pattern_uses_the_frequency_cases_and_the_confidence_uses_all(self) -> None:
        episodes = [
            episode(case, arm, cost, wrong, lines)
            for case, lines, kast, wrong_source in (
                ("rare-1", 40, 1.0, 0), ("medium-1", 240, 0.5, 0), ("common-1", 1100, 0.2, 1), ("wide-Uri", 5, 0.1, 2))
            for arm, cost, wrong in ((nf.Arm.SOURCE, 1.0, wrong_source), (nf.Arm.KAST, kast, 0))
        ]
        found = nf.report(episodes)
        self.assertEqual(-1.0, found["primary_cost_pattern"]["spearman"])  # type: ignore[index]
        self.assertEqual({"kast_lower": 2, "source_lower": 0, "sign_p": 0.5}, found["primary_misleading_lists"])


if __name__ == "__main__":
    unittest.main()
