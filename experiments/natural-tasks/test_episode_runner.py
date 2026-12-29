"""Checks the episode runner's planning, credential projection, checkout, patch, grading and trace summary."""

import argparse
import json
import os
import subprocess
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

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

    def test_hidden_target_outside_checkout_is_rejected(self):
        with self.assertRaises(runner.RunnerError) as caught:
            runner.validate_task({**task("t", hidden={"h.java": "../escape.java"}), "id": "t"})
        self.assertEqual(caught.exception.detail["field"], "hidden")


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

    def test_large_plan_is_available_before_building_a_matrix(self):
        entries = runner.plan_entries(self.tasks, self.receipts, "all", list(runner.ARMS), ["a", "b"], 33, "c")
        self.assertEqual(len(entries), 264)

    def test_matrix_above_github_limit_is_rejected(self):
        with self.assertRaises(runner.RunnerError) as caught:
            runner.plan(self.tasks, self.receipts, "all", ["source", "kast"], ["terra", "sol"], 33, "c")
        self.assertEqual(caught.exception.failure, runner.Failure.MATRIX_TOO_LARGE)
        self.assertEqual(caught.exception.detail["entries"], 264)


class CredentialTest(unittest.TestCase):
    ENTRY = {"type": "oauth", "access": "access-value", "refresh": "refresh-value", "accountId": "acct", "expires": 10_000_000}

    def test_admission_requires_two_hours_and_covers_longer_budgets(self):
        for remaining, budget in ((7199, 60), (8000, 9000)):
            with self.subTest(remaining=remaining), self.assertRaises(runner.RunnerError) as caught:
                runner.admit({"openai-codex": self.ENTRY}, "openai-codex", 10000-remaining, budget)
            self.assertEqual(caught.exception.failure, runner.Failure.CREDENTIAL_EXPIRES_TOO_SOON)

    def test_anthropic_projection_has_no_subscription_fields(self):
        key = {"type": "api_key", "key": "dummy-key"}
        self.assertEqual(runner.admit({"anthropic": key, "openai-codex": self.ENTRY}, "anthropic", 1, 10),
                         {"anthropic": key})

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

    def test_malformed_credential_does_not_echo_arbitrary_keys(self):
        with self.assertRaises(runner.RunnerError) as caught:
            runner.project_credential({"canary-secret": "not a credential"}, 0, 1)
        self.assertNotIn("canary-secret", caught.exception.as_json())

    def test_missing_provider_or_field_is_malformed(self):
        for document in ({}, {"openai-codex": {**self.ENTRY, "access": ""}}, {"openai-codex": {**self.ENTRY, "expires": "soon"}}):
            with self.subTest(document=document), self.assertRaises(runner.RunnerError) as caught:
                runner.project_credential(document, now_seconds=0, margin_seconds=0)
            self.assertEqual(caught.exception.failure, runner.Failure.CREDENTIAL_MALFORMED)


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

    def grade(self, name: str, patch: str) -> dict:
        patch_file = self.root / f"{name}.diff"
        patch_file.write_text(patch)
        return runner.grade(argparse.Namespace(
            tasks=str(self.tasks), task_id="limit", hidden_root=str(self.root / "bundle"), patch=str(patch_file),
            java_home=str(self.java_home), work=str(self.root / f"work-{name}"), record=str(self.root / f"record-{name}"),
            git_base_url=self.root.as_uri(), timeout_seconds=60))

    def test_correct_patch_is_verified(self):
        result = self.grade("fix", "--- a/limit.txt\n+++ b/limit.txt\n@@ -1 +1 @@\n-1\n+2\n")
        self.assertEqual((result["patch_applied"], result["ran"], result["failed"], result["verified"]), (True, 2, 0, True))

    def test_empty_patch_fails_a_hidden_test(self):
        result = self.grade("empty", "")
        self.assertEqual((result["patch_applied"], result["ran"], result["failed"], result["verified"]), (True, 2, 1, False))

    def test_patch_that_does_not_apply_is_not_verified(self):
        result = self.grade("stale", "--- a/limit.txt\n+++ b/limit.txt\n@@ -1 +1 @@\n-9\n+2\n")
        self.assertEqual((result["patch_applied"], result["ran"], result["verified"]), (False, 0, False))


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

    def test_exact_provider_and_model_must_match_every_call(self):
        first = self.assistant({"input": 1, "output": 2, "totalTokens": 3}, [], provider="anthropic")
        mixed = self.trace(first, first.replace("terra", "different"))
        self.assertTrue(runner.summarize_trace(first, "source", "anthropic", "terra")["model_ok"])
        for trace in (mixed, first.replace("terra", "different"), ""):
            with self.subTest(trace=trace):
                self.assertFalse(runner.summarize_trace(trace, "source", "anthropic", "terra")["model_ok"])

    def test_quota_error_preserves_no_untrusted_text(self):
        trace = self.trace(json.dumps({"type": "message_end", "message": {
            "role": "assistant", "model": "terra", "provider": "openai-codex", "stopReason": "error",
            "errorMessage": "429 rate_limit canary-secret"}}))
        summary = runner.summarize_trace(trace, "source", "openai-codex", "terra")
        self.assertTrue(summary["quota_exhausted"])
        self.assertTrue(summary["inference_error"])
        self.assertNotIn("canary-secret", json.dumps(summary))

    def test_missing_usage_is_counted(self):
        trace = self.trace(json.dumps({"type": "message_end", "message": {"role": "assistant", "provider": "openai-codex",
                                                                         "content": []}}))
        self.assertEqual(runner.summarize_trace(trace, "source")["missing_usage"], 1)


if __name__ == "__main__":
    unittest.main()
