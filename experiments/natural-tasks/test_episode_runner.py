"""Checks the episode runner's planning, credential projection, checkout, patch, grading and trace summary."""

import argparse
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import episode_runner as runner  # noqa: E402

BASE = "a" * 40


def task(task_id: str, **overrides) -> dict:
    value = {
        "repository": "upstream/project", "workspace_name": "project", "base": BASE, "fix": "b" * 40,
        "prompt": "Fix the frame decoder.", "java_version": 21,
        "hidden": {"hidden/ProbeTest.java": "src/test/java/ProbeTest.java"},
        "hidden_classes": ["org.example.ProbeTest"], "grade_command": ["./gradlew", "test"],
        "test_results_glob": "build/test-results/test/*.xml", "minimum_tests": 2,
    }
    value.update(overrides)
    return value


def run_git(cwd: Path, *arguments: str) -> str:
    return subprocess.run(["git", *arguments], cwd=cwd, check=True, capture_output=True, text=True).stdout.strip()


def commit_all(repository: Path, message: str) -> str:
    run_git(repository, "add", "-A")
    run_git(repository, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", message)
    return run_git(repository, "rev-parse", "HEAD")


class TaskValidationTest(unittest.TestCase):
    def test_device_bound_java_home_is_rejected(self):
        with self.assertRaises(runner.RunnerError) as caught:
            runner.validate_public({**task("t"), "id": "t", "java_home": "/somewhere/jdk"})
        self.assertEqual(caught.exception.failure, runner.Failure.TASK_MALFORMED)
        self.assertEqual(caught.exception.detail["field"], "java_home")

    def test_short_base_is_rejected(self):
        with self.assertRaises(runner.RunnerError) as caught:
            runner.validate_public({**task("t", base="abc123"), "id": "t"})
        self.assertEqual(caught.exception.detail["field"], "base")

    def test_a_trailing_newline_is_not_part_of_a_name(self):
        for field, value in (("id", "t"), ("repository", "upstream/project"), ("workspace_name", "project"), ("base", BASE)):
            with self.subTest(field=field), self.assertRaises(runner.RunnerError) as caught:
                runner.validate_public({**task("t"), "id": "t", field: value + "\n"})
            self.assertEqual(caught.exception.detail["field"], field)

    def test_hidden_target_outside_checkout_is_rejected(self):
        with self.assertRaises(runner.RunnerError) as caught:
            runner.validate_task({**task("t", hidden={"h.java": "../escape.java"}), "id": "t"})
        self.assertEqual(caught.exception.detail["field"], "hidden")

    def test_sources_and_reports_stay_inside_their_roots(self):
        for fields in ({"hidden": {"../outside": "safe"}}, {"hidden": {"/etc/passwd": "safe"}},
                       {"test_results_glob": "../*.xml"}, {"test_results_glob": "/reports/*.xml"}):
            with self.subTest(fields=fields), self.assertRaises(runner.RunnerError) as caught:
                runner.validate_task({**task("t", **fields), "id": "t"})
            self.assertEqual(caught.exception.failure, runner.Failure.TASK_MALFORMED)


class PlanTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.receipts = Path(self.directory.name)
        for task_id, ok in (("alpha", True), ("beta", True), ("gamma", False)):
            (self.receipts / f"{task_id}.json").write_text(json.dumps({"qualified": ok}))
        self.tasks = {task_id: runner.validate_task({**task(task_id), "id": task_id})
                      for task_id in ("alpha", "beta", "gamma", "delta")}

    def tearDown(self):
        self.directory.cleanup()

    def test_all_selects_only_qualified_tasks_with_adjacent_alternating_arms(self):
        matrix = runner.plan(self.tasks, self.receipts, "all", ["source", "kast"], ["terra"], 1, "smoke1")
        self.assertEqual([entry["id"] for entry in matrix["include"]], [
            "smoke1-r1-alpha-source-terra", "smoke1-r1-alpha-kast-terra",
            "smoke1-r1-beta-kast-terra", "smoke1-r1-beta-source-terra",
        ])

    def test_matrix_carries_public_fields_only(self):
        entry = runner.plan(self.tasks, self.receipts, "alpha", ["source"], ["terra"], 1, "c")["include"][0]
        self.assertEqual(set(entry["task"]), {"id", "repository", "workspace_name", "base", "prompt", "java_version"})
        self.assertEqual(entry["run"], "c-r1")

    def test_unqualified_and_unknown_selections_fail_closed(self):
        for select, failure in (("gamma", runner.Failure.TASK_NOT_QUALIFIED), ("delta", runner.Failure.TASK_NOT_QUALIFIED),
                                ("omega", runner.Failure.TASK_UNKNOWN)):
            with self.subTest(select=select), self.assertRaises(runner.RunnerError) as caught:
                runner.plan(self.tasks, self.receipts, select, ["source"], ["terra"], 1, "c")
            self.assertEqual(caught.exception.failure, failure)

    def test_campaign_and_model_reject_a_trailing_newline(self):
        for models, campaign in ((["terra"], "c\n"), (["terra\n"], "c")):
            with self.subTest(models=models, campaign=campaign), self.assertRaises(runner.RunnerError) as caught:
                runner.plan(self.tasks, self.receipts, "alpha", ["source"], models, 1, campaign)
            self.assertEqual(caught.exception.failure, runner.Failure.INVALID_ARGUMENT)

    def test_matrix_above_github_limit_is_rejected(self):
        with self.assertRaises(runner.RunnerError) as caught:
            runner.plan(self.tasks, self.receipts, "all", ["source", "kast"], ["terra", "sol"], 33, "c")
        self.assertEqual(caught.exception.failure, runner.Failure.MATRIX_TOO_LARGE)
        self.assertEqual(caught.exception.detail["entries"], 264)

    def test_shard_planner_can_get_the_same_order_beyond_one_matrix(self):
        rows = runner.plan(self.tasks, self.receipts, "all", ["source", "kast"], ["terra", "sol"], 33, "c",
                           matrix_limit=None)["include"]
        self.assertEqual(len(rows), 264)
        self.assertEqual(rows[255]["arm"], "kast")
        self.assertEqual(rows[256]["id"], "c-r33-alpha-source-terra")


class CredentialTest(unittest.TestCase):
    ENTRY = {"type": "oauth", "access": "access-value", "refresh": "refresh-value", "accountId": "acct", "expires": 10_000_000}

    def test_worker_requires_both_two_hours_and_the_planned_budget(self):
        for now, timeout, minimum in ((2801, 2400, 7200), (1000, 9001, 9001)):
            with self.subTest(now=now), self.assertRaises(runner.RunnerError) as caught:
                runner.project_provider({"openai-codex": self.ENTRY}, "openai-codex", now, timeout)
            self.assertEqual(caught.exception.failure, runner.Failure.CREDENTIAL_EXPIRES_TOO_SOON)
            self.assertEqual(caught.exception.detail["required_seconds"], minimum)
        admitted = runner.project_provider({"openai-codex": self.ENTRY}, "openai-codex", 2800, 7200)
        self.assertEqual(admitted, {"openai-codex": {**self.ENTRY, "refresh": ""}})

    def test_auth_modes_cannot_be_substituted(self):
        self.assertEqual(runner.project_provider("fake-key", "anthropic", 0, 2400),
                         {"anthropic": {"type": "api_key", "key": "fake-key"}})
        for provider, document in (("anthropic", {"openai-codex": self.ENTRY}), ("anthropic", "  "),
                                   ("anthropic", "!some-command"), ("openai-codex", "fake-key"),
                                   ("openai-codex", {"openai-codex": {**self.ENTRY, "type": "api_key"}})):
            with self.subTest(provider=provider), self.assertRaises(runner.RunnerError) as caught:
                runner.project_provider(document, provider, 0, 2400)
            self.assertNotIn("fake-key", caught.exception.as_json())
            self.assertNotIn("access-value", caught.exception.as_json())

    def test_projection_drops_the_refresh_token(self):
        projected = runner.project_credential({"openai-codex": self.ENTRY}, now_seconds=1_000, margin_seconds=3_600)
        self.assertEqual(projected, {"openai-codex": {"type": "oauth", "access": "access-value", "accountId": "acct",
                                                      "expires": 10_000_000, "refresh": ""}})

    def test_credential_inside_the_margin_is_rejected(self):
        with self.assertRaises(runner.RunnerError) as caught:
            runner.project_credential({"openai-codex": self.ENTRY}, now_seconds=9_000, margin_seconds=3_600)
        self.assertEqual(caught.exception.failure, runner.Failure.CREDENTIAL_EXPIRES_TOO_SOON)
        self.assertEqual(caught.exception.detail["remaining_seconds"], 1_000)

    def test_other_auth_file_names_its_keys_but_no_values(self):
        codex_cli = {"auth_mode": "chatgpt", "tokens": {"access_token": "secret-value"}, "last_refresh": "x"}
        with self.assertRaises(runner.RunnerError) as caught:
            runner.project_credential(codex_cli, now_seconds=0, margin_seconds=0)
        self.assertEqual(caught.exception.detail["top_level_keys"], ["auth_mode", "last_refresh", "tokens"])
        self.assertNotIn("secret-value", caught.exception.as_json())

    def test_missing_provider_or_field_is_malformed(self):
        for document in ({}, {"openai-codex": {**self.ENTRY, "access": ""}}, {"openai-codex": {**self.ENTRY, "expires": "soon"}}):
            with self.subTest(document=document), self.assertRaises(runner.RunnerError) as caught:
                runner.project_credential(document, now_seconds=0, margin_seconds=0)
            self.assertEqual(caught.exception.failure, runner.Failure.CREDENTIAL_MALFORMED)

    def test_malformed_metadata_cannot_echo_arbitrary_keys_or_overflow(self):
        for document in ({"secret-key-canary": {}}, {"openai-codex": {**self.ENTRY, "expires": 10**400}}):
            with self.assertRaises(runner.RunnerError) as caught:
                runner.project_provider(document, "openai-codex", 0, 60)
            self.assertEqual(caught.exception.failure, runner.Failure.CREDENTIAL_MALFORMED)
            self.assertNotIn("secret-key-canary", caught.exception.as_json())


class CheckoutAndPatchTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        root = Path(self.directory.name)
        self.upstream = root / "upstream" / "project.git"
        self.upstream.mkdir(parents=True)
        run_git(self.upstream, "init", "-q")
        run_git(self.upstream, "config", "uploadpack.allowAnySHA1InWant", "true")
        (self.upstream / "src" / "main").mkdir(parents=True)
        (self.upstream / "src" / "test").mkdir(parents=True)
        (self.upstream / "src" / "main" / "Decoder.txt").write_text("limit=1\n")
        (self.upstream / "src" / "test" / "DecoderTest.txt").write_text("expect=1\n")
        self.base = commit_all(self.upstream, "base")
        (self.upstream / "src" / "main" / "Decoder.txt").write_text("limit=2\n")
        self.fix = commit_all(self.upstream, "fix")
        self.base_url = root.as_uri()
        self.checkout = root / "work" / "project"

    def tearDown(self):
        self.directory.cleanup()

    def fetch(self):
        runner.fetch_base(runner.repository_url(self.base_url, "upstream/project"), self.base, self.checkout)

    def test_checkout_holds_the_base_alone(self):
        self.fetch()
        self.assertEqual(run_git(self.checkout, "rev-parse", "HEAD"), self.base)
        self.assertEqual(run_git(self.checkout, "remote"), "")
        missing = subprocess.run(["git", "cat-file", "-e", self.fix], cwd=self.checkout, capture_output=True)
        self.assertNotEqual(missing.returncode, 0)
        self.assertEqual((self.checkout / "src" / "main" / "Decoder.txt").read_text(), "limit=1\n")

    def test_patch_keeps_source_and_new_files_and_drops_test_edits(self):
        self.fetch()
        (self.checkout / "src" / "main" / "Decoder.txt").write_text("limit=3\n")
        (self.checkout / "src" / "main" / "Frame.txt").write_text("new\n")
        (self.checkout / "src" / "test" / "DecoderTest.txt").write_text("expect=3\n")
        diff, stat = runner.participant_patch(self.checkout, self.base)
        text = diff.decode()
        self.assertIn("src/main/Decoder.txt", text)
        self.assertIn("src/main/Frame.txt", text)
        self.assertNotIn("DecoderTest", text)
        self.assertIn("DecoderTest", stat)


class GradeTest(unittest.TestCase):
    """The real grade command runs in a child process against a real base checkout."""

    PROBE = textwrap.dedent("""\
        import os
        limit = open("limit.txt").read().strip()
        os.makedirs("reports", exist_ok=True)
        failure = "" if limit == "2" else "<failure message='limit'/>"
        open("reports/probe.xml", "w").write(
            "<testsuite>"
            f"<testcase classname='probe.Limit' name='accepts'>{failure}</testcase>"
            "<testcase classname='probe.Limit' name='rejects'/>"
            "<testcase classname='probe.Limit' name='later'><skipped/></testcase>"
            "<testcase classname='visible.Other' name='ignored'><failure/></testcase>"
            "</testsuite>")
        """)

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        upstream = self.root / "upstream" / "project.git"
        upstream.mkdir(parents=True)
        run_git(upstream, "init", "-q")
        run_git(upstream, "config", "uploadpack.allowAnySHA1InWant", "true")
        (upstream / "limit.txt").write_text("1\n")
        self.base = commit_all(upstream, "base")
        hidden = self.root / "bundle" / "hidden"
        hidden.mkdir(parents=True)
        (hidden / "probe.py").write_text(self.PROBE)
        self.tasks = self.root / "bundle" / "tasks.json"
        self.tasks.write_text(json.dumps({"limit": {
            **task("limit", base=self.base), "hidden": {"hidden/probe.py": "probe.py"},
            "hidden_classes": ["probe.Limit"], "grade_command": [sys.executable, "probe.py"],
            "test_results_glob": "reports/*.xml", "minimum_tests": 2}}))
        java_home = self.root / "jdk"
        (java_home / "bin").mkdir(parents=True)
        (java_home / "bin" / "java").write_text("")
        self.java_home = java_home

    def tearDown(self):
        self.directory.cleanup()

    def grade(self, name: str, patch: str, export: Path | None = None) -> dict:
        patch_file = self.root / f"{name}.diff"
        patch_file.write_text(patch)
        return runner.grade(argparse.Namespace(
            tasks=str(self.tasks), task_id="limit", hidden_root=str(self.root / "bundle"), patch=str(patch_file),
            java_home=str(self.java_home), work=str(self.root / f"work-{name}"), record=str(self.root / f"record-{name}"),
            git_base_url=self.root.as_uri(), timeout_seconds=60, export=export))

    def test_correct_patch_is_verified(self):
        result = self.grade("fix", "--- a/limit.txt\n+++ b/limit.txt\n@@ -1 +1 @@\n-1\n+2\n")
        self.assertEqual((result["patch_applied"], result["ran"], result["failed"], result["verified"]), (True, 2, 0, True))

    def test_empty_patch_fails_a_hidden_test(self):
        result = self.grade("empty", "")
        self.assertEqual((result["patch_applied"], result["ran"], result["failed"], result["verified"]), (True, 2, 1, False))

    def test_patch_that_does_not_apply_is_not_verified(self):
        result = self.grade("stale", "--- a/limit.txt\n+++ b/limit.txt\n@@ -1 +1 @@\n-9\n+2\n")
        self.assertEqual((result["patch_applied"], result["ran"], result["verified"]), (False, 0, False))

    def test_grade_has_a_fresh_home_and_exports_only_counts_and_patch_identity(self):
        hidden = self.root / "bundle/hidden/probe.py"
        hidden.write_text("import os\nassert 'PROVIDER_CREDENTIAL' not in os.environ\n"
                          "assert 'GITHUB_OUTPUT' not in os.environ\n"
                          "assert os.environ['HOME'] != '/home/canary'\n" + self.PROBE)
        diff = "--- a/limit.txt\n+++ b/limit.txt\n@@ -1 +1 @@\n-1\n+2\n"
        export = self.root / "export"
        with patch.dict(os.environ, HOME="/home/canary", PROVIDER_CREDENTIAL="canary", GITHUB_OUTPUT="canary"):
            result = self.grade("fixed", diff, export)
        self.assertEqual([path.name for path in export.iterdir()], ["grade.json"])
        self.assertEqual(json.loads((export / "grade.json").read_text()), {
            "task": "limit", "exit": 0, "patch_bytes": len(diff), "patch_sha256": hashlib.sha256(diff.encode()).hexdigest(),
            "patch_applied": True, "timed_out": False, "ran": 2, "failed": 0, "verified": True})
        self.assertNotIn("hidden_cases", result)

    def test_a_daemon_that_outlives_the_command_does_not_lose_the_grade(self):
        # A Gradle daemon has its own session and still writes below HOME after the command ends.
        stop, stopped = self.root / "stop", self.root / "stopped"
        daemon = textwrap.dedent(f"""\
            import os, time
            from pathlib import Path
            home, deadline, count = Path(os.environ["HOME"]) / "daemon", time.monotonic() + 30, 0
            while time.monotonic() < deadline and not Path({str(stop)!r}).exists():
                try:
                    home.mkdir(parents=True, exist_ok=True)
                    (home / str(count)).touch()
                    count += 1
                except OSError:
                    pass
            Path({str(stopped)!r}).touch()
            """)
        (self.root / "bundle/hidden/probe.py").write_text(
            "import os, subprocess, sys, time\n"
            f"subprocess.Popen([sys.executable, '-c', {daemon!r}], start_new_session=True)\n"
            "while not os.path.exists(os.environ['HOME'] + '/daemon/0'):\n    time.sleep(0.01)\n" + self.PROBE)
        try:
            result = self.grade("daemon", "--- a/limit.txt\n+++ b/limit.txt\n@@ -1 +1 @@\n-1\n+2\n")
        finally:
            stop.touch()
            deadline = time.monotonic() + 30
            while not stopped.exists() and time.monotonic() < deadline:
                time.sleep(0.01)
        self.assertTrue(result["verified"])

    def test_a_patch_cannot_redirect_the_hidden_probe_through_a_symlink(self):
        outside = self.root / "outside"
        outside.write_text("unchanged\n")
        diff = ("diff --git a/probe.py b/probe.py\nnew file mode 120000\n--- /dev/null\n+++ b/probe.py\n"
                "@@ -0,0 +1 @@\n+../../outside\n\\ No newline at end of file\n")
        with self.assertRaises(runner.RunnerError):
            self.grade("symlink", diff)
        self.assertEqual(outside.read_text(), "unchanged\n")

    def test_a_preexisting_report_does_not_qualify_a_repair(self):
        (self.root / "bundle/hidden/probe.py").write_text("pass\n")
        report = ("<testsuite><testcase classname='probe.Limit' name='a'/>"
                  "<testcase classname='probe.Limit' name='b'/></testsuite>")
        diff = ("diff --git a/reports/result.xml b/reports/result.xml\nnew file mode 100644\n"
                "--- /dev/null\n+++ b/reports/result.xml\n@@ -0,0 +1 @@\n+" + report + "\n")
        result = self.grade("preseeded", diff)
        self.assertFalse(result["verified"])
        self.assertEqual(result["ran"], 0)

    def test_redirected_report_is_rejected(self):
        outside = self.root / "elsewhere.xml"
        outside.write_text("<testsuite/>")
        (self.root / "reports").mkdir()
        (self.root / "reports/symlink.xml").symlink_to(outside)
        with self.assertRaises(runner.RunnerError):
            runner.junit_cases(self.root, "reports/*.xml")

    def test_an_unrelated_class_sharing_a_name_prefix_cannot_pass(self):
        spec = {"hidden_classes": ["probe.Limit"], "minimum_tests": 1}
        result = runner.verdict(spec, True, {"probe.LimitSpoof.test": "passed"}, False)
        self.assertFalse(result["verified"])


class EpisodeTest(unittest.TestCase):
    """A stand-in Pi records what the episode handed it; the runner's own process, files and credential are real."""

    FAKE_PI = textwrap.dedent("""\
        #!/usr/bin/env python3
        import json, os, sys
        if "--version" in sys.argv:
            print("0.0.0-test"); sys.exit(0)
        if "list" in sys.argv:
            print("no packages"); sys.exit(0)
        auth = json.load(open(os.path.join(os.environ["PI_CODING_AGENT_DIR"], "auth.json")))
        observed = {"refresh": auth["openai-codex"]["refresh"], "home_entries": sorted(os.listdir(os.environ["HOME"])),
                    "path_head": os.environ["PATH"].split(os.pathsep)[0].endswith("/bin"),
                    "model": sys.argv[sys.argv.index("--model") + 1], "prompt": sys.argv[-1]}
        open("observed.json", "w").write(json.dumps(observed, sort_keys=True) + "\\n")
        print(json.dumps({"type": "message_end", "message": {"role": "assistant", "provider": "openai-codex",
              "content": [], "usage": {"input": 3, "output": 1, "totalTokens": 4}}}))
        """)

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        upstream = self.root / "upstream" / "project.git"
        upstream.mkdir(parents=True)
        run_git(upstream, "init", "-q")
        run_git(upstream, "config", "uploadpack.allowAnySHA1InWant", "true")
        (upstream / "README").write_text("base\n")
        self.base = commit_all(upstream, "base")
        self.pi = self.root / "tools" / "pi"
        self.pi.parent.mkdir()
        self.pi.write_text(self.FAKE_PI)
        self.pi.chmod(0o755)
        java_home = self.root / "jdk"
        (java_home / "bin").mkdir(parents=True)
        (java_home / "bin" / "java").write_text("")
        self.java_home = java_home
        self.task_file = self.root / "task.json"
        self.task_file.write_text(json.dumps({"id": "demo", "repository": "upstream/project", "workspace_name": "project",
                                              "base": self.base, "prompt": "Fix it.", "java_version": 21}))
        self.credential = self.root / "credential.json"
        self.credential.write_text(json.dumps({"openai-codex": {
            "type": "oauth", "access": "a", "refresh": "r", "accountId": "x", "expires": 4_102_444_800_000}}))

    def tearDown(self):
        self.directory.cleanup()

    def exported_episode(self, provider="openai-codex", arm="source", write_secret=False):
        # Both providers run through the same subprocess boundary. The diagnostic stream
        # intentionally echoes the access canary. The export must never include it.
        self.pi.write_text(textwrap.dedent("""\
            #!/usr/bin/env python3
            import json, os, sys
            from pathlib import Path
            agent = Path(os.environ["PI_CODING_AGENT_DIR"]) if "PI_CODING_AGENT_DIR" in os.environ else None
            if "--version" in sys.argv:
                print("1.7.0"); sys.exit()
            if "list" in sys.argv:
                assert not (Path(sys.argv[sys.argv.index("--agent-dir") + 1]) / "auth.json").exists()
                sys.exit()
            assert "PROVIDER_CREDENTIAL" not in os.environ
            assert "--no-approve" in sys.argv and "--offline" in sys.argv
            assert not {"--tools", "--no-tools", "--no-context-files"} & set(sys.argv)
            settings = json.loads((agent / "settings.json").read_text())
            assert settings["retry"] == {"enabled": False, "maxRetries": 0, "provider": {"maxRetries": 0}}
            assert settings["cacheWarming"] == "off"
            assert settings["transport"] == "sse"
            assert settings["compaction"]["enabled"] is False
            provider, model = sys.argv[sys.argv.index("--model") + 1].split("/")
            level = sys.argv[sys.argv.index("--thinking") + 1]
            auth = json.loads((agent / "auth.json").read_text())
            assert list(auth) == [provider]
            entry = auth[provider]
            assert not entry.get("refresh")
            token = entry["access"] if provider == "openai-codex" else entry["key"]
            print(token, file=sys.stderr)
            Path("README").write_text(token if WRITE_SECRET else "repair\\n")
            sessions = Path(os.environ["PI_CODING_AGENT_SESSION_DIR"])
            (sessions / "run.jsonl").write_text(json.dumps({"type": "thinking_level_change", "thinkingLevel": level}))
            print(json.dumps({"type": "message_end", "message": {"role": "assistant", "provider": provider,
                  "model": model, "stopReason": "stop", "content": [{"type": "text", "text": token}],
                  "usage": {"input": 3, "output": 1, "cacheRead": 4, "cacheWrite": 5, "totalTokens": 13}}}))
            print(json.dumps({"type": "agent_settled", "aborted": False}))
            """).replace("WRITE_SECRET", str(write_secret)))
        kast = self.pi.parent / "kast"
        kast.write_text("#!/bin/sh\nexit 0\n")
        kast.chmod(0o755)
        if provider == "anthropic":
            self.credential.write_text("anthropic-canary")
        else:
            self.credential.write_text(json.dumps({"openai-codex": {
                "type": "oauth", "access": "access-canary", "accountId": "acct", "refresh": "refresh-canary",
                "expires": 4_102_444_800_000}}))
        export = self.root / f"export-{provider}-{arm}"
        record = self.root / f"raw-{provider}-{arm}"
        args = runner.parser().parse_args([
            "episode", "--task-json", str(self.task_file), "--arm", arm, "--model", "demo", "--run", "c-r1",
            "--provider", provider, "--export", str(export), "--pi", str(self.pi), "--kast", str(kast),
            "--record", str(record), "--java-home", str(self.java_home), "--credential", str(self.credential),
            "--consume-credential", "--tools", "git,python3", "--share-home", "", "--root-parent", str(self.root),
            "--git-base-url", self.root.as_uri(), "--timeout-seconds", "60", "--keep-root"])
        with patch.dict(os.environ, PROVIDER_CREDENTIAL="outside-canary", HOME=str(self.root)):
            result = runner.episode(args)
        self.assertEqual(sorted(p.name for p in export.iterdir()), ["episode.json", "patch.diff"])
        self.assertFalse(self.credential.exists())
        self.assertEqual(result, json.loads((export / "episode.json").read_text()))
        self.assertNotIn("canary", "".join(p.read_text() for p in export.iterdir()))
        self.assertNotIn("canary", (record / "events.jsonl").read_text())
        self.assertNotIn("canary", (record / "pi-stderr.log").read_text())
        diff = (export / "patch.diff").read_bytes()
        self.assertEqual(result["patch_sha256"], hashlib.sha256(diff).hexdigest())
        return result

    def test_one_task_two_providers_two_arms_get_four_isolated_exports(self):
        for provider in ("openai-codex", "anthropic"):
            for arm in ("source", "kast"):
                with self.subTest(provider=provider, arm=arm):
                    row = self.exported_episode(provider, arm)
                    self.assertIsNone(row["failure_reason"])
                    self.assertEqual((row["observed_provider"], row["observed_model"]), (provider, "demo"))
                    self.assertEqual((row["thinking"], row["thinking_source"]), ("low", "trace"))
                    self.assertEqual([row[k] for k in ("input_tokens", "output_tokens", "cache_read",
                                                       "cache_write", "total_tokens")], [3, 1, 4, 5, 13])
                    self.assertIsNone(row["reasoning_tokens"])
                    self.assertNotIn("host", row)
        self.assertEqual(len(list(self.root.glob("ep-*/home"))), 4)
        self.assertFalse(list(self.root.glob("ep-*/agent/auth.json")))

    def test_participant_writing_the_access_token_invalidates_the_patch(self):
        result = self.exported_episode(write_secret=True)
        self.assertEqual(result["failure_reason"], "CREDENTIAL_LEAK")
        self.assertEqual(result["patch_bytes"], 0)

    def test_campaign_settings_preserve_installed_pi_packages_and_tools(self):
        settings = self.root / "settings.json"
        settings.write_text(json.dumps({"packages": ["installed"], "defaultTools": ["read", "bash"]}))
        runner.configure_campaign(self.root)
        merged = json.loads(settings.read_text())
        self.assertEqual(merged["packages"], ["installed"])
        self.assertEqual(merged["defaultTools"], ["read", "bash"])
        self.assertFalse(merged["retry"]["enabled"])

    def test_expired_before_checkout_or_after_preparation_never_starts_pi(self):
        expiry = 4_102_444_800
        for arm, times in (("source", [expiry]), ("kast", [expiry - 9000, expiry - 9000, expiry - 7199])):
            with self.subTest(arm=arm), patch.object(runner.time, "time", side_effect=times):
                with self.assertRaises(runner.RunnerError) as caught:
                    self.exported_episode(arm=arm)
                self.assertEqual(caught.exception.failure, runner.Failure.CREDENTIAL_EXPIRES_TOO_SOON)
                self.assertFalse(list(self.root.glob("ep-*/agent/auth.json")))
                self.assertFalse(list(self.root.glob("raw-*/events.jsonl")))
                if arm == "source":
                    self.assertFalse(list(self.root.glob("ep-*")))

    def test_summarize_consumes_an_export_without_needing_the_original_trace(self):
        row = self.exported_episode(provider="anthropic")
        episodes = self.root / "episodes"
        episodes.mkdir()
        (self.root / "export-anthropic-source").rename(episodes / "episode-case")
        grade = self.root / "grades/grade-case"
        grade.mkdir(parents=True)
        (grade / "grade.json").write_text(json.dumps({"task": "demo", "patch_sha256": row["patch_sha256"],
                                                       "verified": True, "ran": 2, "failed": 0}))
        result, = runner.summarize(episodes, grade.parent)
        self.assertEqual((result["provider"], result["model_ok"], result["total_tokens"], result["verified"]),
                         ("anthropic", True, 13, True))

    def test_summarize_does_not_accept_an_unrelated_model_even_if_tests_pass(self):
        episode, grade = self.root / "episodes/episode-case", self.root / "grades/grade-case"
        episode.mkdir(parents=True)
        grade.mkdir(parents=True)
        (episode / "episode.json").write_text(json.dumps({"task": "demo", "model": "expected", "run": "c-r1",
                                                           "arm": "source", "pi_exit": 0, "timed_out": False,
                                                           "phases": {"participant_seconds": 1.0}}))
        (episode / "events.jsonl").write_text(TraceSummaryTest.assistant({"input": 2, "output": 3, "totalTokens": 5}, []))
        (grade / "grade.json").write_text(json.dumps({"task": "demo", "verified": True, "ran": 2, "failed": 0}))
        result, = runner.summarize(episode.parent, grade.parent)
        self.assertIsNone(result["verified"])
        self.assertEqual(result["failure_reason"], "MODEL_MISMATCH")

    def test_source_episode_gets_an_access_only_credential_and_an_empty_home(self):
        record = self.root / "record"
        args = runner.parser().parse_args([
            "episode", "--task-json", str(self.task_file), "--arm", "source", "--model", "terra", "--run", "c-r1",
            "--record", str(record), "--java-home", str(self.java_home), "--credential", str(self.credential),
            "--consume-credential", "--pi", str(self.pi), "--tools", "git,python3", "--share-home", "",
            "--root-parent", str(self.root), "--git-base-url", self.root.as_uri(), "--timeout-seconds", "60",
            "--keep-root"])
        result = runner.episode(args)
        self.assertEqual((result["pi_exit"], result["timed_out"], result["pi_version"]), (0, False, "0.0.0-test"))
        self.assertFalse(self.credential.exists())
        patch = (record / "patch.diff").read_text()
        observed = json.loads(next(line[1:] for line in patch.splitlines() if line.startswith("+{")))
        self.assertEqual(observed, {"home_entries": [], "model": "openai-codex/terra", "path_head": True,
                                    "prompt": "Fix it.", "refresh": ""})
        roots = [path for path in self.root.iterdir() if path.name.startswith("ep-")]
        self.assertEqual(len(roots), 1)
        self.assertFalse((roots[0] / "agent" / "auth.json").exists())
        entries = json.loads((record / "manifest.json").read_text())["entries"]
        self.assertEqual(sorted(entries), ["bin/git", "bin/pi", "bin/python3"])
        self.assertEqual(runner.summarize_trace((record / "events.jsonl").read_text(), "source")["total_tokens"], 4)


class KastLogTest(unittest.TestCase):
    def test_logs_written_during_the_episode_are_copied_as_bounded_tails(self):
        with tempfile.TemporaryDirectory() as directory:
            home, record = Path(directory) / "home", Path(directory) / "record"
            coordinator = home / ".local/share/kast/installation/state/coordinator"
            coordinator.mkdir(parents=True)
            record.mkdir()
            old = coordinator / "old.log"
            old.write_text("before\n")
            os.utime(old, (1_000, 1_000))
            current = coordinator / "semantic-service.log"
            current.write_bytes(b"x" * runner.KAST_LOG_TAIL_BYTES + b'{"component":"kast-workspace-container"}\n')
            (coordinator / "service.lock").write_text("not a log")

            host = home / ".local/share/kast-workspaces/containers/c1/generations/g1/state/log"
            host.mkdir(parents=True)
            (host / "idea.log").write_text("ERROR - launch failed\n")
            os.utime(host / "idea.log", (3_000, 3_000))
            index = home / ".local/share/kast-workspaces/containers/c1/generations/g1/state/system/index"
            index.mkdir(parents=True)
            (index / "huge.log").write_text("an index, not a log\n")

            copied = runner.kast_logs(home, record, 2_000)

            self.assertEqual(copied, ["kast-log-kast-installation-state-coordinator-semantic-service.log",
                                      "kast-log-kast-workspaces-containers-c1-generations-g1-state-log-idea.log"])
            tail = (record / copied[0]).read_bytes()
            self.assertEqual(len(tail), runner.KAST_LOG_TAIL_BYTES)
            self.assertTrue(tail.endswith(b'{"component":"kast-workspace-container"}\n'))

    def test_a_home_without_kast_state_copies_nothing(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertEqual(runner.kast_logs(Path(directory), Path(directory), 0), [])


class TraceSummaryTest(unittest.TestCase):
    @staticmethod
    def assistant(usage, content, provider="openai-codex"):
        return json.dumps({"type": "message_end", "message": {
            "role": "assistant", "provider": provider, "model": "terra", "content": content, "usage": usage}})

    def trace(self, *lines):
        return "\n".join([json.dumps({"type": "session", "cwd": "/tmp/ep-x/project"}), *lines]) + "\n"

    def test_tokens_and_kast_calls_are_counted_from_assistant_messages(self):
        trace = self.trace(
            self.assistant({"input": 100, "output": 10, "cacheRead": 50, "totalTokens": 160},
                           [{"type": "toolCall", "name": "bash", "arguments": {"command": "kast callers --symbol Foo"}}]),
            self.assistant({"input": 20, "output": 5, "cacheRead": 0, "totalTokens": 25},
                           [{"type": "toolCall", "name": "read", "arguments": {"path": "src/Foo.java"}}]),
            json.dumps({"type": "message_end", "message": {"role": "user", "content": "x"}}))
        summary = runner.summarize_trace(trace, "kast")
        self.assertEqual((summary["calls"], summary["total_tokens"], summary["input_plus_output"], summary["cache_read"]),
                         (2, 185, 135, 50))
        self.assertEqual((summary["tool_calls"], summary["kast_tool_calls"], summary["kast_semantic_calls"]), (2, 1, 1))

    def test_find_and_recipe_commands_are_semantic_calls(self):
        trace = self.trace(self.assistant({"totalTokens": 1}, [
            {"type": "toolCall", "name": "bash", "arguments": {"command": "kast find deleteByPrefix"}},
            {"type": "toolCall", "name": "bash", "arguments": {"command": "kast recipe uses --ref R"}},
            {"type": "toolCall", "name": "bash", "arguments": {"command": "kast uses --ref R --dispatch"}},
            {"type": "toolCall", "name": "bash", "arguments": {"command": "kast walk --ref R --relation callers --depth 2"}},
            {"type": "toolCall", "name": "bash", "arguments": {"command": "kast recipe walk --ref R --relation callees --depth 1"}},
            {"type": "toolCall", "name": "bash", "arguments": {"command": "kast stop --workspace ."}},
            {"type": "toolCall", "name": "bash", "arguments": {"command": "kast call-sites --ref R"}}]))
        summary = runner.summarize_trace(trace, "kast")
        self.assertEqual((summary["kast_tool_calls"], summary["kast_semantic_calls"]), (7, 5))
        self.assertTrue(summary["provider_ok"])
        self.assertFalse(summary["source_leak"])

    def test_source_arm_mentioning_kast_is_a_leak_and_other_provider_is_flagged(self):
        trace = self.trace(self.assistant({"totalTokens": 1}, [{"type": "text", "text": "Kast is unavailable"}],
                                          provider="other"))
        summary = runner.summarize_trace(trace, "source")
        self.assertTrue(summary["source_leak"])
        self.assertFalse(summary["provider_ok"])

    def test_missing_usage_is_counted(self):
        trace = self.trace(json.dumps({"type": "message_end", "message": {"role": "assistant", "provider": "openai-codex",
                                                                         "content": []}}))
        self.assertEqual(runner.summarize_trace(trace, "source")["missing_usage"], 1)

    def test_wrong_mixed_missing_and_malformed_models_fail_closed(self):
        usage = {"input": 1, "output": 2, "totalTokens": 3}
        right = self.assistant(usage, [])
        wrong = right.replace("terra", "terra-mini")
        missing = right.replace('"model": "terra", ', "")
        for trace, reason in ((wrong, "MODEL_MISMATCH"), (self.trace(right, wrong), "MODEL_MISMATCH"),
                              (missing, "MODEL_MISMATCH"), (self.trace(right, "{"), "INVALID_TRACE"),
                              (self.trace(right, self.assistant(usage, [], "other")), "PROVIDER_MISMATCH"),
                              (self.trace(right, '{"type":"thinking_level_change","thinkingLevel":"high"}'),
                               "THINKING_MISMATCH")):
            with self.subTest(reason=reason):
                summary = runner.summarize_trace(trace, "source", model="terra", thinking="low")
                self.assertEqual(summary["failure_reason"], reason)
                self.assertNotIn("terra-mini", json.dumps(summary))

    def test_quota_is_observed_from_provider_errors_but_never_from_user_text(self):
        usage = {"input": 4, "output": 2, "totalTokens": 6}
        success = self.assistant(usage, [{"type": "text", "text": "429 rate limit reached"}])
        self.assertFalse(runner.summarize_trace(success, "source")["quota_exhausted"])
        failure = json.loads(success)
        failure["message"].update(stopReason="error", errorMessage="429: canary-secret")
        for trace, stderr in ((json.dumps(failure), ""), ("", "usage limit reached: canary-secret")):
            summary = runner.summarize_trace(trace, "source", model="terra", stderr=stderr)
            self.assertTrue(summary["quota_exhausted"])
            self.assertEqual(summary["failure_reason"], "QUOTA_EXHAUSTED")
            self.assertNotIn("canary-secret", json.dumps(summary))

    def test_incomplete_token_receipt_prevents_admission(self):
        for usage in (None, {}, {"input": -1, "output": 1, "totalTokens": 2},
                      {"input": 0, "output": 0, "totalTokens": 0},
                      {"input": True, "output": 2, "totalTokens": 3}):
            with self.subTest(usage=usage):
                result = runner.summarize_trace(self.assistant(usage, []), "source", model="terra")
                self.assertEqual(result["failure_reason"], "MISSING_USAGE")
                self.assertEqual(result["missing_usage"], 1)

    def campaign(self, *, events=(), settled=False, **overrides):
        message = {"role": "assistant", "provider": "openai-codex", "model": "terra", "stopReason": "stop",
                   "usage": {"input": 2, "output": 3, "reasoning": 1, "totalTokens": 5}, **overrides}
        rows = [{"type": "message_end", "message": message}, *events]
        if settled is not None:
            rows.append({"type": "agent_settled", "aborted": settled})
        trace = "\n".join(json.dumps(row, ensure_ascii=False) for row in rows)
        return runner.summarize_trace(trace, "source", model="terra", thinking="low", campaign=True)

    def test_effective_model_and_thinking_must_match_even_when_requested_values_match(self):
        for values, reason in (({"responseModel": "terra-preview", "thinkingLevel": "low"}, "MODEL_MISMATCH"),
                               ({"thinkingLevel": "low", "providerThinkingLevel": "high"}, "THINKING_MISMATCH"),
                               ({"thinkingLevel": "low", "events": [{"type": "thinking_level_changed", "level": "high"}]},
                                "THINKING_MISMATCH"), ({}, "THINKING_MISMATCH")):
            with self.subTest(reason=reason):
                result = self.campaign(**values)
                self.assertEqual(result["failure_reason"], reason)
                self.assertNotIn("terra-preview", json.dumps(result))

    def test_reasoning_is_a_subset_of_output_and_unicode_separators_are_not_record_boundaries(self):
        row = self.campaign(responseModel="terra", providerThinkingLevel="low",
                            content=[{"type": "text", "text": "a\u2028b\u2029c"}])
        self.assertIsNone(row["failure_reason"])
        self.assertEqual((row["total_tokens"], row["output_tokens"], row["reasoning_tokens"]), (5, 3, 1))

    def test_incomplete_print_mode_run_cannot_pass_on_exit_code_alone(self):
        for event in ({"settled": True}, {"settled": None}, {"stopReason": "length"},
                      {"stopReason": "toolUse"}, {"events": [{"type": "agent_end", "willRetry": True}]}):
            with self.subTest(event=event):
                self.assertIsNotNone(self.campaign(thinkingLevel="low", **event)["failure_reason"])

    def test_quota_signals_include_pi_retry_and_compaction_events(self):
        for event in ({"type": "auto_retry_end", "finalError": "usage_limit_reached"},
                      {"type": "compaction_end", "errorMessage": "usage_not_included"},
                      {"type": "summarization_retry_scheduled", "errorMessage": "quota exceeded"},
                      {"type": "error", "errorMessage": "subscription_sharing_usage_limit_exceeded"}):
            with self.subTest(event=event):
                row = self.campaign(events=[event], thinkingLevel="low")
                self.assertEqual(row["failure_reason"], "QUOTA_EXHAUSTED")
                self.assertTrue(row["quota_exhausted"])


if __name__ == "__main__":
    unittest.main()
