"""Rules of the name-frequency cases, with explicit values and no checkout."""

from __future__ import annotations

import unittest
from dataclasses import replace
from pathlib import Path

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
        cases = nf.frequency_cases(pool(), 40)
        self.assertEqual(3 * nf.CASES_PER_BAND, len(cases))
        ids = [t.id for case in cases for t in case.targets]
        self.assertEqual(len(ids), len(set(ids)))
        for case in cases:
            self.assertEqual(nf.FUNCTIONS_PER_CASE, len({t.name for t in case.targets}))

    def test_a_matched_case_has_the_calls_of_its_model(self) -> None:
        cases = {case.name: case for case in nf.frequency_cases(pool(), 40)}
        for number in range(1, nf.CASES_PER_BAND + 1):
            calls = {cases[f"{band}-{number}"].calls for band in ("rare", "medium", "common")}
            self.assertEqual(1, len(calls))

    def test_the_order_of_the_input_does_not_change_the_cases(self) -> None:
        self.assertEqual(nf.frequency_cases(pool(), 40), nf.frequency_cases(list(reversed(pool())), 40))

    def test_a_function_with_no_call_an_invisible_call_or_too_many_calls_is_left_out(self) -> None:
        invisible = nf.Target(FILE, "invoke", 1, frozenset({f"{CALLER}:9"}), frozenset({f"{CALLER}:1"}))
        kept = target("kept", 2, 3, 5)
        many = target("many", 3, 41, 60)
        self.assertEqual((kept,), nf.eligible([invisible, target("none", 4, 0, 5), many, kept], 40))

    def test_too_few_functions_is_an_error_and_not_a_smaller_case(self) -> None:
        with self.assertRaises(nf.TooFewFunctions):
            nf.frequency_cases(pool()[:-15], 40)


class AnswerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.case = nf.Case("one", (target("a", 1, 2, 4),))

    def verdict(self, text: str) -> nf.Verdict:
        return nf.grade(nf.parse(text, self.case, nf.HTTP4K), self.case)["F01"]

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

    def test_the_function_name_can_stand_between_the_label_and_the_confidence(self) -> None:
        self.assertEqual(nf.Verdict.TRUSTED, self.verdict(f"F01 a complete {CALLER}:1 {CALLER}:2"))
        self.assertEqual({"F01": nf.Unreadable()}, nf.parse(f"F01 other complete {CALLER}:1", self.case, nf.HTTP4K))

    def test_a_remark_that_starts_with_a_label_is_no_second_claim(self) -> None:
        self.assertEqual(nf.Verdict.TRUSTED, self.verdict(f"F01 has 2 calls.\nF01 complete {CALLER}:1 {CALLER}:2"))

    def test_a_missing_repeated_or_unmarked_line_is_unreadable(self) -> None:
        for text in ("", "F01", f"F01 {CALLER}:1", "F01 complete", "F01 complete Caller.kt", "F01 complete -\nF01 complete -"):
            with self.subTest(text=text):
                self.assertEqual({"F01": nf.Unreadable()}, nf.parse(text, self.case, nf.HTTP4K))

    def test_the_prompt_places_each_function_and_names_no_caller(self) -> None:
        text = nf.prompt(self.case, nf.HTTP4K)
        self.assertIn(f"F01 a at {FILE}:1\n", text)
        self.assertNotIn(CALLER, text)


def episode(case: str, arm: nf.Arm, usd: float, misleading: int = 0, text_lines: int = 10) -> nf.Episode:
    verdicts = {verdict: 0 for verdict in nf.Verdict} | {nf.Verdict.MISLEADING: misleading}
    return nf.Episode("model", case, arm, text_lines, verdicts, usd, run=1, tokens=100, calls=3)


