#!/usr/bin/env python3
"""Simulate how often a comparison finds a gain of a given size, to choose the number of trials before they run.

  power.py --tools 105 127 --install 18 --gain 0.2 --spread 0.06 --trials 8 --machine 18:1 --machine 14:1.17 ...

`--tools` has the median of a start with the tools installed for each revision, and `--install` the time of the installation.
`--machine WEIGHT:FACTOR` is one kind of machine: how often it occurs, and its time as a factor. `--spread` is the standard
deviation of the logarithm of a time on machines of one kind. The rule and its limit are those of design.json.
"""

from __future__ import annotations

import argparse
import math
import random
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from fractions import Fraction

from rank_test import Group, judge_claim

import trial
from subjects import subject_ids


@dataclass(frozen=True, slots=True)
class Machine:
    weight: float
    factor: float

    @classmethod
    def parse(cls, value: str) -> Machine:
        weight, _, factor = value.partition(":")
        return cls(float(weight), float(factor))


@dataclass(frozen=True, slots=True)
class Setting:
    tools: Sequence[float]
    install: float
    gain: float
    spread: float
    machines: Sequence[Machine]


def draw(setting: Setting, seconds: float, trials: int, dice: random.Random) -> list[tuple[int, float]]:
    """The kind of machine and the time of each trial."""
    kinds = dice.choices(range(len(setting.machines)), [item.weight for item in setting.machines], k=trials)
    return [(kind, seconds * setting.machines[kind].factor * math.exp(dice.gauss(0, setting.spread))) for kind in kinds]


def found(setting: Setting, trials: int, limit: Fraction, dice: random.Random) -> bool:
    """Whether one simulated measurement shows the gain against both controls."""
    controls: Mapping[bool, dict[str, list[Group]]] = {True: {}, False: {}}
    for row, seconds in enumerate(setting.tools):
        candidate = draw(setting, seconds * (1 - setting.gain), trials, dice)
        control = draw(setting, seconds, trials, dice)
        for installed, rows in controls.items():
            extra = 0 if installed else setting.install
            rows[str(row)] = [
                Group([time for at, time in candidate if at == kind], [time + extra for at, time in control if at == kind])
                for kind in range(len(setting.machines))
            ]
    return not any(judge_claim(rows, limit).objections for rows in controls.values())


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--tools", type=float, nargs="+", required=True)
    parser.add_argument("--install", type=float, required=True)
    parser.add_argument("--gain", type=float, required=True)
    parser.add_argument("--spread", type=float, required=True)
    parser.add_argument("--machine", type=Machine.parse, action="append", required=True)
    parser.add_argument("--trials", type=int, required=True)
    parser.add_argument("--rounds", type=int, default=2000)
    parser.add_argument("--seed", type=int, default=1)
    arguments = parser.parse_args()
    design = trial.load_design()
    limit = design.claim_limit(len(subject_ids()))
    setting = Setting(arguments.tools, arguments.install, arguments.gain, arguments.spread, arguments.machine)
    dice = random.Random(arguments.seed)
    count = sum(found(setting, arguments.trials, limit, dice) for _ in range(arguments.rounds))
    print(f"found in {count / arguments.rounds:.1%} of {arguments.rounds} simulated measurements, limit p = {float(limit):.2g}")


if __name__ == "__main__":
    main()
