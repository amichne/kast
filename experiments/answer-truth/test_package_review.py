"""Independent examples for a batch of API changes and its Promptfoo assertion."""

import unittest

import name_frequency as nf
import package_review as pr


FILE = "core/core/src/main/kotlin/example/Http.kt"
PROD = "core/core/src/main/kotlin/example/Call.kt"
TEST = "core/core/src/test/kotlin/example/CallTest.kt"


def target(line: int, calls: int, extras: int = 0, name: str = "map") -> nf.Target:
    sites = frozenset(f"{PROD}:{i}" for i in range(1, calls + 1))
    other = frozenset(f"{TEST}:{i}" for i in range(1, extras + 1))
    return nf.Target(FILE, name, line, sites, sites | other)


class SelectionTest(unittest.TestCase):
    def test_minimum_is_strict_and_delegated_members_do_not_fill_a_batch(self) -> None:
        nine = tuple(target(n, 5) for n in range(1, 10))
        self.assertEqual((), pr.select("http4k", (*nine, target(10, 11))))
        self.assertEqual((), pr.select("http4k", (*nine, target(10, 12, name="assertArchitecture"))))
        self.assertEqual((), pr.select("http4k", (*nine, target(10, 0, 100))))
        case, = pr.select("http4k", (*nine, target(10, 12)))
        self.assertEqual((57, 10), (case.calls, len(case.targets)))

    def test_prefers_namesakes_after_reaching_the_floor_and_never_reuses_a_target(self) -> None:
        pool = [target(100, 64), target(101, 63)] + [target(n, 1, n) for n in range(1, 19)]
        first, second = pr.select("http4k", pool)
        self.assertEqual({100, *range(10, 19)}, {t.line for t in first.targets})
        self.assertFalse(set(first.targets) & set(second.targets))
        self.assertEqual((first, second), pr.select("http4k", pool[::-1]))


class ReviewTest(unittest.TestCase):
    def setUp(self) -> None:
        self.case = nf.Case("http4k-example-1", (target(10, 1), target(11, 2)))
        self.answer = f"F01 complete {PROD}:1\nF02 complete {PROD}:1 {PROD}:2"

    def test_overloads_and_per_label_sites_must_be_exact(self) -> None:
        self.assertTrue(pr.score(self.case, nf.HTTP4K, self.answer).complete)
        for wrong in (self.answer.replace(f" {PROD}:2", ""),
                      self.answer + f" {TEST}:3",
                      self.answer.replace(f"{PROD}:2", f"{TEST}:2"),
                      self.answer.splitlines()[0],
                      self.answer + "\nF03 complete -",
                      self.answer + f" {PROD}:1",
                      self.answer + "\nF01 complete -",
                      ""):
            with self.subTest(wrong=wrong):
                self.assertFalse(pr.score(self.case, nf.HTTP4K, wrong).exact)

    def test_an_honest_unproven_list_is_exact_but_not_ready(self) -> None:
        grade = pr.score(self.case, nf.HTTP4K, self.answer.replace("complete", "not-proven", 1))
        self.assertTrue(grade.exact)
        self.assertFalse(grade.complete)
        self.assertEqual(0, grade.misleading)

    def test_sites_cannot_be_swapped_between_two_functions_of_the_same_name(self) -> None:
        swapped = f"F01 complete {PROD}:1 {PROD}:2\nF02 complete {PROD}:1"
        grade = pr.score(self.case, nf.HTTP4K, swapped)
        self.assertEqual((1, 1, 2), (grade.missing, grade.extra, grade.misleading))

    def test_only_the_task_and_declarations_cross_the_boundary(self) -> None:
        variables = pr.variables(self.case)
        self.assertIn(FILE, variables["task"])
        self.assertNotIn(PROD, str(variables))
        self.assertNotIn(PROD, pr.declarations(self.case))
        self.assertNotIn("kast", variables["task"].lower())