class WorkspaceTest(unittest.TestCase):
    def test_a_site_must_be_in_a_source_set_of_the_workspace(self) -> None:
        case = nf.Case("one", (target("a", 1, 2, 4),))
        inside, outside = "lib/src/apiTest/kotlin/A.kt:3", "lib/src/other/kotlin/A.kt:3"
        read = lambda site, workspace: nf.parse(f"F01 complete {site}", case, workspace)["F01"]  # noqa: E731
        self.assertEqual(nf.Claim(nf.Confidence.COMPLETE, frozenset({inside})), read(inside, nf.KONSIST))
        for site, workspace in ((outside, nf.KONSIST), (inside, nf.HTTP4K), ("lib/src/main/kotlin/../A.kt:3", nf.KONSIST)):
            self.assertEqual(nf.Unreadable(), read(site, workspace))

    def test_each_prompt_names_the_module_and_all_of_its_source_sets(self) -> None:
        case = nf.Case("one", (target("a", 1, 2, 4),))
        self.assertIn("under core/core/src that calls each function, in main, test and testFixtures. ", nf.prompt(case, nf.HTTP4K))
        self.assertIn("under lib/src that calls each function, in main, test, apiTest, integrationTest, konsistTest and "
                      "testsnippet. ", nf.prompt(case, nf.KONSIST))

    def test_each_prompt_states_the_rules_for_overrides_file_kinds_and_paths(self) -> None:
        case = nf.Case("one", (target("a", 1, 2, 4),))
        for workspace in (nf.HTTP4K, nf.KONSIST):
            text = nf.prompt(case, workspace)
            self.assertIn("the call is not a call to the function that it overrides", text)
            self.assertIn("Count only lines in .kt and .java files.", text)
            self.assertIn(f"Start each path with {workspace.path}/src/. ", text)

    def test_a_documentation_line_makes_a_complete_list_misleading(self) -> None:
        case = nf.Case("one", (target("a", 1, 2, 4),))
        sites = " ".join(sorted(case.targets[0].expected))
        text = f"F01 complete {sites} {nf.HTTP4K.path}/src/test/kotlin/A.ktdoc:3"
        self.assertIs(nf.Verdict.MISLEADING, nf.grade(nf.parse(text, case, nf.HTTP4K), case)["F01"])

    def test_the_frozen_konsist_cases_agree_with_their_oracle(self) -> None:
        probes = {p.id for p in nf.oracle.load_frozen(nf.KONSIST.oracle_file).probes}
        rows = [line.split("\t") for line in nf.KONSIST.cases_file.read_text().splitlines()[1:]]
        self.assertEqual(probes, {function for _, function in rows})
        self.assertEqual(3 * nf.CASES_PER_BAND + nf.WIDE_CASES, len({case for case, _ in rows}))

    def test_a_wide_case_is_a_whole_file_in_the_size_range(self) -> None:
        def file(name: str, functions: int, calls: int) -> list[nf.Target]:
            return [nf.Target(f"{name}.kt", f"f{n}", n, frozenset(f"{name}{n}:{c}" for c in range(1, calls + 1)), frozenset())
                    for n in range(1, functions + 1)]
        fitting = [t for n in range(8) for t in file(f"Fit{n}", 6, 10)]
        cases = nf.wide_cases([*file("Few", 4, 30), *file("Small", 6, 9), *file("Large", 10, 25), *fitting])
        self.assertEqual(nf.WIDE_CASES, len(cases))
        self.assertTrue(all(case.name.startswith("wide-Fit") for case in cases))


