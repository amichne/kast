#!/usr/bin/env python3
"""Ship committed work straight to main once the pull-request checks pass on a clean checkout.

`ci:scope` selects the checks from the rebased diff exactly as CI does for a pull request, and
they are the checks `Source feedback` requires. They run in a dedicated detached worktree, so
uncommitted, untracked, and ignored files in the caller's checkout cannot change the result.
Product qualification stays on main: the push starts the complete CI run there, and while main's
latest completed run is not green, only a `--repair` ship may land.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import subprocess
import sys
import tempfile
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import cast

from validation_scope import Check

REMOTE = "origin"
TRUNK = "main"
WORKFLOW = "ci.yml"
ATTEMPTS = 3
# .githooks/pre-push admits a push to main only for the commit named here.
SHIP_COMMIT = "KAST_SHIP_COMMIT"


class Health(str, Enum):
    GREEN = "GREEN"
    RED = "RED"
    UNKNOWN = "UNKNOWN"


class Failure(str, Enum):
    DIRTY_TREE = "DIRTY_TREE"
    NOTHING_TO_SHIP = "NOTHING_TO_SHIP"
    MAIN_RED = "MAIN_RED"
    MAIN_UNKNOWN = "MAIN_UNKNOWN"
    WORKTREE_REJECTED = "WORKTREE_REJECTED"
    REBASE_CONFLICT = "REBASE_CONFLICT"
    SCOPE_FAILED = "SCOPE_FAILED"
    CONTAINER_UNAVAILABLE = "CONTAINER_UNAVAILABLE"
    CHECK_FAILED = "CHECK_FAILED"
    PUSH_REJECTED = "PUSH_REJECTED"
    MAIN_KEPT_MOVING = "MAIN_KEPT_MOVING"
    GIT_FAILED = "GIT_FAILED"


@dataclass(frozen=True)
class MainState:
    health: Health
    run: str


@dataclass(frozen=True)
class Step:
    name: str
    command: tuple[str, ...]


@dataclass(frozen=True)
class Rejected:
    failure: Failure
    detail: str


def main_state(runs: object) -> MainState:
    """Read `gh run list` rows, newest first. Only a completed success is green."""
    if not isinstance(runs, list):
        return MainState(Health.UNKNOWN, "")
    for row in cast(list[object], runs):
        if not isinstance(row, dict):
            return MainState(Health.UNKNOWN, "")
        fields = cast(dict[str, object], row)
        if fields.get("status") != "completed":
            continue
        url = fields.get("url")
        run = url if isinstance(url, str) else ""
        return MainState(Health.GREEN if fields.get("conclusion") == "success" else Health.RED, run)
    return MainState(Health.UNKNOWN, "")


def selected_checks(outputs: str) -> frozenset[Check] | Rejected:
    """Read the `ci:scope` output file; every check needs an explicit run or skip."""
    values: dict[str, str] = {}
    for line in outputs.splitlines():
        key, separator, value = line.partition("=")
        if separator and key in {check.value for check in Check}:
            values[key] = value
    if any(values.get(check.value) not in {"run", "skip"} for check in Check):
        return Rejected(Failure.SCOPE_FAILED, "ci:scope did not select run or skip for every check")
    return frozenset(check for check in Check if values[check.value] == "run")


def plan(selected: frozenset[Check], base: str) -> tuple[Step, ...]:
    """The `Source feedback` jobs for this selection, cheapest first. Product checks run on main."""
    steps = [Step("CI decisions", ("mise", "run", "ci:decisions"))]
    if Check.DOCUMENTATION in selected:
        steps.append(Step("Documentation", ("mise", "run", "docs:all")))
    if Check.SOURCE in selected:
        steps.append(Step("Go advisories", ("mise", "run", "ci:frontend-vulnerabilities")))
    if Check.PORTABLE in selected:
        steps.append(Step("Offline packaging", ("mise", "run", "ci:portable")))
    if Check.SOURCE in selected:
        steps.append(
            Step(
                "Source obligations",
                ("mise", "run", "ci:source", "--affected", "--base", base, "--event", "pull_request"),
            )
        )
    return tuple(steps)


def default_worktree(common_directory: Path, environment: Mapping[str, str]) -> Path:
    cache = Path(environment.get("XDG_CACHE_HOME") or Path.home() / ".cache")
    identity = hashlib.sha256(str(common_directory).encode()).hexdigest()[:12]
    return cache / "kast" / "ship" / identity


class Git:
    def __init__(self, directory: Path, environment: Mapping[str, str]) -> None:
        self.directory = directory
        self.environment = dict(environment)

    def run(self, *arguments: str, extra: Mapping[str, str] | None = None) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ("git", *arguments),
            cwd=self.directory,
            env={**self.environment, **(extra or {})},
            capture_output=True,
            text=True,
            check=False,
        )

    def value(self, *arguments: str) -> str | Rejected:
        result = self.run(*arguments)
        if result.returncode:
            return Rejected(Failure.GIT_FAILED, f"git {' '.join(arguments)}: {result.stderr.strip()}")
        return result.stdout.strip()


def report(message: str) -> None:
    print(f"ship: {message}", flush=True)


def fetch(git: Git) -> str | Rejected:
    fetched = git.run("fetch", "-q", REMOTE, f"+refs/heads/{TRUNK}:refs/remotes/{REMOTE}/{TRUNK}")
    if fetched.returncode:
        return Rejected(Failure.GIT_FAILED, f"fetch {REMOTE} {TRUNK}: {fetched.stderr.strip()}")
    return git.value("rev-parse", f"refs/remotes/{REMOTE}/{TRUNK}^{{commit}}")


def observe_main(root: Path, environment: Mapping[str, str]) -> MainState:
    command = (
        "gh", "run", "list", "--workflow", WORKFLOW, "--branch", TRUNK, "--event", "push",
        "--limit", "20", "--json", "status,conclusion,headSha,url",
    )
    try:
        listed = subprocess.run(command, cwd=root, env=dict(environment), capture_output=True, text=True, check=False)
        rows: object = json.loads(listed.stdout) if listed.returncode == 0 else None
    except (OSError, ValueError):
        rows = None
    return main_state(rows)


def prepare_worktree(git: Git, path: Path, start: str) -> Git | Rejected:
    common = git.value("rev-parse", "--path-format=absolute", "--git-common-dir")
    if isinstance(common, Rejected):
        return common
    if not path.exists():
        path.parent.mkdir(parents=True, exist_ok=True)
        added = git.run("worktree", "add", "-q", "--detach", str(path), start)
        if added.returncode:
            return Rejected(Failure.WORKTREE_REJECTED, added.stderr.strip())
        # mise trusts configuration by path; this worktree holds the caller's own commits.
        subprocess.run(("mise", "trust", "--quiet", str(path)), env=git.environment, capture_output=True, check=False)
    worktree = Git(path, git.environment)
    owner = worktree.value("rev-parse", "--path-format=absolute", "--git-common-dir")
    if isinstance(owner, Rejected) or owner != common or (path / ".git").is_dir():
        return Rejected(Failure.WORKTREE_REJECTED, f"{path} is not a worktree of this repository")
    return worktree


def rebase(worktree: Git, start: str, base: str) -> str | Rejected:
    for arguments in (("checkout", "-q", "--detach", start), ("reset", "-q", "--hard", start), ("clean", "-q", "-ffdx")):
        result = worktree.run(*arguments)
        if result.returncode:
            return Rejected(Failure.GIT_FAILED, f"git {' '.join(arguments)}: {result.stderr.strip()}")
    rebased = worktree.run("rebase", "-q", base)
    if rebased.returncode:
        _ = worktree.run("rebase", "--abort")
        return Rejected(Failure.REBASE_CONFLICT, f"rebase onto {base[:12]} failed; rebase locally and ship again")
    return worktree.value("rev-parse", "HEAD")


def scope(worktree: Git, base: str, head: str) -> frozenset[Check] | Rejected:
    with tempfile.TemporaryDirectory(prefix="kast-ship-") as directory:
        output = Path(directory) / "scope"
        output.touch()
        environment = {key: value for key, value in worktree.environment.items() if key != "GITHUB_HEAD_REF"}
        selected = subprocess.run(
            ("mise", "run", "ci:scope", "--event", "pull_request", "--base", base, "--head", head,
             "--github-output", str(output)),
            cwd=worktree.directory,
            env=environment,
            check=False,
        )
        if selected.returncode:
            return Rejected(Failure.SCOPE_FAILED, f"ci:scope exited {selected.returncode}")
        return selected_checks(output.read_text())


def container_ready(environment: Mapping[str, str]) -> bool:
    try:
        probe = subprocess.run(("docker", "info"), env=dict(environment), capture_output=True, timeout=60, check=False)
    except (OSError, subprocess.TimeoutExpired):
        return False
    return probe.returncode == 0


def verify(worktree: Git, steps: Sequence[Step]) -> Rejected | None:
    for step in steps:
        report(f"running {step.name}: {' '.join(step.command)}")
        result = subprocess.run(step.command, cwd=worktree.directory, env=worktree.environment, check=False)
        if result.returncode:
            return Rejected(Failure.CHECK_FAILED, f"{step.name} exited {result.returncode}")
    return None


def ship(root: Path, worktree_path: Path | None, repair: bool, check_only: bool,
         environment: Mapping[str, str]) -> str | Rejected:
    git = Git(root, environment)
    dirty = git.value("status", "--porcelain", "--untracked-files=no")
    if isinstance(dirty, Rejected):
        return dirty
    if dirty:
        return Rejected(Failure.DIRTY_TREE, "commit or stash tracked changes; only committed work ships")
    start = git.value("rev-parse", "HEAD^{commit}")
    if isinstance(start, Rejected):
        return start
    base = fetch(git)
    if isinstance(base, Rejected):
        return base
    ahead = git.value("rev-list", "--count", f"{base}..{start}")
    if isinstance(ahead, Rejected):
        return ahead
    if ahead == "0":
        return Rejected(Failure.NOTHING_TO_SHIP, f"HEAD has no commits that {REMOTE}/{TRUNK} lacks")
    if not check_only:
        state = observe_main(root, environment)
        if state.health is Health.UNKNOWN:
            return Rejected(Failure.MAIN_UNKNOWN, "no completed CI run on main could be read with gh")
        if state.health is Health.RED and not repair:
            return Rejected(Failure.MAIN_RED, f"main is red ({state.run}); ship its fix with --repair")
        report(f"main is {state.health.value.lower()}")
    common = git.value("rev-parse", "--path-format=absolute", "--git-common-dir")
    if isinstance(common, Rejected):
        return common
    worktree = prepare_worktree(git, worktree_path or default_worktree(Path(common), environment), start)
    if isinstance(worktree, Rejected):
        return worktree
    for attempt in range(1, ATTEMPTS + 1):
        head = rebase(worktree, start, base)
        if isinstance(head, Rejected):
            return head
        if head == base:
            return Rejected(Failure.NOTHING_TO_SHIP, f"every commit is already on {REMOTE}/{TRUNK}")
        report(f"attempt {attempt}: {head[:12]} on {REMOTE}/{TRUNK} {base[:12]} in {worktree.directory}")
        selected = scope(worktree, base, head)
        if isinstance(selected, Rejected):
            return selected
        steps = plan(selected, base)
        if Check.PORTABLE in selected and not container_ready(environment):
            return Rejected(Failure.CONTAINER_UNAVAILABLE, "ci:portable needs a running container runtime, such as `colima start`")
        failed = verify(worktree, steps)
        if failed is not None:
            return failed
        if check_only:
            return head
        pushed = worktree.run("push", "-q", REMOTE, f"{head}:refs/heads/{TRUNK}", extra={SHIP_COMMIT: head})
        if pushed.returncode == 0:
            if git.value("rev-parse", "HEAD") == start and git.value("status", "--porcelain", "--untracked-files=no") == "":
                _ = git.run("reset", "-q", "--keep", head)
            return head
        moved = fetch(git)
        if isinstance(moved, Rejected):
            return moved
        if moved == base:
            return Rejected(Failure.PUSH_REJECTED, pushed.stderr.strip())
        report(f"{REMOTE}/{TRUNK} moved to {moved[:12]}; rebasing and checking again")
        base = moved
    return Rejected(Failure.MAIN_KEPT_MOVING, f"{REMOTE}/{TRUNK} moved during {ATTEMPTS} attempts")


def main(arguments: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repair", action="store_true", help="land a fix while main's latest completed CI run is not green")
    parser.add_argument("--check-only", action="store_true", help="run the checks on the rebased commit without pushing")
    parser.add_argument("--worktree", type=Path, help="worktree for the checks; defaults to a per-repository cache path")
    args = parser.parse_args(arguments)
    environment = dict(os.environ)
    top = subprocess.run(("git", "rev-parse", "--show-toplevel"), capture_output=True, text=True, check=False)
    if top.returncode:
        report(f"{Failure.GIT_FAILED.value}: not inside a Git checkout")
        return 1
    outcome = ship(Path(top.stdout.strip()), args.worktree, args.repair, args.check_only, environment)
    if isinstance(outcome, Rejected):
        report(f"{outcome.failure.value}: {outcome.detail}")
        return 1
    if args.check_only:
        report(f"CHECKED {outcome}; nothing was pushed")
    else:
        report(f"SHIPPED {outcome} to {TRUNK}; its CI run qualifies the product")
    return 0


if __name__ == "__main__":
    sys.exit(main())
