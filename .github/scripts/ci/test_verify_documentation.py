#!/usr/bin/env python3
"""The website checks run on every commit, and the documentation lane also tests the checks."""

import tomllib
import unittest
from pathlib import Path

import yaml
from verify_documentation import KNOWLEDGE, commands

ROOT = Path(__file__).resolve().parents[3]


class DocumentationProofTest(unittest.TestCase):
    def test_installer_examples_keep_their_offline_consumer_without_product_assembly(self):
        self.assertIn(
            ("uv", "run", "--locked", "--project", "packaging", "python", "packaging/tests/test-installer-entrypoint.py"),
            commands(),
        )
        self.assertEqual([], [command for command in commands() if "gradlew" in command[0]])

    def test_the_lane_runs_each_check_and_its_tests(self):
        joined = [" ".join(command) for command in commands()]
        for part in ("pytest", "pyright", "ruff check", "surfaces.py", "ledger.py check", "evidence.py check", "spikes.py check"):
            with self.subTest(part=part):
                self.assertEqual(1, sum(part in command for command in joined))
        self.assertTrue((ROOT / KNOWLEDGE / "uv.lock").is_file())

    def test_no_scope_can_omit_the_claims_the_links_or_the_numbers(self):
        # `Pull request checks` needs the scope job, and no condition can omit the job or the step.
        jobs = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_text())["jobs"]
        self.assertNotIn("if", jobs["scope"])
        self.assertIn("scope", jobs["required"]["needs"])
        steps = [step for step in jobs["scope"]["steps"] if step.get("run") == "mise run ci:knowledge"]
        self.assertEqual([{"name", "run"}], [set(step) for step in steps])
        tasks = tomllib.loads((ROOT / "config/ci/tasks/ci.toml").read_text())
        run = str(tasks["ci:knowledge"]["run"])
        for check in ("surfaces.py", "ledger.py check", "evidence.py check", "spikes.py check"):
            with self.subTest(check=check):
                self.assertIn(check, run)


if __name__ == "__main__":
    unittest.main()
