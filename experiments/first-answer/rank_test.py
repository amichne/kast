"""An exact one-sided rank test inside groups of trials that ran under equal conditions.

Hosted runners have several processors, and the difference between two of them can be larger than the one between two arms.
So a trial is compared only with the trials of its own group. The test needs no assumption about the shape of the times.
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from fractions import Fraction
from functools import cache


@dataclass(frozen=True, slots=True)
class Group:
    """The times of both arms under equal conditions. A group that has only one of the arms says nothing."""

    candidate: Sequence[float]
    control: Sequence[float]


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


def chance(groups: Sequence[Group]) -> Fraction:
    """How often chance alone gives at least this many pairs in which the candidate is lower. Equal times count against it."""
    wins = sum(low < high for group in groups for low in group.candidate for high in group.control)
    ways: list[int] = [1]
    for group in groups:
        more = orders(len(group.candidate), len(group.control))
        joined = [0] * (len(ways) + len(more) - 1)
        for first, count in enumerate(ways):
            for second, other in enumerate(more):
                joined[first + second] += count * other
        ways = joined
    return Fraction(sum(ways[wins:]), sum(ways))
