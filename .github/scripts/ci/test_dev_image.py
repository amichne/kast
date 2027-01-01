"""Check the committed image context, provider wiring and promotion gate."""

import fnmatch
import hashlib
import json
import os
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


DOCKER = r"""#!/usr/bin/env bash
set -eu
echo "$3" >> "$HOME/calls"
if (( $(grep -cFx "$3" "$HOME/calls") <= FALSE_404 )); then echo "ERROR: not found" >&2; exit 1; fi
if [[ $3 == inspect ]]; then printf manifest; fi
"""


class DevelopmentImageTest(unittest.TestCase):
    def promote(self, false_answers: int) -> tuple[subprocess.CompletedProcess[str], list[str]]:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for name, body in (("docker", DOCKER), ("sleep", "#!/bin/sh\n")):
                (root / name).write_text(body)
                (root / name).chmod(0o755)
            image = "ghcr.io/amichne/kast-dev@sha256:" + hashlib.sha256(b"manifest").hexdigest()
            result = subprocess.run(
                [IMAGE, "promote"], cwd=ROOT, text=True, capture_output=True, check=False,
                env={"HOME": temporary, "PATH": f"{root}:{os.environ['PATH']}", "DEV_IMAGE": image, "FALSE_404": str(false_answers)},
            )
            return result, (root / "calls").read_text().split()

    def test_a_false_404_does_not_stop_a_promotion(self) -> None:
        result, calls = self.promote(2)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls, ["create"] * 3 + ["inspect"] * 3)

    def test_an_image_that_stays_absent_is_not_promoted(self) -> None:
        result, calls = self.promote(99)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(calls, ["create"] * 4)

    def test_the_tools_prepare_each_python_project_that_the_checkout_holds(self) -> None:
        # A session can use these tools on an older commit. The tools then skip an absent project by name.
        text = (ROOT / "config/cloud-session/kast-cloud-tools").read_text()
        named = re.search(r"for project in ([^;]+); do\n    if \[\[ -f \$project/uv\.lock \]\]", text)
        assert named is not None
        self.assertEqual([], [name for name in named[1].split() if not (ROOT / name / "uv.lock").is_file()])
        self.assertIn("PYTHON_PROJECT_ABSENT", text)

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
