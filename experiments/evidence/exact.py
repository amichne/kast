"""Exact statistics for the evidence records, with the standard library only.

Each interval is two-sided at 95 percent. A test and an interval treat the units as a random sample of units like them.

- `clopper_pearson`: the exact interval of a share, from the binomial distribution.
- `mcnemar`: the exact McNemar test. It reads only the pairs in which the two arms differ.
- `paired_difference`: the score interval of Tango (1998) for the difference between two paired shares.
- `sign_test` and `median_interval`: whether paired ratios lie on one side of 1, and the range of their median.
- `holm`: adjusts the p-values of tests that were planned together.
"""

from __future__ import annotations

import math
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum, unique
from typing import assert_never

LEVEL = 0.95
_TAIL = (1 - LEVEL) / 2
_Z = 1.959963984540054  # The 97.5th percentile of the normal distribution.


@unique
class Tail(Enum):
    """What a planned test asks. `GREATER` asks only whether the treatment does better."""

    GREATER = "one-sided"
    DIFFERENT = "two-sided"


@dataclass(frozen=True, slots=True)
class Interval:
    low: float
    high: float


def _at_most(k: int, n: int, p: float) -> float:
    """The probability of at most `k` successes in `n` trials."""
    if p <= 0:
        return 1.0
    if p >= 1:
        return 1.0 if k >= n else 0.0
    logs = (
        math.lgamma(n + 1) - math.lgamma(i + 1) - math.lgamma(n - i + 1) + i * math.log(p) + (n - i) * math.log1p(-p)
        for i in range(k + 1)
    )
    return min(1.0, math.fsum(math.exp(value) for value in logs))


def _root(rises: Callable[[float], bool], low: float, high: float) -> float:
    """The point where `rises` turns from false to true."""
    for _ in range(200):
        middle = (low + high) / 2
        low, high = (low, middle) if rises(middle) else (middle, high)
    return (low + high) / 2


def clopper_pearson(successes: int, trials: int) -> Interval:
    if not 0 <= successes <= trials or trials < 1:
        raise ValueError(f"{successes} of {trials} is not a share")
    low = 0.0 if successes == 0 else _root(lambda p: 1 - _at_most(successes - 1, trials, p) > _TAIL, 0.0, 1.0)
    high = 1.0 if successes == trials else _root(lambda p: _at_most(successes, trials, p) < _TAIL, 0.0, 1.0)
    return Interval(low, high)


def mcnemar(gained: int, lost: int, tail: Tail) -> float:
    n = gained + lost
    if n == 0:
        return 1.0

    def at_least(k: int) -> float:
        return sum(math.comb(n, i) for i in range(k, n + 1)) / 2**n

    match tail:
        case Tail.GREATER:
            return at_least(gained)
        case Tail.DIFFERENT:
            return min(1.0, 2 * at_least(max(gained, lost)))
        case _:
            assert_never(tail)


def sign_test(below: int, above: int) -> float:
    return mcnemar(below, above, Tail.DIFFERENT)


def paired_difference(gained: int, lost: int, pairs: int) -> Interval:
    """The interval of share(treatment) - share(baseline), for `pairs` units."""
    if gained < 0 or lost < 0 or pairs < 1 or gained + lost > pairs:
        raise ValueError(f"{gained} and {lost} do not fit in {pairs} pairs")

    def score(delta: float) -> float:
        # The most likely share of the pairs that only the baseline wins, when the true difference is `delta`.
        a, b = 2 * pairs, -gained - lost + (2 * pairs - gained + lost) * delta
        c = -lost * delta * (1 - delta)
        only_baseline = (math.sqrt(max(0.0, b * b - 4 * a * c)) - b) / (2 * a)
        variance = pairs * (2 * only_baseline + delta * (1 - delta))
        distance = gained - lost - pairs * delta
        if variance <= 1e-12:
            return 0.0 if abs(distance) < 1e-9 else math.copysign(math.inf, distance)
        return distance / math.sqrt(variance)

    estimate = (gained - lost) / pairs
    low = _root(lambda delta: score(delta) < _Z, -1.0, estimate)
    high = _root(lambda delta: score(delta) < -_Z, estimate, 1.0)
    return Interval(low, high)


def median(values: Sequence[float]) -> float:
    ordered = sorted(values)
    half = len(ordered) // 2
    return ordered[half] if len(ordered) % 2 else (ordered[half - 1] + ordered[half]) / 2


@dataclass(frozen=True, slots=True)
class TooFew:
    """Fewer than six values cannot give an exact 95 percent range of a median."""

    values: int


def median_interval(values: Sequence[float]) -> Interval | TooFew:
    ordered, n = sorted(values), len(values)
    ranks = [rank for rank in range(1, n // 2 + 1) if _at_most(rank - 1, n, 0.5) <= _TAIL]
    return Interval(ordered[ranks[-1] - 1], ordered[n - ranks[-1]]) if ranks else TooFew(n)


def holm(p_values: Mapping[str, float]) -> dict[str, float]:
    adjusted: dict[str, float] = {}
    floor = 0.0
    for position, (name, p) in enumerate(sorted(p_values.items(), key=lambda item: item[1])):
        floor = max(floor, min(1.0, p * (len(p_values) - position)))
        adjusted[name] = floor
    return adjusted
