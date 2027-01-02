"""`mise run ship` lands only checked, rebased commits on main, and only while main is green."""

from __future__ import annotations

import errno
import fcntl
import json
import os
import shutil
import subprocess
import sys
import tempfile
import tomllib
import unittest
from pathlib import Path
from unittest import mock

import ship
from ship import (REQUIRED_CHECK, Failure, Health, KnownFailure, MainState, Mergeability, PullRequest, Rejected, RequiredCheck,
                  Step, default_worktree, diagnose, main_state, mergeability, merged_sha, plan, pull_request, required_check,
                  selected_checks, signature)
from validation_scope import Check, classify_paths

ROOT = Path(__file__).resolve().parents[3]
SHIP = Path(__file__).resolve().parent / "ship.py"
BASE = "b" * 40


class MainStateTest(unittest.TestCase):
    def test_newest_completed_run_decides_and_only_success_is_green(self) -> None:
        running = {"status": "in_progress", "conclusion": "", "url": "run/3"}
        cases = {
            "success": MainState(Health.GREEN, "run/2"),
            "failure": MainState(Health.RED, "run/2"),
            "cancelled": MainState(Health.RED, "run/2"),
            "timed_out": MainState(Health.RED, "run/2"),
        }
        for conclusion, expected in cases.items():
            with self.subTest(conclusion=conclusion):
                runs = [running, {"status": "completed", "conclusion": conclusion, "url": "run/2"},
                        {"status": "completed", "conclusion": "success", "url": "run/1"}]
                self.assertEqual(expected, main_state(runs))

    def test_no_readable_completed_run_is_unknown(self) -> None:
        for runs in ([], [{"status": "queued"}], None, {"status": "completed"}, ["completed"]):
            with self.subTest(runs=runs):
                self.assertEqual(Health.UNKNOWN, main_state(runs).health)


class PullRequestResponseTest(unittest.TestCase):
    def test_a_pull_request_needs_an_integer_number_and_a_url(self) -> None:
        self.assertEqual(PullRequest(7, "u/7"), pull_request({"number": 7, "html_url": "u/7", "head": {}}))
        for row in ({"number": "7", "html_url": "u"}, {"number": True, "html_url": "u"}, {"number": 7}, [7], None):
            with self.subTest(row=row):
                self.assertIsNone(pull_request(row))

    def test_mergeability_counts_only_for_the_checked_head(self) -> None:
        head = "c" * 40
        cases = (
            ({"mergeable": True, "head": {"sha": head}}, Mergeability.MERGEABLE),
            ({"mergeable": False, "head": {"sha": head}}, Mergeability.CONFLICTED),
            ({"mergeable": None, "head": {"sha": head}}, Mergeability.COMPUTING),
            ({"head": {"sha": head}}, Mergeability.COMPUTING),
            ({"mergeable": True, "head": {"sha": "d" * 40}}, Mergeability.COMPUTING),
            ({"mergeable": "yes", "head": {"sha": head}}, None),
            ({"mergeable": True}, None),
            (None, None),
        )
        for response, expected in cases:
            with self.subTest(response=response):
                self.assertEqual(expected, mergeability(response, head))

    def test_only_a_reported_merge_with_a_commit_is_merged(self) -> None:
        self.assertEqual("c" * 40, merged_sha({"merged": True, "sha": "c" * 40, "message": "merged"}))
        for response in ({"merged": False, "sha": "c" * 40}, {"merged": True, "sha": ""}, {"merged": "true", "sha": "c"},
                         {"merged": True}, None):
            with self.subTest(response=response):
                self.assertIsNone(merged_sha(response))


def check_runs(*states: tuple[str, str | None]) -> dict[str, object]:
    return {"check_runs": [{"name": REQUIRED_CHECK, "status": status, "conclusion": conclusion}
                           for status, conclusion in states]}


