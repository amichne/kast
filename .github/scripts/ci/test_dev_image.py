"""Check the committed image context, provider wiring and promotion gate."""

import fnmatch
import json
import re
import shutil
import subprocess
import tempfile
import tomllib
import unittest
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[3]
IMAGE = ROOT / "config/cloud-session/image"
WORKFLOW = yaml.safe_load((ROOT / ".github/workflows/dev-image.yml").read_text())


class DevelopmentImageTest(unittest.TestCase):
    def test_invalidation_and_context(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for path in ("config/cloud-seed/settings.sh", "config/cloud-session/environment",
                         "config/cloud-session/access", "mise.toml", "mise.lock", ".python-version"):
                (root / path).parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(ROOT / path, root / path)

            def git(*args: str) -> None:
                subprocess.run(["git", "-c", "user.name=Test", "-c", "user.email=test@example.org", *args],
                               cwd=root, check=True)

            def commit_key() -> str:
                git("add", ".")
                git("commit", "-qm", "input")
                return subprocess.check_output([IMAGE, "key"], cwd=root, text=True).strip()

            git("init", "-q")
            original = commit_key()
            for name in ("Main.kt", "README.md", ".env", "build.gradle.kts"):
                (root / name).write_text("outside image")
                self.assertEqual(commit_key(), original)
            paths = WORKFLOW[True]["push"]["paths"]
            previous = original
            for name in ("mise.toml", "mise.lock", ".python-version", "config/cloud-session/environment",
                         "config/cloud-session/access", "config/cloud-session/Dockerfile",
                         "config/cloud-session/kast-cloud-tools", ".github/tools/mintlify/package-lock.json"):
                self.assertTrue(any(fnmatch.fnmatch(name, pattern) for pattern in paths), name)
                (root / name).parent.mkdir(parents=True, exist_ok=True)
                (root / name).write_text("changed")
                current = commit_key()
                self.assertNotEqual(current, previous, name)
                previous = current

    def test_codespaces_uses_the_same_adapter_and_verified_image(self) -> None:
        container = json.loads((ROOT / ".devcontainer/devcontainer.json").read_text())
        self.assertEqual(container["image"], "ghcr.io/amichne/kast-dev:latest")
        self.assertEqual(container["postCreateCommand"], ".agents/setup")
        self.assertEqual(container["postStartCommand"], ".agents/resume && config/cloud-session/access resume")
        self.assertEqual(container["remoteUser"], "ubuntu")
        self.assertNotIn("forwardPorts", container)

    def test_development_settings_do_not_enter_the_product_configuration(self) -> None:
        # Kast rejects every unknown KAST_ environment key, even for index import.
        allowed = {"KAST_WORKSPACE_PREPARATION_WAIT"}
        container = json.loads((ROOT / ".devcontainer/devcontainer.json").read_text())
        sources = [*container["containerEnv"], *(ROOT / "config/cloud-session/Dockerfile").read_text().splitlines()]
        task = tomllib.loads((ROOT / "config/ci/tasks/cloud-session.toml").read_text())["cloud-session:verify"]
        sources.extend(task["run"].splitlines())
        for line in sources:
            for key in re.findall(r"\bKAST_[A-Z_]+\b", line):
                self.assertIn(key, allowed)

    def test_promotion_requires_the_same_digest_and_offline_contract(self) -> None:
        jobs = WORKFLOW["jobs"]
        self.assertEqual(set(jobs["promote"]["needs"]), {"candidate", "verify"})
        self.assertEqual(jobs["promote"]["if"], "github.ref == 'refs/heads/main'")
        for job, task in (("verify", "cloud-session:verify"), ("promote", "dev-image:promote")):
            step, = (step for step in jobs[job]["steps"] if step.get("run") == f"mise run {task}")
            self.assertEqual(step["env"]["DEV_IMAGE"], "${{ needs.candidate.outputs.image }}")
        tasks = tomllib.loads((ROOT / "config/ci/tasks/cloud-session.toml").read_text())
        self.assertIn("cloud-session:verify", tasks)
