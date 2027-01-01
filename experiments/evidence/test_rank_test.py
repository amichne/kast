from __future__ import annotations

import itertools
import unittest
from fractions import Fraction

from rank_test import Group, RatioRange, TooFewPairs, chance, judge_claim, ratio_range


class ChanceTest(unittest.TestCase):
    def test_it_is_the_share_of_all_orders_that_have_at_least_these_wins(self) -> None:
        """The oracle deals the same times to the two arms in each possible way, inside each group."""
        groups = [Group((1.0, 4.0), (2.0, 3.0, 5.0)), Group((6.0, 7.0), (8.0, 1.0))]

        def wins(found: tuple[tuple[tuple[float, ...], tuple[float, ...]], ...]) -> int:
            return sum(low < high for candidate, control in found for low in candidate for high in control)

        def deals(group: Group) -> list[tuple[tuple[float, ...], tuple[float, ...]]]:
            every = (*group.candidate, *group.control)
            return [
                (tuple(every[at] for at in chosen), tuple(every[at] for at in range(len(every)) if at not in chosen))
                for chosen in itertools.combinations(range(len(every)), len(group.candidate))
            ]

        seen = wins(tuple((tuple(group.candidate), tuple(group.control)) for group in groups))
        every = [wins(found) for found in itertools.product(*map(deals, groups))]
        self.assertEqual(Fraction(sum(count >= seen for count in every), len(every)), chance(groups))

    def test_known_values(self) -> None:
        cases: dict[str, tuple[list[Group], Fraction]] = {
            "each candidate below each control": ([Group((1, 2, 3), (4, 5, 6))], Fraction(1, 20)),
            "each candidate above each control": ([Group((4, 5, 6), (1, 2, 3))], Fraction(1)),
            "two groups multiply": ([Group((1, 2, 3), (4, 5, 6)), Group((11, 12, 13), (14, 15, 16))], Fraction(1, 400)),
            "equal times are no wins": ([Group((1, 1), (1, 1))], Fraction(1)),
            "a group with one arm says nothing": ([Group((1, 2, 3), (4, 5, 6)), Group((1, 2), ())], Fraction(1, 20)),
            "no group": ([], Fraction(1)),
        }
        for name, (groups, expected) in cases.items():
            with self.subTest(name):
                self.assertEqual(expected, chance(groups))

    def test_a_difference_between_groups_does_not_count(self) -> None:
        self.assertEqual(Fraction(1), chance([Group((1, 2, 3), ()), Group((), (100, 101, 102))]))

    def test_a_median_that_is_lower_only_because_of_the_machines_is_no_gain(self) -> None:
        """In `edit`, the candidate is slower on both kinds of machine, but more of its trials ran on the fast one."""
        base = [Group(tuple(range(60, 68)), tuple(range(100, 108)))]
        edit = [Group((70, 71, 72, 73, 74, 75, 76), (60,)), Group((130,), (100, 101, 102, 103, 104, 105, 106))]
        finding = judge_claim({"base": base, "edit": edit}, Fraction(1, 160))
        low, high = finding.medians["edit"]
        self.assertLess(low, high)
        self.assertLessEqual(finding.chance, Fraction(1, 160))
        self.assertEqual(("edit is not lower in most pairs on machines of one kind",), finding.objections)


class RatioRangeTest(unittest.TestCase):
    def test_it_ends_where_the_test_starts_to_exclude_a_ratio(self) -> None:
        candidate, control = (51.0, 60.0, 66.0, 70.0, 83.0, 91.0), (97.0, 103.0, 110.0, 121.0, 140.0, 155.0)
        found = ratio_range([Group(candidate, control), Group((40.0, 52.0), (90.0, 131.0))])
        assert isinstance(found, RatioRange)

        def excluded(ratio: float) -> bool:
            """The same test, after the ratio is removed from the candidate."""
            groups = [(candidate, control), ((40.0, 52.0), (90.0, 131.0))]
            lower = chance([Group([time / ratio for time in low], high) for low, high in groups])
            higher = chance([Group(high, [time / ratio for time in low]) for low, high in groups])
            return min(lower, higher) <= Fraction(1, 40)

        self.assertTrue(excluded(found.low * 0.999) and excluded(found.high * 1.001))
        self.assertFalse(excluded(found.low * 1.001) or excluded(found.high * 0.999))

    def test_three_against_three_exclude_no_ratio(self) -> None:
        self.assertEqual(TooFewPairs(9), ratio_range([Group((1, 2, 3), (4, 5, 6))]))


if __name__ == "__main__":
    unittest.main()