class RequiredCheckTest(unittest.TestCase):
    def test_only_a_completed_success_passes(self) -> None:
        cases: tuple[tuple[object, RequiredCheck | None], ...] = (
            (check_runs(), RequiredCheck.PENDING),
            (check_runs(("queued", None)), RequiredCheck.PENDING),
            (check_runs(("completed", "failure"), ("in_progress", None)), RequiredCheck.PENDING),
            (check_runs(("completed", "success")), RequiredCheck.PASSED),
            (check_runs(("completed", "cancelled")), RequiredCheck.FAILED),
            (check_runs(("completed", "skipped")), RequiredCheck.FAILED),
            (check_runs(("completed", "success"), ("completed", "failure")), RequiredCheck.FAILED),
            ({"check_runs": [{"name": "Source feedback", "status": "completed", "conclusion": "success"}]}, None),
            ({}, None),
            (None, None),
        )
        for response, expected in cases:
            with self.subTest(response=response):
                self.assertEqual(expected, required_check(response))

    def wait(self, *responses: object) -> Rejected | None:
        """Answer each read in turn, repeat the last answer, and let the clock advance only by the sleeps."""
        clock = [0.0]
        answers = list(responses)

        def sleep(seconds: float) -> None:
            clock[0] += seconds

        def answer(*_: object) -> object:
            return answers.pop(0) if len(answers) > 1 else answers[0]

        with (mock.patch.object(ship, "github", side_effect=answer),
              mock.patch.object(ship.time, "sleep", sleep), mock.patch.object(ship.time, "monotonic", lambda: clock[0]),
              mock.patch.object(ship, "report")):
            return ship.await_required_check(ROOT, {}, PullRequest(7, "u/7"), BASE)

    def test_the_wait_survives_a_failed_read_and_ends_when_the_check_passes(self) -> None:
        unread = Rejected(Failure.PULL_REQUEST_FAILED, "connection reset")
        self.assertIsNone(self.wait(check_runs(), unread, check_runs(("in_progress", None)), check_runs(("completed", "success"))))

    def test_the_wait_is_bounded(self) -> None:
        unread = Rejected(Failure.PULL_REQUEST_FAILED, "bad credentials")
        self.assertEqual(unread, self.wait(unread))
        stopped = self.wait(check_runs())
        assert stopped is not None
        self.assertEqual(Failure.REQUIRED_CHECK_PENDING, stopped.failure)

    def test_ci_reports_the_required_name_on_a_pull_request(self) -> None:
        workflow = (ROOT / ".github/workflows" / ship.WORKFLOW).read_text()
        self.assertIn(f"github.event_name == 'pull_request' && '{REQUIRED_CHECK}'", workflow)


class PlanTest(unittest.TestCase):
    def test_scope_output_needs_run_or_skip_for_every_check(self) -> None:
        complete = "source=run\nproduct=skip\nportable=run\ndocumentation=skip\nscope=FULL\nplan={}\n"
        self.assertEqual(frozenset({Check.SOURCE, Check.PORTABLE}), selected_checks(complete))
        for broken in (complete.replace("portable=run\n", ""), complete.replace("source=run", "source=maybe")):
            with self.subTest(broken=broken):
                rejected = selected_checks(broken)
                self.assertIsInstance(rejected, Rejected)
                assert isinstance(rejected, Rejected)
                self.assertEqual(Failure.SCOPE_FAILED, rejected.failure)

    def test_plan_mirrors_source_feedback_and_leaves_the_product_to_main(self) -> None:
        source = ("mise", "run", "ci:source", "--affected", "--base", BASE, "--event", "pull_request")
        generated = Step("Generated artifacts", ("mise", "run", "generated"))
        self.assertEqual(
            (generated,
             Step("Host model", ("mise", "run", "ci:host-model")),
             Step("CI decisions", ("mise", "run", "ci:decisions")),
             Step("Go advisories", ("mise", "run", "ci:frontend-vulnerabilities")),
             Step("Composition lint", ("mise", "run", "composed:lint")),
             Step("Composition tests", ("mise", "run", "composed:tests")),
             Step("Offline packaging", ("mise", "run", "ci:portable")),
             Step("Source obligations", source)),
            plan(frozenset({Check.SOURCE, Check.PORTABLE, Check.PRODUCT}), BASE),
        )
        self.assertEqual(
            (generated,
             Step("Host model", ("mise", "run", "ci:host-model")),
             Step("CI decisions", ("mise", "run", "ci:decisions")),
             Step("Documentation", ("mise", "run", "docs:all"))),
            plan(frozenset({Check.DOCUMENTATION}), BASE),
        )

    def test_a_change_to_a_composition_lint_input_runs_the_lint_before_main(self) -> None:
        # 2102e28807 shipped an E501 in the probe; only main's product qualification caught it.
        lint = Step("Composition lint", ("mise", "run", "composed:lint"))
        for path in ("packaging/internal/verification/composed_host_probe.py",
                     "packaging/internal/composition/composed_ci.py",
                     "packaging/tests/test_composition_release.py"):
            with self.subTest(path=path):
                self.assertIn(lint, plan(classify_paths((path,)), BASE))

    def test_host_layout_changes_exercise_the_assembly_command(self) -> None:
        # 1cc763017 moved the Host. The old assembly path escaped source feedback.
        tests = Step("Composition tests", ("mise", "run", "composed:tests"))
        for path in ("kotlin/host/intellij/build.gradle.kts",
                     "packaging/internal/composition/composed_ci.py",
                     "packaging/tests/test_composition_ci.py"):
            with self.subTest(path=path):
                self.assertIn(tests, plan(classify_paths((path,)), BASE))

    def test_the_composition_lint_step_names_a_task_that_runs_ruff_and_pyright(self) -> None:
        tasks = tomllib.loads((ROOT / "config/ci/tasks/composed.toml").read_text())
        commands = " ".join(tasks["composed:lint"]["run"])
        for tool in ("ruff check", "ruff format --check", "pyright"):
            with self.subTest(tool=tool):
                self.assertIn(tool, commands)
        self.assertIn("packaging/internal/verification/composed_host_probe.py", commands)


