"""Rules of the wide change sets, with explicit values and no checkout."""

from __future__ import annotations

import unittest

import change_sets as cs
import compiler_oracle as co
import navigation

MAIN = f"{navigation.MODULE}/src/main/kotlin/org/http4k"
WIDE = f"{MAIN}/core/Wide.kt"
CALLER = f"{navigation.MODULE}/src/test/kotlin/org/http4k/CallerTest.kt"
OTHER_MODULE = "other/src/main/kotlin/Other.kt"


def use(site: str, kind: co.UseKind = co.UseKind.USE) -> co.Use:
    file, line = site.rsplit(":", 1)
    return co.Use(file, int(line), 1, kind)


def workspace(functions: int, calls: int) -> tuple[list[co.Probe], dict[str, list[str]]]:
    """One file with `functions` declarations, each with `calls` calls on its own lines of a test."""
    probes: list[co.Probe] = [
        co.Compiled(f"{WIDE}:{number}:f{number}",
                    frozenset(use(f"{CALLER}:{(number - 1) * calls + call}") for call in range(1, calls + 1)))
        for number in range(1, functions + 1)
    ]
    files = {
        WIDE: [f"fun f{number}() = 1" for number in range(1, functions + 1)],
        CALLER: [f"f{number}()" for number in range(1, functions + 1) for _ in range(calls)],
        OTHER_MODULE: ["f1()"],
    }
    return probes, files


def only(cases: tuple[cs.ChangeSet, ...]) -> cs.ChangeSet:
    (case,) = cases
    return case


class SelectionTest(unittest.TestCase):
    def test_a_file_must_exceed_the_solved_size_on_both_axes(self) -> None:
        self.assertEqual((), cs.change_sets(*workspace(functions=4, calls=30)))
        self.assertEqual((), cs.change_sets(*workspace(functions=7, calls=8)))
        case = only(cs.change_sets(*workspace(functions=8, calls=8)))
        self.assertEqual((cs.Size(8, 64), "core/Wide"), (case.size, case.name))

    def test_only_uses_inside_the_module_that_are_calls_are_expected(self) -> None:
        probes, files = workspace(functions=8, calls=8)
        first = probes[0]
        assert isinstance(first, co.Compiled)
        probes[0] = co.Compiled(first.id, first.uses | {
            use(f"{OTHER_MODULE}:1"), use(f"{CALLER}:60", co.UseKind.IMPORT),
            use(f"{CALLER}:61", co.UseKind.CALLABLE_REFERENCE)})
        self.assertEqual(64, only(cs.change_sets(probes, files)).size.sites)

    def test_an_override_is_left_out_because_its_callers_depend_on_the_convention(self) -> None:
        probes, files = workspace(functions=9, calls=8)
        files[WIDE][8] = "    override fun f9() = 1"
        self.assertEqual([f"f{n}" for n in range(1, 9)], [f.name for f in only(cs.change_sets(probes, files)).functions])

    def test_labels_follow_the_source_order_and_the_text_floor_excludes_the_declaration(self) -> None:
        probes, files = workspace(functions=12, calls=5)
        case = only(cs.change_sets(list(reversed(probes)), files))
        self.assertEqual([f"F{n:02d}" for n in range(1, 13)], [f.label for f in case.functions])
        self.assertEqual(list(range(1, 13)), [f.line for f in case.functions])
        self.assertTrue(cs.text_floor(case).solved)


class AnswerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.case = only(cs.change_sets(*workspace(functions=8, calls=8)))
        self.lines = [f"{f.label} {' '.join(sorted(f.expected))}" for f in self.case.functions]

    def score(self, lines: list[str]) -> cs.Score:
        return cs.grade(cs.parse("\n".join(lines), self.case), self.case)

    def test_the_expected_sites_solve_the_case(self) -> None:
        score = self.score(self.lines)
        self.assertTrue(score.solved)
        self.assertEqual((8, 64, 64, 0), (score.exact, score.expected, score.found, score.extra))

    def test_one_missed_and_one_extra_site_each_cost_their_function(self) -> None:
        missed = self.lines[0].rsplit(" ", 1)[0]
        extra = f"{self.lines[1]} {CALLER}:1"
        score = self.score([missed, extra, *self.lines[2:]])
        self.assertFalse(score.solved)
        self.assertEqual((6, 63, 1), (score.exact, score.found, score.extra))

    def test_an_answer_outside_the_format_earns_nothing(self) -> None:
        for lines in (self.lines[1:], [*self.lines, self.lines[0]], ["F01", *self.lines[1:]],
                      ["F01 Caller.kt", *self.lines[1:]], ["F01 - -", *self.lines[1:]], ["Done.", *self.lines]):
            with self.subTest(first=lines[0], count=len(lines)):
                self.assertIsInstance(cs.parse("\n".join(lines), self.case), cs.Malformed)
                self.assertEqual((0, 0), (self.score(lines).exact, self.score(lines).found))

    def test_a_dash_states_that_a_function_has_no_call(self) -> None:
        score = self.score(["F01 -", *self.lines[1:]])
        self.assertEqual((7, 56, 0), (score.exact, score.found, score.extra))

    def test_the_prompt_names_each_function_and_no_expected_site(self) -> None:
        text = cs.prompt(self.case)
        for function in self.case.functions:
            self.assertIn(f"{function.label} {function.name} at line {function.line}\n", text)
        self.assertNotIn(CALLER, text)


class HeadroomTest(unittest.TestCase):
    def test_six_one_sided_pairs_are_the_fewest_that_can_reach_five_percent(self) -> None:
        self.assertEqual(6, cs.discordant_pairs_needed())
        self.assertFalse(cs.can_show_gain(5))
        self.assertTrue(cs.can_show_gain(6))


if __name__ == "__main__":
    unittest.main()
