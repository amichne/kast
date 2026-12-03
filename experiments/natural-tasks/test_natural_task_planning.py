"""Check the natural-task planning numbers against values derived independently of the helpers."""

from __future__ import annotations

import contextlib
import io
import json
import math
import unittest
from pathlib import Path

import cluster_plan

ROOT = Path(__file__).resolve().parent


def _log_pmf(k: int, n: int, p: float) -> float:
    return (math.lgamma(n + 1) - math.lgamma(k + 1) - math.lgamma(n - k + 1)
            + k * math.log(p) + (n - k) * math.log(1 - p))


def _critical_low(m: int) -> int:
    """Largest k with 2 * P(Binomial(m, 1/2) <= k) <= 0.05, else -1, summed in log space."""
    total, last = 0.0, -1
    for k in range(m // 2 + 1):
        total += math.exp(_log_pmf(k, m, 0.5))
        if 2 * total > 0.05 + 1e-15:
            break
        last = k
    return last


def _mcnemar_power(n: int, discordance: float, gain: float) -> float:
    """Exact two-sided McNemar power, enumerating the discordant count; independent of mcnemar_power.py."""
    kast_share = (discordance + gain) / (2 * discordance)
    power = 0.0
    for m in range(1, n + 1):
        low = _critical_low(m)
        if low < 0:
            continue
        weight = math.exp(_log_pmf(m, n, discordance))
        tails = sum(math.exp(_log_pmf(j, m, kast_share)) for j in range(low + 1))
        tails += sum(math.exp(_log_pmf(j, m, kast_share)) for j in range(m - low, m + 1))
        power += weight * tails
    return power


def _plan(*arguments: str) -> dict[str, object]:
    output = io.StringIO()
    with contextlib.redirect_stdout(output):
        status = cluster_plan.main(list(arguments))
    if status != 0:
        raise AssertionError(f"cluster_plan exited {status}")
    return json.loads(output.getvalue())


class ClusterPlanTests(unittest.TestCase):
    ILLUSTRATIVE = ("--effect-var", "0.04", "--within-var", "0.355",
                    "--log-effect-var", "0.04", "--log-within-var", "0.32")

    def test_three_runs_match_hand_computed_task_counts(self) -> None:
        # Guardrail at the default margin 0.15: (1.959964 + 0.841621)^2 * (0.04 + 0.355 / 3) / 0.15^2 = 55.23, so 56.
        # Tokens at alpha 0.025: (2.241403 + 0.841621)^2 * (0.04 + 0.32 / 3) / ln(0.8)^2 = 28.00, so 28.
        plan = _plan(*self.ILLUSTRATIVE, "--runs", "3")
        self.assertEqual(56, plan["guardrail"]["tasks"])
        self.assertEqual(28, plan["tokens"]["tasks"])
        self.assertEqual(56, plan["tasks_required"])
        self.assertEqual(672, plan["episodes_all_models"])

    def test_one_run_needs_the_most_tasks(self) -> None:
        # 7.848880 * 0.395 / 0.01 = 310.03, so 311.
        self.assertEqual(311, _plan(*self.ILLUSTRATIVE, "--runs", "1", "--margin", "0.10")["tasks_required"])

    def test_a_narrower_margin_needs_more_tasks(self) -> None:
        # 7.848880 * 0.158333 / 0.10^2 = 124.27, so 125.
        self.assertEqual(125, _plan(*self.ILLUSTRATIVE, "--runs", "3", "--margin", "0.10")["tasks_required"])

    def test_a_ratio_that_is_not_a_reduction_is_rejected(self) -> None:
        with contextlib.redirect_stderr(io.StringIO()) as error:
            self.assertEqual(2, cluster_plan.main([*self.ILLUSTRATIVE, "--ratio", "1.2"]))
        self.assertEqual({"type": "INVALID_ARGUMENTS"}, json.loads(error.getvalue()))


class PowerTableTests(unittest.TestCase):
    def test_selected_cells_match_an_independent_recomputation(self) -> None:
        table = json.loads((ROOT / "power-scenarios.json").read_text(encoding="utf-8"))
        rows = {(row["discordance"], row["gain"]): row for row in table["rows"]}
        for discordance, gain, n in ((0.3, 0.1, 250), (0.2, 0.15, 60), (0.4, 0.05, 100), (0.3, 0.15, 120)):
            with self.subTest(discordance=discordance, gain=gain, n=n):
                recorded = rows[(discordance, gain)]["selected_sample_sizes"][str(n)]
                self.assertAlmostEqual(_mcnemar_power(n, discordance, gain), recorded, places=10)


class ProtocolTests(unittest.TestCase):
    def setUp(self) -> None:
        self.protocol = json.loads((ROOT / "protocol.json").read_text(encoding="utf-8"))
        self.candidates = json.loads((ROOT / "candidates.json").read_text(encoding="utf-8"))

    def test_episode_counts_follow_tasks_runs_arms_and_models(self) -> None:
        profiles = {profile["id"]: profile for profile in self.protocol["profiles"]}
        self.assertEqual(8 * 2 * 1, profiles["development_smoke"]["episodes"])
        self.assertEqual(24 * 2 * 3 * 2, profiles["qualification_pilot"]["episodes"])
        self.assertEqual(56 * 2 * 3 * 2, profiles["confirmation"]["illustrative_episodes"])
        for row in self.protocol["statistics"]["sample_size"]["illustrative_results"]:
            with self.subTest(row=row):
                self.assertEqual(row["tasks"] * 2 * row["runs_per_arm"] * 2, row["episodes_both_models"])
        for step in profiles["verification_ladder"]["steps"]:
            with self.subTest(step=step["id"]):
                expected = step["tasks"] * step["arms"] * step["repetitions_per_arm"] * len(step["models"])
                self.assertEqual(expected, step["episodes"])

    def test_planner_defaults_follow_the_settled_decisions(self) -> None:
        decisions = {decision["id"]: decision for decision in self.protocol["decisions"]}
        plan = _plan(*ClusterPlanTests.ILLUSTRATIVE)
        self.assertEqual(decisions["D2"]["decision"], plan["guardrail"]["margin"])
        self.assertTrue(decisions["D3"]["decision"].startswith(f"ratio {plan['tokens']['ratio']:.2f}"))

    def test_selectors_name_every_candidate_exactly_once(self) -> None:
        ids = [candidate["id"] for candidate in self.candidates["candidates"]]
        selected = self.candidates["development_core_ids"] + self.candidates["stress_ids"]
        self.assertEqual(sorted(ids), sorted(selected))
        self.assertEqual(8, len(self.candidates["development_core_ids"]))
        self.assertFalse(self.candidates["admitted"])


if __name__ == "__main__":
    unittest.main()