class ReportTest(unittest.TestCase):
    def test_cost_stability_preserves_paired_cases_including_repeats(self) -> None:
        trusted = {v: 0 for v in nf.Verdict} | {nf.Verdict.TRUSTED: 2}
        source = nf.Episode("model", "rare-1", nf.Arm.SOURCE, 20, trusted, 1.0, 1, 100, 3)
        rows = []
        for case in ("rare-1", "rare-2", "common-1", "common-2"):
            for repeat in (1, 2):
                left = replace(source, case=case, run=repeat)
                rows.extend((left, replace(left, arm=nf.Arm.KAST, usd=0.25 if repeat == 1 else 0.75)))
        result = nf.cost_stability(rows, rounds=100)
        self.assertEqual(4, result["cases"])
        self.assertEqual(4, result["lower_spend"])
        self.assertEqual(0.5, result["saving"])
        self.assertEqual([0.5, 0.5], result["leave_one_out"])
        self.assertEqual([0.5, 0.5], result["middle_95"])
        self.assertEqual(result, nf.cost_stability(list(reversed(rows)), rounds=100))
        with self.assertRaises(ValueError):
            nf.cost_stability(rows[1:], rounds=100)

    def test_cost_stability_never_assigns_a_price_to_an_empty_denominator(self) -> None:
        lost = {v: 0 for v in nf.Verdict} | {nf.Verdict.MISLEADING: 1}
        left = nf.Episode("model", "a", nf.Arm.SOURCE, 20, lost, 0.6, 1, 100, 3)
        right = replace(left, arm=nf.Arm.KAST)
        result = nf.cost_stability([left, right], rounds=100)
        self.assertIsNone(result["saving"])
        self.assertIsNone(result["middle_95"])
        self.assertEqual(100, result["undefined"])

    def test_productivity_charges_every_attempt_and_requires_all_lists_in_a_session(self) -> None:
        trusted = {v: 0 for v in nf.Verdict} | {nf.Verdict.TRUSTED: 2}
        check = trusted | {nf.Verdict.TRUSTED: 1, nf.Verdict.CAUTIOUS: 1}
        first = nf.Episode("model", "a", nf.Arm.SOURCE, 20, trusted, 0.6, 1, 100, 3)
        second = replace(first, case="b", verdicts=check, tokens=200, usd=0.4)
        result = nf.productivity([first, second, replace(first, arm=nf.Arm.KAST, usd=0.3),
                                  replace(second, arm=nf.Arm.KAST, verdicts=trusted, usd=0.2)])
        self.assertEqual(2, result["source"]["exact"])
        self.assertEqual(1, result["source"]["complete"])
        self.assertEqual(300, result["source"]["tokens"])
        self.assertEqual(1.0, result["source"]["usd_per_complete"])
        self.assertEqual(0.25, result["kast"]["usd_per_complete"])
        self.assertEqual(1, result["source"]["both_complete"])
        self.assertEqual(0.6, result["source"]["usd_when_both_complete"])
        self.assertEqual(0.3, result["kast"]["usd_when_both_complete"])

    def test_no_success_has_no_unit_price_and_missing_or_unequal_pairs_are_rejected(self) -> None:
        lost = {v: 0 for v in nf.Verdict} | {nf.Verdict.MISLEADING: 1}
        left = nf.Episode("model", "a", nf.Arm.SOURCE, 20, lost, 0.6, 1, 100, 3)
        right = replace(left, arm=nf.Arm.KAST)
        self.assertIsNone(nf.productivity([left, right])["source"]["usd_per_complete"])
        for rows in ([left], [left, left, right], [left, replace(right, run=2)],
                     [left, replace(right, model="other")], [left, replace(right, calls=4)]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                nf.productivity(rows)

    def test_checked_in_session_ledgers_keep_all_pairs(self) -> None:
        for filename, count in (("name-frequency", 192), ("name-frequency-konsist", 192),
                                ("name-frequency-konsist-clear-rules", 48)):
            episodes = nf.read_ledger(Path(__file__).with_name(f"{filename}.tsv"))
            self.assertEqual(count, len(episodes))
            for model in {e.model for e in episodes}:
                result = nf.productivity([e for e in episodes if e.model == model])
                self.assertEqual(24 * (3 if model == "Haiku 5.5" else 1), result["source"]["sessions"])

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
        self.assertEqual(-1.0, found["cost_pattern"]["spearman"])  # type: ignore[index]
        self.assertEqual({"kast_lower": 2, "source_lower": 0, "sign_p": 0.5}, found["misleading_lists"])


if __name__ == "__main__":
    unittest.main()
