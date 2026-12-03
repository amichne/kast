#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.12"
# dependencies = []
# ///
"""Task counts for the repeated-run paired design in protocol.json v2.

A planning helper, not evaluation evidence. It uses the normal approximation
for task-level paired differences, with R runs per arm nested in each task:

    Var(task difference) = between_task_effect_variance + within_task_variance / R

Feed it variance components measured on the disjoint pilot. Confirm the chosen
N by resampling pilot tasks before freezing; the approximation is optimistic
for small N and for skewed or bimodal task mixtures.

Two calculations, both per model:
  guardrail  Non-inferiority of verified completion: the lower 95% bound of
             (Kast - source) must exceed -margin. Both models must pass
             (intersection-union test), so no multiplicity adjustment.
  tokens     Superiority of total billed tokens, analysed as the task-level
             difference of mean log tokens; two models share alpha by Holm,
             so the worst case uses alpha / 2.
"""

from __future__ import annotations

import argparse
import json
import math
import sys
from statistics import NormalDist

Z = NormalDist()


def tasks_for(variance: float, detectable: float, alpha_two_sided: float, power: float) -> int:
    if variance <= 0 or detectable <= 0:
        raise ValueError("variance and detectable difference must be positive")
    z = Z.inv_cdf(1 - alpha_two_sided / 2) + Z.inv_cdf(power)
    return math.ceil(z * z * variance / (detectable * detectable))


def main(argv: list[str]) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--runs", type=int, default=3, help="runs per arm per task (R)")
    p.add_argument("--power", type=float, default=0.80)
    p.add_argument("--models", type=int, default=2, help="models analysed separately")
    g = p.add_argument_group("completion guardrail")
    g.add_argument("--effect-var", type=float, required=True,
                   help="between-task variance of the true completion difference")
    g.add_argument("--within-var", type=float, required=True,
                   help="mean over tasks of pK(1-pK) + pB(1-pB), from pilot repeats")
    g.add_argument("--margin", type=float, default=0.15, help="non-inferiority margin (protocol decision D2)")
    g.add_argument("--true-diff", type=float, default=0.0,
                   help="assumed true completion difference (Kast - source)")
    t = p.add_argument_group("token primary")
    t.add_argument("--log-effect-var", type=float, required=True,
                   help="between-task variance of the true mean log-token difference")
    t.add_argument("--log-within-var", type=float, required=True,
                   help="within-task variance of log tokens, summed over both arms")
    t.add_argument("--ratio", type=float, default=0.80,
                   help="token ratio (Kast / source) to detect")
    a = p.parse_args(argv)
    if a.runs < 1 or a.models < 1 or not 0 < a.ratio < 1 or a.margin <= 0:
        print(json.dumps({"type": "INVALID_ARGUMENTS"}), file=sys.stderr)
        return 2

    guard_var = a.effect_var + a.within_var / a.runs
    guard_n = tasks_for(guard_var, a.margin + a.true_diff, 0.05, a.power)
    token_var = a.log_effect_var + a.log_within_var / a.runs
    token_alpha = 0.05 / a.models
    token_n = tasks_for(token_var, abs(math.log(a.ratio)), token_alpha, a.power)
    n = max(guard_n, token_n)
    print(json.dumps({
        "method": "normal approximation, task-level paired differences, R runs nested in task",
        "runs_per_arm": a.runs,
        "guardrail": {"task_difference_variance": round(guard_var, 6), "margin": a.margin,
                      "assumed_true_difference": a.true_diff, "tasks": guard_n},
        "tokens": {"task_difference_variance": round(token_var, 6), "ratio": a.ratio,
                   "alpha_per_model": token_alpha, "tasks": token_n},
        "tasks_required": n,
        "episodes_per_model": 2 * a.runs * n,
        "episodes_all_models": 2 * a.runs * n * a.models,
        "warning": "Planning input only. Confirm by resampling pilot tasks before freezing N.",
    }, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
