"""Check the exact statistics against closed forms and against slow, independent calculations."""

from __future__ import annotations

import math
import unittest
from fractions import Fraction

from exact import Interval, Tail, TooFew, clopper_pearson, holm, mcnemar, median, median_interval, paired_difference

Z = 1.959963984540054


def fraction_tail(k: int, n: int, p: Fraction) -> float:
    return float(sum((math.comb(n, i) * p**i * (1 - p) ** (n - i) for i in range(k, n + 1)), Fraction(0)))


def slow_score(gained: int, lost: int, pairs: int, delta: float) -> float:
    """The score with the restricted share found by a search over the likelihood instead of the closed form."""

    def likelihood(q: float) -> float:
        cells = ((lost, q), (gained, q + delta), (pairs - gained - lost, 1 - 2 * q - delta))
        return sum(count * math.log(share) if share > 0 else -math.inf for count, share in cells if count)

    low, high = max(0.0, -delta), (1 - delta) / 2
    for _ in range(300):
        first, second = low + (high - low) / 3, high - (high - low) / 3
        low, high = (first, high) if likelihood(first) < likelihood(second) else (low, second)
    q = (low + high) / 2
    return (gained - lost - pairs * delta) / math.sqrt(pairs * (2 * q + delta * (1 - delta)))


class ShareTest(unittest.TestCase):
    def test_a_share_without_a_failure_has_the_closed_form(self) -> None:
        found = clopper_pearson(0, 673)
        self.assertEqual(0.0, found.low)
        self.assertAlmostEqual(1 - 0.025 ** (1 / 673), found.high, places=12)
        self.assertAlmostEqual(0.025 ** (1 / 673), clopper_pearson(673, 673).low, places=12)

    def test_each_bound_leaves_one_fortieth_in_its_tail(self) -> None:
        for successes, trials in ((1, 10), (13, 21), (234, 673)):
            with self.subTest(successes=successes, trials=trials):
                found = clopper_pearson(successes, trials)
                self.assertAlmostEqual(0.025, fraction_tail(successes, trials, Fraction(found.low)), places=9)
                self.assertAlmostEqual(0.025, 1 - fraction_tail(successes + 1, trials, Fraction(found.high)), places=9)

    def test_an_impossible_share_is_refused(self) -> None:
        for successes, trials in ((-1, 3), (4, 3), (0, 0)):
            with self.subTest(successes=successes), self.assertRaises(ValueError):
                clopper_pearson(successes, trials)


class PairedTest(unittest.TestCase):
    def test_mcnemar_reads_only_the_pairs_that_differ(self) -> None:
        self.assertEqual(1 / 128, mcnemar(7, 0, Tail.GREATER))
        self.assertEqual(2 / 128, mcnemar(7, 0, Tail.DIFFERENT))
        self.assertEqual(1.0, mcnemar(0, 7, Tail.GREATER))
        self.assertEqual(1.0, mcnemar(0, 0, Tail.DIFFERENT))
        self.assertEqual(1.0, mcnemar(3, 3, Tail.DIFFERENT))

    def test_the_bounds_of_the_difference_solve_the_score_equation(self) -> None:
        for gained, lost, pairs in ((7, 0, 21), (12, 2, 50), (5, 5, 40), (1, 9, 30), (439, 0, 673)):
            with self.subTest(gained=gained, lost=lost, pairs=pairs):
                found = paired_difference(gained, lost, pairs)
                self.assertAlmostEqual(Z, slow_score(gained, lost, pairs, found.low), places=5)
                self.assertAlmostEqual(-Z, slow_score(gained, lost, pairs, found.high), places=5)

    def test_the_difference_turns_with_the_arms(self) -> None:
        forward, back = paired_difference(7, 2, 21), paired_difference(2, 7, 21)
        self.assertAlmostEqual(forward.low, -back.high, places=9)
        self.assertAlmostEqual(forward.high, -back.low, places=9)


class MedianTest(unittest.TestCase):
    def test_the_range_takes_the_ranks_of_the_binomial_table(self) -> None:
        # For 21 values, at most 5 below the median has probability 0.0133, and at most 6 has 0.0392.
        self.assertEqual(Interval(6, 16), median_interval(range(1, 22)))
        self.assertEqual(Interval(1, 6), median_interval(range(1, 7)))
        self.assertEqual(TooFew(5), median_interval(range(5)))
        self.assertEqual((2, 2.5), (median([3, 1, 2]), median([4, 1, 2, 3])))


class HolmTest(unittest.TestCase):
    def test_the_smallest_value_pays_for_all_and_the_order_holds(self) -> None:
        self.assertEqual({"a": 0.03, "c": 0.06, "b": 0.06}, holm({"a": 0.01, "b": 0.04, "c": 0.03}))
        self.assertEqual({"only": 0.02}, holm({"only": 0.02}))


if __name__ == "__main__":
    unittest.main()
