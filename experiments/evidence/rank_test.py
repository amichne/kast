"""Decide whether the trials of one arm are faster than those of another, from their order alone.

Hosted runners have several processors, and the difference between two of them can be larger than the one between two arms.
So a trial is compared only with the trials of its own group: one revision, on machines of one kind. The test is exact, and
it needs no assumption about the shape of the times.
"""

from __future__ import annotations

import statistics
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from fractions import Fraction
from functools import cache

_TAIL = Fraction(1, 40)

@dataclass(frozen=True, slots=True)
class Group:
    """The times of both arms under equal conditions. A group that has only one of the arms says nothing."""

    candidate: Sequence[float]
    control: Sequence[float]

    @property
    def wins(self) -> int:
        """The pairs in which the candidate is lower. Equal times count against it."""
        return sum(low < high for low in self.candidate for high in self.control)

    @property
    def pairs(self) -> int:
        return len(self.candidate) * len(self.control)


@cache
def orders(candidates: int, controls: int) -> tuple[int, ...]:
    """At index w: how many orders of the trials have w pairs in which the candidate is the lower one."""
    if candidates == 0 or controls == 0:
        return (1,)
    ways = [0] * (candidates * controls + 1)
    # The highest time belongs to a candidate, which then wins no pair, or to a control, which each candidate beats.
    for wins, count in enumerate(orders(candidates - 1, controls)):
        ways[wins] += count
    for wins, count in enumerate(orders(candidates, controls - 1)):
        ways[wins + candidates] += count
    return tuple(ways)


def _ways(groups: Sequence[Group]) -> list[int]:
    """The same as `orders`, for the pairs of all groups together."""
    ways: list[int] = [1]
    for group in groups:
        more = orders(len(group.candidate), len(group.control))
        joined = [0] * (len(ways) + len(more) - 1)
        for first, count in enumerate(ways):
            for second, other in enumerate(more):
                joined[first + second] += count * other
        ways = joined
    return ways


def chance(groups: Sequence[Group]) -> Fraction:
    """How often chance alone gives at least this many pairs in which the candidate is lower."""
    wins, ways = sum(group.wins for group in groups), _ways(groups)
    return Fraction(sum(ways[wins:]), sum(ways))


@dataclass(frozen=True, slots=True)
class RatioRange:
    """The middle of the time ratios of all pairs, and its exact two-sided 95 percent range."""

    middle: float
    low: float
    high: float


@dataclass(frozen=True, slots=True)
class TooFewPairs:
    """So few pairs share a group that no ratio can be excluded."""

    pairs: int


def ratio_range(groups: Sequence[Group]) -> RatioRange | TooFewPairs:
    """The ratios that the same test does not exclude, if one ratio holds for every time of the candidate."""
    ratios = sorted(low / high for group in groups for low in group.candidate for high in group.control)
    ways = _ways(groups)
    total, below, rank = sum(ways), 0, 0
    while rank < len(ratios) // 2 and Fraction(below + ways[rank], total) <= _TAIL:
        below += ways[rank]
        rank += 1
    return RatioRange(statistics.median(ratios), ratios[rank - 1], ratios[-rank]) if rank else TooFewPairs(len(ratios))


@dataclass(frozen=True, slots=True)
class Finding:
    """What the times show. The claim holds only when `objections` is empty."""

    objections: tuple[str, ...]
    medians: Mapping[str, tuple[float, float]]
    chance: Fraction


def judge_claim(rows: Mapping[str, Sequence[Group]], limit: Fraction) -> Finding:
    """The candidate must be lower in each row, and chance alone must be too rare an explanation of all rows together.

    A median can be lower only because more trials of the candidate ran on a fast processor. So the candidate must also win
    more than half of the pairs of each row, which are inside one group.
    """
    objections: list[str] = []
    medians: dict[str, tuple[float, float]] = {}
    for name, groups in rows.items():
        low = statistics.median(time for group in groups for time in group.candidate)
        high = statistics.median(time for group in groups for time in group.control)
        medians[name] = (low, high)
        if low >= high:
            objections.append(f"the median of {name} is not lower")
        if 2 * sum(group.wins for group in groups) <= sum(group.pairs for group in groups):
            objections.append(f"{name} is not lower in most pairs on machines of one kind")
    alone = chance([group for groups in rows.values() for group in groups])
    if alone > limit:
        objections.append("chance alone gives such an order too often")
    return Finding(tuple(objections), medians, alone)
