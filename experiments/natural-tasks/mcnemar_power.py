#!/usr/bin/env -S uv run --locked --script
# /// script
# requires-python = ">=3.12,<3.14"
# dependencies = []
# [tool.uv]
# no-build = true
# [[tool.uv.index]]
# name = "pypi"
# url = "https://pypi.org/simple"
# default = true
# ///
"""Power of an exact two-sided McNemar test, for independent task pairs.

This is a design calculation, not evaluation evidence. It uses the exact
conditional rejection region at alpha 1/20, then sums over the random number
of discordant pairs. Probabilities are evaluated with floating-point
arithmetic; the test's critical regions use exact integer arithmetic.
"""

from __future__ import annotations

import json
import math
import sys
from dataclasses import dataclass


@dataclass(frozen=True, slots=True)
class Scenario:
    discordance: float
    gain: float


def binomial_probabilities(n: int, probability: float) -> tuple[float, ...]:
    """Build a normalized binomial mass function around its mode."""
    if n < 0 or not 0 <= probability <= 1:
        raise ValueError("Binomial parameters outside their mathematical domain")
    if probability in (0.0, 1.0):
        selected = n if probability == 1.0 else 0
        return tuple(float(k == selected) for k in range(n + 1))
    mode = min(n, int((n + 1) * probability))
    values = [0.0] * (n + 1)
    values[mode] = 1.0
    odds = probability / (1 - probability)
    for k in range(mode, n):
        values[k + 1] = values[k] * (n - k) * odds / (k + 1)
    for k in range(mode, 0, -1):
        values[k - 1] = values[k] * k / ((n - k + 1) * odds)
    total = math.fsum(values)
    return tuple(value / total for value in values)


def critical_low(discordant_pairs: int) -> int:
    """Largest k with 2 * P(Binomial(m, .5) <= k) <= .05, else -1."""
    denominator = 1 << discordant_pairs
    cumulative = 0
    coefficient = 1
    last = -1
    for k in range(discordant_pairs // 2 + 1):
        cumulative += coefficient
        if 40 * cumulative > denominator:
            break
        last = k
        coefficient = coefficient * (discordant_pairs - k) // (k + 1)
    return last


def conditional_power(scenario: Scenario, m: int, low: int) -> float:
    if low < 0:
        return 0.0
    p = (scenario.discordance + scenario.gain) / (2 * scenario.discordance)
    masses = binomial_probabilities(m, p)
    return math.fsum(masses[: low + 1]) + math.fsum(masses[m - low :])


def table(max_n: int = 1800) -> dict[str, object]:
    critical = tuple(critical_low(m) for m in range(max_n + 1))
    selected_n = (12, 24, 48, 60, 80, 100, 120, 160, 200, 240, 250, 300, 330, 400)
    rows: list[dict[str, object]] = []
    for q in (0.2, 0.3, 0.4):
        scenarios = tuple(Scenario(q, gain) for gain in (0.05, 0.10, 0.15))
        conditional = tuple(
            tuple(conditional_power(s, m, critical[m]) for m in range(max_n + 1))
            for s in scenarios
        )
        powers: list[list[float]] = [[0.0] for _ in scenarios]
        for n in range(1, max_n + 1):
            masses = binomial_probabilities(n, q)
            for scenario_power, rejection_probabilities in zip(powers, conditional, strict=True):
                scenario_power.append(math.fsum(
                    mass * rejection
                    for mass, rejection in zip(masses, rejection_probabilities[: n + 1], strict=True)
                ))
        for scenario, values in zip(scenarios, powers, strict=True):
            n80 = next((n for n, p in enumerate(values) if p >= 0.8), None)
            n90 = next((n for n, p in enumerate(values) if p >= 0.9), None)
            rows.append({
                "discordance": scenario.discordance,
                "gain": scenario.gain,
                "kast_only_probability": (scenario.discordance + scenario.gain) / 2,
                "baseline_only_probability": (scenario.discordance - scenario.gain) / 2,
                "minimum_n_80_percent_power": n80,
                "power_at_n80": values[n80] if n80 is not None else None,
                "power_at_n80_minus_one": values[n80 - 1] if n80 is not None else None,
                "minimum_n_90_percent_power": n90,
                "power_at_n90": values[n90] if n90 is not None else None,
                "selected_sample_sizes": {str(n): values[n] for n in selected_n if n <= max_n},
            })
    return {
        "schema": 1,
        "alpha": 0.05,
        "test": "Exact two-sided conditional McNemar, central binomial p-value",
        "power_calculation": "Unconditional enumeration over M ~ Binomial(N, q)",
        "unit": "One independent task pair, one fresh run per arm",
        "assumptions": [
            "Tasks are sampled from a declared population with common marginal pair probabilities.",
            "No cluster dependence, repeated tasks, post-hoc exclusions, or interim significance looks.",
            "Both tails count as rejection; a positive observed effect is also required for a benefit claim.",
            "The alternative gain is tested against zero, not against that gain as a minimum bound.",
            "These numbers are planning scenarios, not measurements of Kast's effect or discordance."
        ],
        "search_limit_n": max_n,
        "rows": rows,
    }


def main(arguments: list[str]) -> int:
    if arguments in (["--help"], ["-h"]):
        print("usage: mcnemar_power.py\nPrint the predeclared nine-scenario power table as JSON.")
        return 0
    if arguments:
        print(json.dumps({"type": "INVALID_ARGUMENTS"}), file=sys.stderr)
        return 2
    print(json.dumps(table(), indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
