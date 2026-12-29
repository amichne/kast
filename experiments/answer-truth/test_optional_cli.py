"""Checks for the voluntary CLI comparison, independent of any running Kast workspace."""

import hashlib
import json
import os
import shlex
import shutil
import subprocess
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import ci_routes as routes
import optional_cli
import review_session
from name_frequency import Arm


class OptionalCliTest(unittest.TestCase):
    def test_same_problem_no_supplied_reports_and_no_recipe_hint(self):
        original = routes.lookup("routes-01")
        optional = routes.lookup("choice-01")
        self.assertEqual(original.roots, optional.roots)
        task = routes.instructions(original, Arm.SOURCE)
        self.assertEqual(task, routes.instructions(optional, Arm.SOURCE))
        kast = routes.instructions(optional, Arm.KAST)
        self.assertTrue(kast.startswith(task))
        self.assertNotIn("evidence/F01", kast)
        intro, skill = kast[len(task):].split("---\nname: kast\n")
        self.assertNotIn("walk --", intro)
        self.assertIn("You can use it or not", intro)
        self.assertIn("Find Kotlin and Java", skill)
        for arm in Arm:
            self.assertNotEqual(routes.fingerprint(original, arm), routes.fingerprint(optional, arm))

    def test_only_read_only_navigation_on_source_paths_can_leave_the_shell(self):
        for command in ("--help", "--version", "walk --help", "find Name --fields ref",
                        "walk --name emit --file ./src/A.kt --line 5 --relation callers --depth 4 --json",
                        "--json callers --ref exact:v5:AAA --accepted-completeness=partial",
                        "uses --file=/work/src/main/A.kt --offset 1 --relation-in .",
                        "callees --name 'a suspend call' --file src/A.kt --line 1"):
            self.assertTrue(optional_cli.allowed(shlex.split(command)), command)
        for command in ("", "agent install", "config set", "stop", "--json edit", "recipe walk", "check @x",
                        "find --workspace foo", "find --workspace=/tmp", "find @other", "find --in ../x",
                        "find --in src/../../other", "find --relation-in=/etc", "callers --file /etc/passwd",
                        "walk --file=/work/src/../.git/config", "walk --file=/workspace/work/Main.kt",
                        "walk --file .git/config", "find --fields @ref", "find --jvm-option=bad",
                        "find --in .git", "find --relation-in .gradle", "find --file --help"):
            self.assertFalse(optional_cli.allowed(shlex.split(command)), command)
        for value in ([None], {}, ["walk", "one\ntwo"], ["find", "a\x00b"]):
            self.assertFalse(optional_cli.allowed(value))

    @unittest.skipUnless(shutil.which("bwrap") and shutil.which("rg"), "Needs the private Linux shell")
    def test_real_shell_forwards_only_the_allowed_command_and_charges_once(self):
        with TemporaryDirectory() as tmp:
            base = Path(tmp)
            project = base / "repo"
            (project / "src").mkdir(parents=True)
            (project / "src/A.kt").write_text("fun help() {}")
            (project / "private").write_text("must not be mounted")
            fake = base / "kast"
            fake.write_text('#!/bin/sh\ntest -f private || exit 1\necho "$@"\necho "partial" >&2\nexit 10\n')
            fake.chmod(0o700)
            env = {**os.environ, "PATH": f"{base}:{os.environ['PATH']}"}
            for arm in ("source", "kast"):
                episode = base / "choice-01" / arm
                episode.mkdir(parents=True)
                review_session.isolate(episode, project / "src", ".")
                launcher = review_session.launcher(episode)
                if arm == "source":
                    subprocess.run([launcher], input="! command -v kast && test ! -e /opt/kast",
                                   text=True, env=env, check=True)
                    continue
                skill = base / "skill"
                skill.mkdir()
                (skill / "SKILL.md").write_bytes(optional_cli.PROMPT.read_bytes())
                recipe = skill / "recipes.md"
                recipe.write_bytes(b"fixture")
                references = {"recipes.md": hashlib.sha256(b"fixture").hexdigest()}
                with patch.dict(os.environ, PATH=env["PATH"], UNRELATED="private",
                                KAST_GRADLE_IMPORT_VARIABLES="GRADLE_RO_DEP_CACHE"), \
                        patch.object(optional_cli, "REFERENCES", references):
                    optional_cli.enable(episode, skill)
                recipe.write_bytes(b"changed checkout")
                self.assertNotIn("UNRELATED", (episode / "navigation-env.json").read_text())
                self.assertEqual("GRADLE_RO_DEP_CACHE",
                                 json.loads((episode / "navigation-env.json").read_text())["KAST_GRADLE_IMPORT_VARIABLES"])
                script = """set -e
test -r /opt/kast/recipes.md && test ! -w /opt/kast/recipes.md
grep -q '^fixture$' /opt/kast/recipes.md
test ! -e private && test ! -e evidence
kast stop || test "$?" = 2
kast walk --file=/work/src/A.kt --offset 4 --relation callers --depth 4 || test "$?" = 10
echo plan > impact.txt
"""
                result = subprocess.run([launcher], input=script, capture_output=True, text=True, check=True)
                self.assertNotIn("stop\npartial", result.stdout)
                self.assertIn("walk --file=src/A.kt --offset 4 --relation callers --depth 4\npartial", result.stdout)
                subprocess.run([launcher, "--submit"], env=env, capture_output=True, check=True)
                work = review_session.work(episode, 0)
                self.assertEqual(work.total_ms, work.session_ms)
                calls = optional_cli.audit(episode)
                self.assertEqual(["denied", "partial"], [row["kind"] for row in calls])
                self.assertEqual([2, 10], [row["exit"] for row in calls])
                log = episode / "navigation.jsonl"
                payload = json.loads(log.read_text().splitlines()[1])
                log.write_text(json.dumps({**payload, "start_ns": 0}) + "\n")
                with self.assertRaises(ValueError):
                    optional_cli.audit(episode)
