"""`mise run ship` lands only checked, rebased commits on main, and only while main is green."""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from ship import Failure, Health, MainState, Rejected, Step, main_state, plan, selected_checks
from validation_scope import Check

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
        self.assertEqual(
            (Step("CI decisions", ("mise", "run", "ci:decisions")),
             Step("Go advisories", ("mise", "run", "ci:frontend-vulnerabilities")),
             Step("Offline packaging", ("mise", "run", "ci:portable")),
             Step("Source obligations", source)),
            plan(frozenset({Check.SOURCE, Check.PORTABLE, Check.PRODUCT}), BASE),
        )
        self.assertEqual(
            (Step("CI decisions", ("mise", "run", "ci:decisions")),
             Step("Documentation", ("mise", "run", "docs:all"))),
            plan(frozenset({Check.DOCUMENTATION}), BASE),
        )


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
[ "$2" = "${FAIL_TASK:-}" ] && exit 1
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
            "gh": '#!/bin/sh\ncat "$GH_RUNS"\n',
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
            "SCOPE_OUTPUT": "source=run\nproduct=skip\nportable=run\ndocumentation=skip\n",
        }
        self.remote = self.owned / "remote.git"
        self.git(self.owned, "init", "-q", "--bare", str(self.remote))
        self.checkout = self.clone("checkout")
        (self.checkout / ".githooks").mkdir()
        _ = shutil.copy2(ROOT / ".githooks/pre-push", self.checkout / ".githooks/pre-push")
        _ = (self.checkout / ".gitignore").write_text("ignored/\n")
        self.commit(self.checkout, "README", "initial\n", ".githooks/pre-push", ".gitignore")
        self.git(self.checkout, "push", "-q", "origin", "HEAD:refs/heads/main", extra={"KAST_SHIP_COMMIT": self.head(self.checkout)})
        self.git(self.checkout, "fetch", "-q", "origin")
        self.git(self.checkout, "branch", "-q", "--set-upstream-to=origin/main")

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
        return subprocess.run((sys.executable, str(SHIP), *arguments), cwd=self.checkout,
                              env={**self.environment, **(extra or {})}, capture_output=True, text=True, check=False)

    def tasks(self) -> list[tuple[str, str, str]]:
        if not self.log.exists():
            return []
        rows = [line.split("|") for line in self.log.read_text().splitlines()]
        return [(row[0], row[1], row[2]) for row in rows]

    def test_ships_the_rebased_commit_after_its_checks_pass_in_a_clean_worktree(self) -> None:
        other = self.clone("other")
        landed = self.commit(other, "OTHER", "landed meanwhile\n")
        self.git(other, "push", "-q", "origin", "HEAD:refs/heads/main", extra={"KAST_SHIP_COMMIT": landed})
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
            ["trust --quiet", "run ci:scope", "run ci:decisions", "run ci:frontend-vulnerabilities", "run ci:portable", "run ci:source"],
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
            ' && KAST_SHIP_COMMIT=$(git rev-parse HEAD) git push -q origin HEAD:refs/heads/main\n'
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
        forged = subprocess.run(("git", "push", "-q", "origin", "HEAD:refs/heads/main"), cwd=self.checkout,
                                env={**self.environment, "KAST_SHIP_COMMIT": "c" * 40},
                                capture_output=True, text=True, check=False)
        self.assertNotEqual(0, forged.returncode)
        self.git(self.checkout, "push", "-q", "origin", "HEAD:refs/heads/feature")
        self.assertEqual(local, self.git(self.owned, "--git-dir", str(self.remote), "rev-parse", "refs/heads/feature"))


if __name__ == "__main__":
    _ = unittest.main()
