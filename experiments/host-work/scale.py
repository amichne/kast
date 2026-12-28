"""Turn counted work into one number, the reference step, that no machine and no clock can change.

scale.json gives each native operation a fixed price in steps. The price does not follow later speed changes: a
faster operation keeps its price, and the time for one step falls. So `steps` answers "how much work", and the
time for one step answers "how fast is this machine or this build".
"""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path

from decoding import as_list, as_object, closed_object, decode, field, positive, text
from receipts import Work


@dataclass(frozen=True, slots=True)
class Scale:
    version: int
    prices: Mapping[str, int]
    # Operations that hold other work which no counter sees. A count says nothing about their cost.
    uncounted: Mapping[str, str]


@dataclass(frozen=True, slots=True)
class Reading:
    steps: int
    counted_nanos: int
    uncounted_nanos: int
    unpriced: frozenset[str]

    @property
    def nanos_per_step(self) -> float:
        return self.counted_nanos / self.steps if self.steps else 0.0

    @property
    def counted_percent(self) -> int:
        total = self.counted_nanos + self.uncounted_nanos
        return round(100 * self.counted_nanos / total) if total else 0


def load_scale(path: Path) -> Scale:
    location = path.name
    root = closed_object(decode(path.read_text(), location), frozenset({"schemaVersion", "version", "unit", "prices", "uncounted"}), location)
    text(root, "unit", location)
    prices = as_object(field(root, "prices", location), f"{location}.prices")
    uncounted: dict[str, str] = {}
    for index, value in enumerate(as_list(field(root, "uncounted", location), f"{location}.uncounted")):
        row = closed_object(value, frozenset({"operation", "reason"}), f"{location}.uncounted[{index}]")
        uncounted[text(row, "operation", location)] = text(row, "reason", location)
    return Scale(
        version=positive(root, "version", location),
        prices={name: positive(prices, name, f"{location}.prices") for name in prices},
        uncounted=uncounted,
    )


def read_work(scale: Scale, work: Work, operations: frozenset[str]) -> Reading:
    """Price the work of `operations`, the operations that every compared build can count."""
    priced = {name: count for name, count in work.operations.items() if name in scale.prices and name in operations}
    counted = sum(count.own_nanos for count in priced.values())
    return Reading(
        steps=sum(scale.prices[name] * count.entered for name, count in priced.items()),
        counted_nanos=counted,
        uncounted_nanos=max(0, work.read_nanos - counted),
        unpriced=frozenset(work.operations) - scale.prices.keys() - scale.uncounted.keys(),
    )
