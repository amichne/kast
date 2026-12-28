"""Run the cloud session setup against stub steps, and require a truthful state for each step."""

from __future__ import annotations

import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SETUP = ROOT / "config/cloud-session/setup"
TOOLS = ROOT / "config/cloud-session/kast-cloud-tools"


class CloudSessionSetupTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.home: Path = Path(temporary.name).resolve() / "home"
        self.checkout: Path = self.home / "kast"
        self.calls: Path = self.home / "calls"
        self.link: Path = self.home / "link"
        self.bin: Path = self.home / "bin"
        self.bin.mkdir(parents=True)
        self.script: Path = self.checkout / "config/cloud-session/setup"
        self.script.parent.mkdir(parents=True)
        shutil.copy2(SETUP, self.script)

    def run_setup(self, *failing: str) -> subprocess.CompletedProcess[str]:
        stubs = {
            self.checkout / "config/cloud-seed/kast-cloud-seed": "seed",
            self.checkout / "config/cloud-session/kast-cloud-tools": "tools",
            self.home / ".local/bin/kast": "kast",
            self.bin / "mise": "mise",
        }
        for path, name in stubs.items():
            path.parent.mkdir(parents=True, exist_ok=True)
            rejected = " | ".join(f'"{call}"' for call in failing) or '"no call fails"'
            path.write_text(
                f'#!/bin/bash\necho "{name} $*" >> "{self.calls}"\ncase "{name} $1" in {rejected}) exit 7 ;; esac\n'
            )
            path.chmod(0o755)
        self.calls.write_text("")
        return subprocess.run(
            ["bash", self.script],
            cwd=self.home,
            env={
                "HOME": str(self.home),
                "PATH": f"{self.bin}:{os.environ['PATH']}",
                "CLOUD_SESSION_KAST_LINK": str(self.link),
            },
            text=True,
            capture_output=True,
            check=False,
        )

    def test_every_step_runs_in_order(self) -> None:
        result = self.run_setup()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("tools=passed restore=passed gradle=passed upgrade=passed index=passed stop=passed", result.stdout)
        self.assertEqual(
            self.calls.read_text().splitlines(),
            [
                "tools install",
                "seed restore",
                "tools gradle",
                "kast upgrade --channel preview",
                f"kast workspace wait --workspace {self.checkout}",
                f"kast stop --workspace {self.checkout}",
            ],
        )
        subprocess.run([self.link, "status"], check=True)
        self.assertEqual(self.calls.read_text().splitlines()[-1], "kast status")

    def test_a_failed_restore_skips_the_steps_that_need_kast(self) -> None:
        result = self.run_setup("seed restore")
        self.assertEqual(result.returncode, 1)
        self.assertIn("tools=passed restore=failed gradle=skipped upgrade=skipped index=skipped stop=skipped", result.stdout)
        self.assertEqual(self.calls.read_text().splitlines(), ["tools install", "seed restore"])
        self.assertFalse(self.link.exists())

    def test_a_later_failure_is_reported_and_the_host_still_stops(self) -> None:
        for call, name in (
            ("tools gradle", "gradle"),
            ("kast upgrade", "upgrade"),
            ("kast workspace", "index"),
            ("kast stop", "stop"),
            ("tools install", "tools"),
        ):
            with self.subTest(step=name):
                result = self.run_setup(call)
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"{name}=failed", result.stdout)
                self.assertEqual(result.stdout.count("=passed"), 5)
                self.assertIn(f"kast stop --workspace {self.checkout}", self.calls.read_text())


class SeedGradleHomeTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="kast gradle ")
        self.addCleanup(temporary.cleanup)
        self.home: Path = Path(temporary.name).resolve()
        self.seed: Path = self.home / ".local/share/kast-workspaces/shared/gradle"
        self.gradle: Path = self.home / ".gradle"

    def link(self) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", TOOLS, "gradle"],
            env={"HOME": str(self.home), "PATH": os.environ["PATH"]},
            text=True,
            capture_output=True,
            check=False,
        )

    def restore_seed(self) -> None:
        (self.seed / "caches").mkdir(parents=True)
        (self.seed / "gradle.properties").write_text("systemProp.javax.net.ssl.trustStore=/cacerts\n")

    def test_the_default_gradle_home_is_the_seed_with_the_properties_of_both(self) -> None:
        self.restore_seed()
        (self.gradle / "native").mkdir(parents=True)
        (self.gradle / "gradle.properties").write_text("org.gradle.java.home=/jdk\n")
        for _ in range(2):
            result = self.link()
            self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.gradle.resolve(), self.seed)
        self.assertEqual(
            (self.gradle / "gradle.properties").read_text(),
            "systemProp.javax.net.ssl.trustStore=/cacerts\norg.gradle.java.home=/jdk\n",
        )

    def test_a_gradle_home_in_use_is_left_as_it_is(self) -> None:
        self.restore_seed()
        kept = self.gradle / "wrapper/dists"
        kept.mkdir(parents=True)
        (self.gradle / "native").mkdir()
        result = self.link()
        self.assertEqual(result.returncode, 1)
        self.assertIn("GRADLE_HOME_IN_USE", result.stderr)
        self.assertTrue(kept.is_dir())
        self.assertTrue((self.gradle / "native").is_dir())

    def test_no_link_points_at_a_seed_that_was_not_restored(self) -> None:
        result = self.link()
        self.assertEqual(result.returncode, 1)
        self.assertIn("SEED_GRADLE_MISSING", result.stderr)
        self.assertFalse(self.gradle.exists())


if __name__ == "__main__":
    unittest.main()