class KnownFailureTest(unittest.TestCase):
    def test_every_signature_is_text_its_emitter_still_prints(self) -> None:
        for known in KnownFailure:
            with self.subTest(known=known):
                expected = signature(known)
                if expected.emitter is None:
                    self.assertEqual(os.strerror(errno.ENOSPC), expected.literal)
                else:
                    self.assertIn(expected.literal, (ROOT / expected.emitter).read_text())
                self.assertTrue(expected.fix)

    def test_diagnosis_names_each_matching_failure_and_nothing_for_unknown_output(self) -> None:
        output = ("Stale generated public tool artifacts:\nfoo.kt\n"
                  "frontend-check: THIRD_PARTY is not current; run control-go/check notices\n")
        self.assertEqual((KnownFailure.QUERY_PROJECTIONS_STALE, KnownFailure.GO_NOTICES_STALE), diagnose(output))
        self.assertEqual((), diagnose("BUILD FAILED in 3m\n"))

    def test_diagnosis_names_the_refresh_for_each_derived_record_failure(self) -> None:
        cases = (
            ("verification-plan: STALE_GRAPH; run `mise run generated --write verification-graph`",
             KnownFailure.VERIFICATION_GRAPH_STALE, "mise run generated --write verification-graph"),
            ('{"issues":[{"code":"CARRIER_CHANGED","detail":"kotlin/adapters/intellij/relation/A.kt"}]}',
             KnownFailure.SEMANTIC_CARRIER_CHANGED, "mise run semantic-carrier-review"),
            ("Kotlin files exceed the 400-line budget:\n  kotlin/apps/control/A.kt: 401 lines (limit 400)\n",
             KnownFailure.KOTLIN_FILE_TOO_LONG, "mise run module"),
            ('{"findings": [{"condition": "GENERATED_SNAPSHOT_MISMATCH", "identity": "configuration-schema"}]}',
             KnownFailure.CONFIGURATION_SCHEMA_STALE, "packaging/configuration-schema.json"),
        )
        for output, expected, command in cases:
            with self.subTest(expected=expected):
                self.assertEqual((expected,), diagnose(output))
                self.assertIn(command, signature(expected).fix)


FAKE_MISE = """#!/bin/sh
# Records each task with its directory; ci:scope writes the scripted selection.
printf '%s|%s|%s\\n' "$PWD" "$*" "$(test -e junk && echo junk-visible || echo clean)" >> "$SHIP_LOG"
[ "$1" = trust ] && exit 0
if [ "$2" = ci:scope ]; then
  while [ "$#" -gt 0 ]; do
    [ "$1" = --github-output ] && printf '%s' "$SCOPE_OUTPUT" > "$2"
    shift
  done
  exit 0
fi
if [ "$2" = ci:decisions ] && [ -n "${RACE:-}" ] && [ ! -e "$RACE.done" ]; then
  touch "$RACE.done"
  sh "$RACE" || exit 98
fi
if [ "$2" = "${FAIL_TASK:-}" ]; then
  [ -n "${FAIL_OUTPUT:-}" ] && printf 'noise\\n%s\\n' "$FAIL_OUTPUT"
  exit 1
fi
exit 0
"""


class ShipTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory(prefix="kast ship ")
        self.addCleanup(directory.cleanup)
        self.owned = Path(directory.name).resolve()
        commands = self.owned / "bin"
        commands.mkdir()
        self.log = self.owned / "ship.log"
        self.runs = self.owned / "runs.json"
        self.write_runs("success")
        for name, body in {
            "mise": FAKE_MISE,
            "gh": FAKE_GH,
            "docker": "#!/bin/sh\nexit 0\n",
        }.items():
            command = commands / name
            _ = command.write_text(body)
            command.chmod(0o755)
        identity = self.owned / "gitconfig"
        _ = identity.write_text("[user]\n\tname = Fixture\n\temail = fixture@example.invalid\n[init]\n\tdefaultBranch = main\n")
        self.environment = {
            "PATH": str(commands) + os.pathsep + os.defpath,
            "HOME": str(self.owned),
            "XDG_CACHE_HOME": str(self.owned / "cache"),
            "GIT_CONFIG_GLOBAL": str(identity),
            "GIT_CONFIG_NOSYSTEM": "1",
            "GIT_TERMINAL_PROMPT": "0",
            "SHIP_LOG": str(self.log),
            "GH_RUNS": str(self.runs),
            "GH_LOG": str(self.owned / "gh.log"),
            "GH_OPEN": str(self.owned / "open.json"),
            "SCOPE_OUTPUT": "source=run\nproduct=skip\nportable=run\ndocumentation=skip\n",
        }
        self.remote = self.owned / "remote.git"
        self.environment["GH_REMOTE"] = str(self.remote)
        _ = (self.owned / "open.json").write_text("[]")
        self.git(self.owned, "init", "-q", "--bare", str(self.remote))
        self.checkout = self.clone("checkout")
        (self.checkout / ".githooks").mkdir()
        _ = shutil.copy2(ROOT / ".githooks/pre-push", self.checkout / ".githooks/pre-push")
        _ = (self.checkout / ".gitignore").write_text("ignored/\n")
        self.commit(self.checkout, "README", "initial\n", ".githooks/pre-push", ".gitignore")
        self.git(self.checkout, "push", "-q", "--no-verify", "origin", "HEAD:refs/heads/main")
        self.git(self.checkout, "fetch", "-q", "origin")
        self.git(self.checkout, "switch", "-q", "-c", "feature", "--no-track")

    def git(self, directory: Path, *arguments: str, extra: dict[str, str] | None = None) -> str:
        result = subprocess.run(("git", *arguments), cwd=directory, env={**self.environment, **(extra or {})},
                                capture_output=True, text=True, check=False)
        self.assertEqual(0, result.returncode, result.stderr)
        return result.stdout.strip()

    def clone(self, name: str) -> Path:
        path = self.owned / name
        if any(self.remote.joinpath("refs/heads").iterdir()):
            self.git(self.owned, "clone", "-q", str(self.remote), str(path))
        else:
            self.git(self.owned, "init", "-q", str(path))
            self.git(path, "remote", "add", "origin", str(self.remote))
        hook = path / ".git/hooks/pre-push"
        _ = hook.write_text('#!/bin/sh\nexec "$(git rev-parse --show-toplevel)/.githooks/pre-push" "$@"\n')
        hook.chmod(0o755)
        return path

    def commit(self, directory: Path, name: str, text: str, *others: str) -> str:
        _ = (directory / name).write_text(text)
        self.git(directory, "add", name, *others)
        self.git(directory, "commit", "-qm", f"change {name}")
        return self.head(directory)

    def head(self, directory: Path) -> str:
        return self.git(directory, "rev-parse", "HEAD")

    def main_head(self) -> str:
        return self.git(self.owned, "--git-dir", str(self.remote), "rev-parse", "refs/heads/main")

    def write_runs(self, conclusion: str) -> None:
        _ = self.runs.write_text(json.dumps([{"status": "completed", "conclusion": conclusion, "url": "run/1", "headSha": BASE}]))

    def ship(self, *arguments: str, extra: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
        # The host's free space is not under test; a later --minimum-free-gib overrides this one.
        return subprocess.run((sys.executable, str(SHIP), "--minimum-free-gib", "0", *arguments), cwd=self.checkout,
                              env={**self.environment, **(extra or {})}, capture_output=True, text=True, check=False)

    def github_calls(self) -> list[str]:
        log = self.owned / "gh.log"
        return [line for line in log.read_text().splitlines() if not line.startswith("run ")] if log.exists() else []

    def remote_ref(self, name: str) -> str:
        return self.git(self.owned, "--git-dir", str(self.remote), "rev-parse", "--verify", "-q", f"refs/heads/{name}")

    def tasks(self) -> list[tuple[str, str, str]]:
        if not self.log.exists():
            return []
        rows = [line.split("|") for line in self.log.read_text().splitlines()]
        return [(row[0], row[1], row[2]) for row in rows]

    def test_ships_the_rebased_commit_after_its_checks_pass_in_a_clean_worktree(self) -> None:
        other = self.clone("other")
        landed = self.commit(other, "OTHER", "landed meanwhile\n")
        self.git(other, "push", "-q", "--no-verify", "origin", "HEAD:refs/heads/main")
        local = self.commit(self.checkout, "CHANGE", "mine\n")
        _ = (self.checkout / "junk").write_text("untracked\n")
        (self.checkout / "ignored").mkdir()

        shipped = self.ship()

        self.assertEqual(0, shipped.returncode, shipped.stdout + shipped.stderr)
        head = self.main_head()
        self.assertNotEqual(local, head)
        self.assertEqual(landed, self.git(self.checkout, "rev-parse", f"{head}^"))
        self.assertEqual("mine\n", self.git(self.checkout, "show", f"{head}:CHANGE") + "\n")
        self.assertEqual(head, self.head(self.checkout))
        tasks = self.tasks()
        self.assertEqual(
            ["trust --quiet", "run ci:scope", "run generated", "run ci:host-model", "run ci:decisions", "run ci:frontend-vulnerabilities", "run composed:lint", "run composed:tests", "run ci:portable", "run ci:source"],
            [" ".join(task.split()[:2]) for _, task, _ in tasks],
        )
        worktree = {directory for directory, task, _ in tasks if task.startswith("run ")}
        self.assertEqual(1, len(worktree))
        self.assertNotEqual(str(self.checkout), next(iter(worktree)))
        self.assertEqual({"clean"}, {visibility for _, task, visibility in tasks if task.startswith("run ")})
        self.assertIn(f"--base {landed} --head {head}", tasks[1][1])
        self.assertIn(f"--base {landed} --event pull_request", tasks[-1][1])
        self.assertTrue((self.checkout / "junk").exists())

    def test_a_red_main_blocks_every_ship_except_a_repair(self) -> None:
        before = self.main_head()
        fix = self.commit(self.checkout, "FIX", "repair\n")
        for conclusion in ("failure", "cancelled"):
            with self.subTest(conclusion=conclusion):
                self.write_runs(conclusion)
                refused = self.ship()
                self.assertEqual(1, refused.returncode)
                self.assertIn(Failure.MAIN_RED.value, refused.stdout)
                self.assertEqual(before, self.main_head())
                self.assertEqual([], self.tasks())
        repaired = self.ship("--repair")
        self.assertEqual(0, repaired.returncode, repaired.stdout + repaired.stderr)
        self.assertEqual(fix, self.main_head())

    def test_an_unreadable_main_state_blocks_even_a_repair(self) -> None:
        _ = self.runs.write_text("not json")
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        refused = self.ship("--repair")
        self.assertEqual(1, refused.returncode)
        self.assertIn(Failure.MAIN_UNKNOWN.value, refused.stdout)

    def test_a_failed_check_pushes_nothing(self) -> None:
        before = self.main_head()
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        failed = self.ship(extra={"FAIL_TASK": "ci:portable"})
        self.assertEqual(1, failed.returncode)
        self.assertIn(f"{Failure.CHECK_FAILED.value}: Offline packaging", failed.stdout)
        self.assertEqual(before, self.main_head())
        self.assertNotIn("run ci:source", " ".join(task for _, task, _ in self.tasks()))

    def test_a_stale_generated_artifact_fails_first_and_names_its_fix(self) -> None:
        before = self.main_head()
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        failed = self.ship(extra={"FAIL_TASK": "generated",
                                  "FAIL_OUTPUT": "generated: GENERATED_REJECTED installer: exited 1"})
        self.assertEqual(1, failed.returncode)
        self.assertIn(f"{Failure.CHECK_FAILED.value}: Generated artifacts exited 1", failed.stdout)
        self.assertIn(f"{KnownFailure.GENERATED_ARTIFACT.value}: {signature(KnownFailure.GENERATED_ARTIFACT).fix}", failed.stdout)
        self.assertEqual(["trust --quiet", "run ci:scope", "run generated"],
                         [" ".join(task.split()[:2]) for _, task, _ in self.tasks()])
        self.assertEqual(before, self.main_head())
        common = Path(self.git(self.checkout, "rev-parse", "--path-format=absolute", "--git-common-dir"))
        worktree = default_worktree(common, self.environment)
        log = worktree.with_name(worktree.name + ".logs") / "generated-artifacts.log"
        self.assertIn("GENERATED_REJECTED installer", log.read_text())
        self.assertIn(str(log), failed.stdout)

    def test_an_unmatched_failure_says_so_instead_of_guessing(self) -> None:
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        failed = self.ship(extra={"FAIL_TASK": "ci:source", "FAIL_OUTPUT": "BUILD FAILED"})
        self.assertEqual(1, failed.returncode)
        self.assertIn("no known failure matched", failed.stdout)

    def test_a_second_ship_is_refused_while_one_holds_the_worktree(self) -> None:
        before = self.main_head()
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        common = Path(self.git(self.checkout, "rev-parse", "--path-format=absolute", "--git-common-dir"))
        worktree = default_worktree(common, self.environment)
        lock = worktree.with_name(worktree.name + ".lock")
        lock.parent.mkdir(parents=True)
        with lock.open("w") as held:
            fcntl.flock(held, fcntl.LOCK_EX | fcntl.LOCK_NB)
            _ = held.write("4242")
            held.flush()
            refused = self.ship()
        self.assertEqual(1, refused.returncode)
        self.assertIn(f"{Failure.SHIP_RUNNING.value}: ship pid 4242", refused.stdout)
        self.assertEqual([], self.tasks())
        self.assertEqual(before, self.main_head())
        released = self.ship()
        self.assertEqual(0, released.returncode, released.stdout + released.stderr)

    def test_too_little_free_space_fails_before_the_worktree_is_touched(self) -> None:
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        refused = self.ship("--minimum-free-gib", str(1 << 40))
        self.assertEqual(1, refused.returncode)
        self.assertIn(Failure.LOW_DISK.value, refused.stdout)
        self.assertEqual([], self.tasks())
        common = Path(self.git(self.checkout, "rev-parse", "--path-format=absolute", "--git-common-dir"))
        self.assertFalse(default_worktree(common, self.environment).exists())

    def test_the_space_check_counts_space_held_by_an_earlier_ships_outputs_as_free(self) -> None:
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        self.assertEqual(0, self.ship("--check-only").returncode)
        common = Path(self.git(self.checkout, "rev-parse", "--path-format=absolute", "--git-common-dir"))
        worktree = default_worktree(common, self.environment)
        (worktree / "ignored").mkdir()
        _ = (worktree / "ignored/output.bin").write_bytes(b"x" * 4096)
        _ = (worktree / "untracked").write_text("left behind\n")
        _ = self.log.unlink()

        refused = self.ship("--minimum-free-gib", str(1 << 40))

        self.assertEqual(1, refused.returncode)
        self.assertIn(f"{Failure.LOW_DISK.value}:", refused.stdout)
        self.assertIn("after removing ship's own build outputs", refused.stdout)
        self.assertFalse((worktree / "ignored").exists())
        self.assertFalse((worktree / "untracked").exists())
        self.assertTrue((worktree / "README").exists())
        self.assertEqual([], self.tasks())

    def test_a_portable_selection_without_a_container_runtime_fails_before_any_check(self) -> None:
        docker = self.owned / "bin/docker"
        _ = docker.write_text("#!/bin/sh\nexit 1\n")
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        failed = self.ship()
        self.assertEqual(1, failed.returncode)
        self.assertIn(Failure.CONTAINER_UNAVAILABLE.value, failed.stdout)
        self.assertEqual(["trust --quiet", "run ci:scope"], [" ".join(task.split()[:2]) for _, task, _ in self.tasks()])

    def test_main_moving_during_the_checks_rebases_and_checks_again(self) -> None:
        other = self.clone("other")
        race = self.owned / "race.sh"
        _ = race.write_text(
            f'cd "{other}" && echo raced > RACED && git add RACED && git commit -qm raced'
            ' && git push -q --no-verify origin HEAD:refs/heads/main\n'
        )
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        shipped = self.ship(extra={"RACE": str(race)})
        self.assertEqual(0, shipped.returncode, shipped.stdout + shipped.stderr)
        raced = self.git(other, "rev-parse", "HEAD")
        self.assertEqual(raced, self.git(self.checkout, "rev-parse", f"{self.main_head()}^"))
        self.assertEqual(2, [task for _, task, _ in self.tasks()].count("run ci:decisions"))
        self.assertIn("moved", shipped.stdout)

    def test_check_only_runs_the_checks_and_pushes_nothing(self) -> None:
        before = self.main_head()
        self.write_runs("failure")
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        checked = self.ship("--check-only")
        self.assertEqual(0, checked.returncode, checked.stdout + checked.stderr)
        self.assertIn("CHECKED", checked.stdout)
        self.assertEqual(before, self.main_head())

    def test_tracked_changes_and_an_empty_ship_are_refused(self) -> None:
        refused = self.ship()
        self.assertIn(Failure.NOTHING_TO_SHIP.value, refused.stdout)
        _ = (self.checkout / "README").write_text("uncommitted\n")
        refused = self.ship()
        self.assertIn(Failure.DIRTY_TREE.value, refused.stdout)
        self.assertEqual([], self.tasks())

    def test_the_hook_rejects_a_direct_push_to_main_but_not_to_a_branch(self) -> None:
        local = self.commit(self.checkout, "CHANGE", "mine\n")
        direct = subprocess.run(("git", "push", "-q", "origin", "HEAD:refs/heads/main"), cwd=self.checkout,
                                env=self.environment, capture_output=True, text=True, check=False)
        self.assertNotEqual(0, direct.returncode)
        self.assertIn("mise run ship", direct.stderr)
        self.git(self.checkout, "push", "-q", "origin", "HEAD:refs/heads/feature")
        self.assertEqual(local, self.git(self.owned, "--git-dir", str(self.remote), "rev-parse", "refs/heads/feature"))

    def test_a_pull_request_ship_pushes_the_checked_commit_to_its_branch_and_merges_that_head(self) -> None:
        other = self.clone("other")
        landed = self.commit(other, "OTHER", "landed meanwhile\n")
        self.git(other, "push", "-q", "--no-verify", "origin", "HEAD:refs/heads/main")
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        self.git(self.checkout, "push", "-q", "origin", "HEAD:refs/heads/feature")

        shipped = self.ship()

        self.assertEqual(0, shipped.returncode, shipped.stdout + shipped.stderr)
        head = self.remote_ref("feature")
        self.assertEqual(landed, self.git(self.checkout, "rev-parse", f"{head}^"))
        self.assertEqual(head, self.main_head())
        self.assertEqual(head, self.head(self.checkout))
        self.assertIn("https://example.invalid/pull/7", shipped.stdout)
        self.assertEqual("run ci:source", " ".join(self.tasks()[-1][1].split()[:2]))
        listed, created, checks, state, merged = self.github_calls()
        self.assertEqual(f"repos/{{owner}}/{{repo}}/commits/{head}/check-runs?check_name=Pull%20request%20checks&filter=latest&per_page=100", checks)
        self.assertEqual("repos/{owner}/{repo}/pulls/7", state)
        self.assertIn("pulls?state=open&base=main&head={owner}:feature", listed)
        self.assertIn("-X POST -f head=feature -f base=main -f title=change CHANGE", created)
        self.assertEqual(f"-X PUT -f sha={head} -f merge_method=rebase repos/{{owner}}/{{repo}}/pulls/7/merge", merged)

    def test_a_pull_request_ship_reuses_the_open_request_from_its_branch(self) -> None:
        _ = (self.owned / "open.json").write_text(json.dumps([
            {"number": 2, "html_url": "https://example.invalid/pull/2", "head": {"ref": "elsewhere"}},
            {"number": 3, "html_url": "https://example.invalid/pull/3", "head": {"ref": "feature"}},
        ]))
        _ = self.commit(self.checkout, "CHANGE", "mine\n")

        shipped = self.ship()

        self.assertEqual(0, shipped.returncode, shipped.stdout + shipped.stderr)
        calls = self.github_calls()
        self.assertEqual(4, len(calls))
        self.assertTrue(calls[3].endswith("pulls/3/merge"), calls)
        self.assertEqual(self.remote_ref("feature"), self.main_head())

    def test_a_draft_is_refused_at_once_because_ci_never_reports_its_required_check(self) -> None:
        before = self.main_head()
        _ = (self.owned / "open.json").write_text(json.dumps([
            {"number": 3, "html_url": "https://example.invalid/pull/3", "draft": True, "head": {"ref": "feature"}},
        ]))
        _ = self.commit(self.checkout, "CHANGE", "mine\n")

        refused = self.ship()

        self.assertEqual(1, refused.returncode)
        self.assertIn(Failure.PULL_REQUEST_IS_DRAFT.value, refused.stdout)
        self.assertIn("mark it ready for review", refused.stdout)
        self.assertEqual(1, len(self.github_calls()))
        self.assertEqual(before, self.main_head())

    def test_the_merge_waits_until_github_has_computed_mergeability(self) -> None:
        states = self.owned / "states"
        _ = states.write_text("null\n")
        _ = self.commit(self.checkout, "CHANGE", "mine\n")

        shipped = self.ship(extra={"GH_STATES": str(states)})

        self.assertEqual(0, shipped.returncode, shipped.stdout + shipped.stderr)
        calls = self.github_calls()
        self.assertEqual(2, calls.count("repos/{owner}/{repo}/pulls/7"))
        self.assertTrue(calls[-1].endswith("pulls/7/merge"), calls)
        self.assertEqual(self.remote_ref("feature"), self.main_head())

    def test_a_conflicted_request_is_not_merged(self) -> None:
        before = self.main_head()
        states = self.owned / "states"
        _ = states.write_text("false\n")
        _ = self.commit(self.checkout, "CHANGE", "mine\n")

        refused = self.ship(extra={"GH_STATES": str(states)})

        self.assertEqual(1, refused.returncode)
        self.assertIn(Failure.NOT_MERGEABLE.value, refused.stdout)
        self.assertFalse(any(call.endswith("/merge") for call in self.github_calls()))
        self.assertEqual(before, self.main_head())

    def test_a_refused_merge_leaves_the_checked_commit_on_its_open_request(self) -> None:
        before = self.main_head()
        local = self.commit(self.checkout, "CHANGE", "mine\n")

        refused = self.ship(extra={"GH_MERGE_REFUSED": "1"})

        self.assertEqual(1, refused.returncode)
        self.assertIn(Failure.MERGE_REFUSED.value, refused.stdout)
        self.assertIn("https://example.invalid/pull/7", refused.stdout)
        self.assertIn("not permitted", refused.stdout)
        self.assertEqual(local, self.remote_ref("feature"))
        self.assertEqual(before, self.main_head())

    def test_a_failed_pull_request_call_after_the_push_still_moves_the_caller_to_the_pushed_commit(self) -> None:
        other = self.clone("other")
        _ = self.commit(other, "OTHER", "landed meanwhile\n")
        self.git(other, "push", "-q", "--no-verify", "origin", "HEAD:refs/heads/main")
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        self.git(self.checkout, "push", "-q", "origin", "HEAD:refs/heads/feature")
        _ = (self.owned / "open.json").write_text("not json")

        failed = self.ship()

        self.assertEqual(1, failed.returncode)
        self.assertIn(Failure.PULL_REQUEST_FAILED.value, failed.stdout)
        self.assertEqual(self.remote_ref("feature"), self.head(self.checkout))
        _ = (self.owned / "open.json").write_text("[]")
        again = self.ship()
        self.assertEqual(0, again.returncode, again.stdout + again.stderr)

    def test_a_red_required_check_leaves_the_request_open_and_main_unchanged(self) -> None:
        before = self.main_head()
        local = self.commit(self.checkout, "CHANGE", "mine\n")

        refused = self.ship(extra={"GH_CHECK": "failure"})

        self.assertEqual(1, refused.returncode)
        self.assertIn(Failure.REQUIRED_CHECK_FAILED.value, refused.stdout)
        self.assertIn("https://example.invalid/pull/7", refused.stdout)
        self.assertFalse(any(call.endswith("/merge") for call in self.github_calls()))
        self.assertEqual(local, self.remote_ref("feature"))
        self.assertEqual(before, self.main_head())

    def test_a_failed_check_pushes_no_branch_and_opens_no_request(self) -> None:
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        failed = self.ship(extra={"FAIL_TASK": "ci:source"})
        self.assertEqual(1, failed.returncode)
        self.assertIn(Failure.CHECK_FAILED.value, failed.stdout)
        self.assertEqual([], self.github_calls())
        missing = subprocess.run(("git", "--git-dir", str(self.remote), "rev-parse", "--verify", "-q", "refs/heads/feature"),
                                 env=self.environment, capture_output=True, text=True, check=False)
        self.assertNotEqual(0, missing.returncode)

    def test_a_remote_branch_commit_that_head_lacks_is_never_overwritten(self) -> None:
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        self.git(self.checkout, "push", "-q", "origin", "HEAD:refs/heads/feature")
        other = self.clone("other")
        self.git(other, "switch", "-q", "feature")
        foreign = self.commit(other, "FOREIGN", "pushed from another checkout\n")
        self.git(other, "push", "-q", "origin", "HEAD:refs/heads/feature")

        refused = self.ship()

        self.assertEqual(1, refused.returncode)
        self.assertIn(Failure.BRANCH_DIVERGED.value, refused.stdout)
        self.assertEqual(foreign, self.remote_ref("feature"))
        self.assertEqual([], self.tasks())
        self.assertEqual([], self.github_calls())

    def test_a_merge_onto_a_main_that_moved_meanwhile_is_named(self) -> None:
        other = self.clone("other")
        raced = self.commit(other, "RACED", "landed during the merge\n")
        self.git(other, "push", "-q", "origin", "HEAD:refs/heads/race")
        _ = self.commit(self.checkout, "CHANGE", "mine\n")

        moved = self.ship(extra={"GH_MERGE_AS": raced})

        self.assertEqual(0, moved.returncode, moved.stdout + moved.stderr)
        self.assertIn("first check of the integrated tree", moved.stdout)
        self.assertEqual(self.remote_ref("feature"), self.head(self.checkout))

    def test_a_pull_request_needs_a_branch_other_than_main(self) -> None:
        self.git(self.checkout, "switch", "-q", "main")
        _ = self.commit(self.checkout, "CHANGE", "mine\n")
        on_main = self.ship()
        self.git(self.checkout, "switch", "-q", "--detach")
        detached = self.ship()
        for refused in (on_main, detached):
            self.assertEqual(1, refused.returncode)
            self.assertIn(Failure.NO_BRANCH.value, refused.stdout)
        self.assertEqual([], self.tasks())


FAKE_GH = """#!/bin/sh
# `run list` reads the scripted runs; `api` records each call and answers as the REST API does.
[ "$1" = run ] && exec cat "$GH_RUNS"
shift
# One line per call: the body argument holds newlines.
printf '%s' "$*" | tr '\\n' ' ' >> "$GH_LOG"
echo >> "$GH_LOG"
case "$*" in
  *"pulls?state=open"*) exec cat "$GH_OPEN" ;;
  "repos/{owner}/{repo}/commits/"*"/check-runs?"*)
    printf '{"check_runs": [{"name": "Pull request checks", "status": "completed", "conclusion": "%s"}]}' "${GH_CHECK:-success}" ;;
  "repos/{owner}/{repo}/pulls/"*)
    # Each answer in GH_STATES is used once; after them, GitHub reports the branch head as mergeable.
    head=$(git --git-dir "$GH_REMOTE" rev-parse "refs/heads/${GH_BRANCH:-feature}")
    if [ -s "${GH_STATES:-/nonexistent}" ]; then
      state=$(head -n 1 "$GH_STATES"); sed -i 1d "$GH_STATES"
    else
      state=true
    fi
    printf '{"mergeable": %s, "head": {"sha": "%s"}}' "$state" "$head"
    exit 0 ;;
  "-X POST "*) printf '{"number": 7, "html_url": "https://example.invalid/pull/7"}' ;;
  "-X PUT "*"/merge")
    if [ -n "${GH_MERGE_REFUSED:-}" ]; then
      echo 'Write access to this GitHub API path is not permitted through this proxy.' >&2
      exit 1
    fi
    sha=${GH_MERGE_AS:-${4#sha=}}
    git --git-dir "$GH_REMOTE" update-ref refs/heads/main "$sha"
    printf '{"merged": true, "sha": "%s", "message": "Pull Request successfully merged"}' "$sha" ;;
  *) echo "unexpected gh api $*" >&2; exit 97 ;;
esac
"""


if __name__ == "__main__":
    _ = unittest.main()
