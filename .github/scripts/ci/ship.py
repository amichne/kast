#!/usr/bin/env python3
"""Ship committed work to main through a pull request, once its checks pass here and in CI.

`ci:scope` selects the checks from the rebased diff exactly as CI does for a pull request, and
they are the checks `Source feedback` requires. They run in a dedicated detached worktree, so
uncommitted, untracked, and ignored files in the caller's checkout cannot change the result.
Product qualification stays on main: the merge starts the complete CI run there, and while main's
latest completed run is not green, only a `--repair` ship may land.

The ruleset on main refuses a commit without a green `Pull request checks`. So the script pushes
the checked commit to the current branch, opens or reuses its pull request, waits for that check,
and merges with the REST API at that exact head.

Ships share one worktree, so a lock admits one at a time. Each step's output also goes to a log
beside the worktree; a failed step is matched against the known failures below to name its fix.
"""

from __future__ import annotations

import argparse
import fcntl
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
from collections.abc import Iterator, Mapping, Sequence
from contextlib import contextmanager
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import assert_never, cast

from validation_scope import Check

REMOTE = "origin"
TRUNK = "main"
WORKFLOW = "ci.yml"
ATTEMPTS = 3
# The `required` job in ci.yml reports this name on a pull request, and the ruleset on main requires it.
REQUIRED_CHECK = "Pull request checks"
# The same floor as `mise run ci:storage`; a Gradle build below it can fill the disk mid-check.
MINIMUM_FREE_GIB = 8
# Rebase keeps each checked commit as its own commit on main.
MERGE_METHOD = "rebase"
# GitHub computes a pull request's mergeability after each push; until then a merge answers 405.
MERGEABILITY_POLLS = 30
MERGEABILITY_INTERVAL_SECONDS = 2
# A cold build cache takes CI about 35 minutes, and its longest job may run for 60.
CI_DEADLINE_SECONDS = 90 * 60
CI_INTERVAL_SECONDS = 30
# One failed read must not end a long wait; this many in a row do.
CI_FAILED_READS = 5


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
    MAIN_KEPT_MOVING = "MAIN_KEPT_MOVING"
    GIT_FAILED = "GIT_FAILED"
    SHIP_RUNNING = "SHIP_RUNNING"
    LOW_DISK = "LOW_DISK"
    NO_BRANCH = "NO_BRANCH"
    BRANCH_PUSH_REJECTED = "BRANCH_PUSH_REJECTED"
    PULL_REQUEST_FAILED = "PULL_REQUEST_FAILED"
    PULL_REQUEST_IS_DRAFT = "PULL_REQUEST_IS_DRAFT"
    MERGE_REFUSED = "MERGE_REFUSED"
    BRANCH_DIVERGED = "BRANCH_DIVERGED"
    NOT_MERGEABLE = "NOT_MERGEABLE"
    REQUIRED_CHECK_FAILED = "REQUIRED_CHECK_FAILED"
    REQUIRED_CHECK_PENDING = "REQUIRED_CHECK_PENDING"


class KnownFailure(Enum):
    """A recurring check failure with a known fix. Add one per newly seen failure, with its test."""

    GENERATED_ARTIFACT = "GENERATED_ARTIFACT"
    QUERY_PROJECTIONS_STALE = "QUERY_PROJECTIONS_STALE"
    GO_NOTICES_STALE = "GO_NOTICES_STALE"
    VERIFICATION_GRAPH_STALE = "VERIFICATION_GRAPH_STALE"
    SEMANTIC_CARRIER_CHANGED = "SEMANTIC_CARRIER_CHANGED"
    KOTLIN_FILE_TOO_LONG = "KOTLIN_FILE_TOO_LONG"
    CONFIGURATION_SCHEMA_STALE = "CONFIGURATION_SCHEMA_STALE"
    DISK_FULL = "DISK_FULL"


@dataclass(frozen=True)
class Signature:
    """`literal` is what `emitter` prints, or the operating system's message when it is None.

    The test reads each emitter, so a reworded message fails it instead of going unmatched.
    """

    emitter: str | None
    literal: str
    fix: str


def signature(known: KnownFailure) -> Signature:
    match known:
        case KnownFailure.GENERATED_ARTIFACT:
            return Signature(".github/scripts/ci/generated.py", "GENERATED_REJECTED",
                             "edit the source it names, run `mise run generated --write`, commit, and ship again")
        case KnownFailure.QUERY_PROJECTIONS_STALE:
            return Signature("packaging/internal/query/generate-public-query.py", "Stale generated public tool artifacts:",
                             "edit tools.schema.json, run `mise run generated --write query-projections`, and commit")
        case KnownFailure.GO_NOTICES_STALE:
            return Signature("control-go/check", "is not current; run control-go/check notices",
                             "run `mise run frontend-notices` and commit")
        case KnownFailure.VERIFICATION_GRAPH_STALE:
            return Signature(".github/scripts/ci/verification_plan.py", "STALE_GRAPH",
                             "run `mise run generated --write verification-graph`, review the diff, and commit")
        case KnownFailure.SEMANTIC_CARRIER_CHANGED:
            return Signature("config/kotlin-semantic-coverage/tooling/inventory.py", "CARRIER_CHANGED",
                             "review each carrier change the check names, then record it with "
                             "`mise run semantic-carrier-review <artifact>...` and commit")
        case KnownFailure.KOTLIN_FILE_TOO_LONG:
            return Signature("build-logic/src/main/kotlin/conventions/KotlinFileLengthTask.kt", "Kotlin files exceed the",
                             "split a real semantic unit, then run `mise run module :<module>` before ship")
        case KnownFailure.CONFIGURATION_SCHEMA_STALE:
            return Signature("packaging/internal/configuration/configuration_ingress.py", "GENERATED_SNAPSHOT_MISMATCH",
                             "run `mise run gradle :cli:generateConfigurationCatalogue`, copy "
                             "kotlin/apps/control/build/generated/configuration/configuration-schema.json over "
                             "packaging/configuration-schema.json, and commit")
        case KnownFailure.DISK_FULL:
            return Signature(None, "No space left on device",
                             "free disk space: `mise run gradle --stop`, then remove old worktrees and build outputs")


def diagnose(output: str) -> tuple[KnownFailure, ...]:
    return tuple(known for known in KnownFailure if signature(known).literal in output)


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


@dataclass(frozen=True)
class Branch:
    """A branch other than the trunk, which a pull request can merge from."""

    name: str


def branch(name: str) -> Branch | Rejected:
    if not name:
        return Rejected(Failure.NO_BRANCH, "HEAD is detached; check out the branch that the pull request comes from")
    if name == TRUNK:
        return Rejected(Failure.NO_BRANCH, f"HEAD is on {TRUNK}; a pull request needs another branch")
    return Branch(name)


@dataclass(frozen=True)
class CheckOnly:
    """Run the checks and land nothing."""


@dataclass(frozen=True)
class ThroughPullRequest:
    """Push the checked commit to `branch`, then merge its pull request at that head."""

    branch: Branch


Landing = CheckOnly | ThroughPullRequest


@dataclass(frozen=True)
class BranchAbsent:
    """The remote has no such branch; the push must create it."""


@dataclass(frozen=True)
class BranchAt:
    """The remote branch held `sha`, an ancestor of the commits that ship replays."""

    sha: str


Lease = BranchAbsent | BranchAt


@dataclass(frozen=True)
class LeasedPullRequest:
    """A pull-request landing whose branch may be replaced only from the value read before the checks."""

    branch: Branch
    lease: Lease


Route = CheckOnly | LeasedPullRequest


@dataclass(frozen=True)
class PullRequest:
    number: int
    url: str


@dataclass(frozen=True)
class Checked:
    head: str


@dataclass(frozen=True)
class Merged:
    """Main holds the checked tree on the checked base."""

    head: str
    merged: str
    request: PullRequest


@dataclass(frozen=True)
class MergedOnMovedBase:
    """Main moved after the checks began, so only its own CI run checks the integrated tree."""

    head: str
    merged: str
    request: PullRequest


Landed = Merged | MergedOnMovedBase
Outcome = Checked | Landed


def pull_request(row: object) -> PullRequest | None:
    """Read one pull request object of the REST API; anything without a number and URL is not one."""
    if not isinstance(row, dict):
        return None
    fields = cast(dict[str, object], row)
    number, url = fields.get("number"), fields.get("html_url")
    if isinstance(number, int) and not isinstance(number, bool) and isinstance(url, str):
        return PullRequest(number, url)
    return None


class Mergeability(Enum):
    COMPUTING = "COMPUTING"
    MERGEABLE = "MERGEABLE"
    CONFLICTED = "CONFLICTED"


def mergeability(response: object, head: str) -> Mergeability | None:
    """Read one pull request; GitHub's answer for an older head says nothing about `head`."""
    if not isinstance(response, dict):
        return None
    fields = cast(dict[str, object], response)
    branch = fields.get("head")
    sha = cast(dict[str, object], branch).get("sha") if isinstance(branch, dict) else None
    if not isinstance(sha, str):
        return None
    if sha != head:
        return Mergeability.COMPUTING
    value = fields.get("mergeable")
    if value is None:
        return Mergeability.COMPUTING
    if value is True:
        return Mergeability.MERGEABLE
    if value is False:
        return Mergeability.CONFLICTED
    return None


class RequiredCheck(Enum):
    PENDING = "PENDING"
    PASSED = "PASSED"
    FAILED = "FAILED"


def required_check(response: object) -> RequiredCheck | None:
    """Read the newest runs of the required check for one commit; no run yet means that CI has not reported."""
    if not isinstance(response, dict):
        return None
    runs = cast(dict[str, object], response).get("check_runs")
    if not isinstance(runs, list):
        return None
    states: set[RequiredCheck] = set()
    for run in cast(list[object], runs):
        if not isinstance(run, dict):
            return None
        fields = cast(dict[str, object], run)
        if fields.get("name") != REQUIRED_CHECK:
            return None
        if fields.get("status") != "completed":
            states.add(RequiredCheck.PENDING)
        elif fields.get("conclusion") == "success":
            states.add(RequiredCheck.PASSED)
        else:
            states.add(RequiredCheck.FAILED)
    if not states or RequiredCheck.PENDING in states:
        return RequiredCheck.PENDING
    return RequiredCheck.FAILED if RequiredCheck.FAILED in states else RequiredCheck.PASSED


def merged_sha(response: object) -> str | None:
    """Read the merge response; only `merged: true` with a commit SHA is a merge."""
    if not isinstance(response, dict):
        return None
    fields = cast(dict[str, object], response)
    sha = fields.get("sha")
    return sha if fields.get("merged") is True and isinstance(sha, str) and sha else None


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
    steps = [Step("Generated artifacts", ("mise", "run", "generated")),
             Step("Host model", ("mise", "run", "ci:host-model")), Step("CI decisions", ("mise", "run", "ci:decisions"))]
    if Check.DOCUMENTATION in selected:
        steps.append(Step("Documentation", ("mise", "run", "docs:all")))
    if Check.SOURCE in selected:
        steps.append(Step("Go advisories", ("mise", "run", "ci:frontend-vulnerabilities")))
        steps.append(Step("Composition lint", ("mise", "run", "composed:lint")))
        steps.append(Step("Composition tests", ("mise", "run", "composed:tests")))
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

    def run(self, *arguments: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ("git", *arguments),
            cwd=self.directory,
            env=dict(self.environment),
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


def github(root: Path, environment: Mapping[str, str], *arguments: str) -> object | Rejected:
    """Call the REST API through `gh api`; `{owner}/{repo}` resolve from the checkout's remote."""
    try:
        called = subprocess.run(("gh", "api", *arguments), cwd=root, env=dict(environment),
                                capture_output=True, text=True, check=False)
    except OSError as error:
        return Rejected(Failure.PULL_REQUEST_FAILED, f"cannot start gh: {error}")
    if called.returncode:
        return Rejected(Failure.PULL_REQUEST_FAILED, f"gh api {arguments[-1]}: {(called.stderr or called.stdout).strip()}")
    try:
        return cast(object, json.loads(called.stdout))
    except ValueError:
        return Rejected(Failure.PULL_REQUEST_FAILED, f"gh api {arguments[-1]} did not return JSON")


def lease(git: Git, target: Branch, start: str) -> Lease | Rejected:
    """Read the remote branch once, before the checks; only history that `start` holds may be replaced."""
    ref = f"refs/heads/{target.name}"
    listed = git.value("ls-remote", REMOTE, ref)
    if isinstance(listed, Rejected):
        return listed
    if not listed:
        return BranchAbsent()
    remote = listed.split()[0]
    tracking = f"refs/remotes/{REMOTE}/{target.name}"
    fetched = git.run("fetch", "-q", REMOTE, f"+{ref}:{tracking}")
    if fetched.returncode:
        return Rejected(Failure.GIT_FAILED, f"fetch {REMOTE} {target.name}: {fetched.stderr.strip()}")
    if git.value("rev-parse", f"{tracking}^{{commit}}") != remote:
        return Rejected(Failure.BRANCH_DIVERGED, f"{REMOTE}/{target.name} moved while ship read it; ship again")
    contained = git.run("merge-base", "--is-ancestor", remote, start)
    match contained.returncode:
        case 0:
            return BranchAt(remote)
        case 1:
            return Rejected(Failure.BRANCH_DIVERGED, f"{REMOTE}/{target.name} holds {remote[:12]}, which HEAD lacks; "
                                                     "merge or rebase it locally, then ship again")
        case code:
            return Rejected(Failure.GIT_FAILED, f"git merge-base --is-ancestor exited {code}: {contained.stderr.strip()}")


def push_branch(worktree: Git, head: str, target: Branch, held: Lease) -> Rejected | None:
    """Move the remote branch to the checked commit, only from the value that the lease read."""
    ref = f"refs/heads/{target.name}"
    match held:
        case BranchAbsent():
            expected = ""
        case BranchAt(sha=sha):
            expected = sha
    pushed = worktree.run("push", "-q", f"--force-with-lease={ref}:{expected}", REMOTE, f"{head}:{ref}")
    if pushed.returncode:
        return Rejected(Failure.BRANCH_PUSH_REJECTED, pushed.stderr.strip())
    return None


def merged_onto(git: Git, base: str, head: str, merged: str, request: PullRequest) -> Landed | Rejected:
    """Tell whether main received the checked tree on the checked base, or a rebase onto a newer main.

    The ruleset does not require a branch to be current, and the merge API guards only the head.
    So a main that moved while CI ran is not a failure, but the caller must hear of it.
    """
    landed = fetch(git)
    if isinstance(landed, Rejected):
        return landed
    count = git.value("rev-list", "--count", f"{base}..{head}")
    if isinstance(count, Rejected):
        return count
    parent = git.value("rev-parse", f"{merged}~{count}^{{commit}}")
    trees = (git.value("rev-parse", f"{merged}^{{tree}}"), git.value("rev-parse", f"{head}^{{tree}}"))
    if parent == base and trees[0] == trees[1] and not isinstance(trees[0], Rejected):
        return Merged(head, merged, request)
    return MergedOnMovedBase(head, merged, request)


def open_pull_request(root: Path, environment: Mapping[str, str], target: Branch, title: str,
                      body: str) -> PullRequest | Rejected:
    """Reuse the open pull request from the branch, or open one against the trunk."""
    # `head=OWNER:BRANCH` admits only pull requests from this repository, not a fork's branch of the same name.
    listed = github(root, environment,
                    f"repos/{{owner}}/{{repo}}/pulls?state=open&base={TRUNK}&head={{owner}}:{target.name}&per_page=100")
    if isinstance(listed, Rejected):
        return listed
    if not isinstance(listed, list):
        return Rejected(Failure.PULL_REQUEST_FAILED, "the pull request list is not a JSON array")
    for row in cast(list[object], listed):
        fields = cast(dict[str, object], row) if isinstance(row, dict) else {}
        head = fields.get("head")
        ref = cast(dict[str, object], head).get("ref") if isinstance(head, dict) else None
        if ref == target.name:
            found = pull_request(fields)
            if found is None:
                return Rejected(Failure.PULL_REQUEST_FAILED, f"the open pull request from {target.name} has no number or URL")
            if fields.get("draft") is True:
                # CI never reports the required check for a draft, so a wait for it would only reach its deadline.
                return Rejected(Failure.PULL_REQUEST_IS_DRAFT,
                                f"{found.url} is a draft; mark it ready for review and ship again")
            return found
    created = github(root, environment, "-X", "POST", "-f", f"head={target.name}", "-f", f"base={TRUNK}",
                     "-f", f"title={title}", "-f", f"body={body}", "repos/{owner}/{repo}/pulls")
    if isinstance(created, Rejected):
        return created
    opened = pull_request(created)
    if opened is None:
        return Rejected(Failure.PULL_REQUEST_FAILED, "the created pull request has no number or URL")
    return opened


def await_mergeable(root: Path, environment: Mapping[str, str], request: PullRequest, head: str) -> Rejected | None:
    """Wait, within a bound, until GitHub has computed the mergeability of `head`."""
    for _ in range(MERGEABILITY_POLLS):
        response = github(root, environment, f"repos/{{owner}}/{{repo}}/pulls/{request.number}")
        if isinstance(response, Rejected):
            return response
        match mergeability(response, head):
            case Mergeability.MERGEABLE:
                return None
            case Mergeability.CONFLICTED:
                return Rejected(Failure.NOT_MERGEABLE, f"{request.url} conflicts with {TRUNK}; rebase locally and ship again")
            case Mergeability.COMPUTING:
                time.sleep(MERGEABILITY_INTERVAL_SECONDS)
            case None:
                return Rejected(Failure.PULL_REQUEST_FAILED, f"{request.url} has no readable head or mergeable state")
    return Rejected(Failure.NOT_MERGEABLE, f"GitHub did not compute the mergeability of {request.url} in "
                                           f"{MERGEABILITY_POLLS * MERGEABILITY_INTERVAL_SECONDS} s; ship again")


def await_required_check(root: Path, environment: Mapping[str, str], request: PullRequest, head: str) -> Rejected | None:
    """Wait, within a bound, until CI reports the required check for `head`."""
    query = "check_name=" + REQUIRED_CHECK.replace(" ", "%20") + "&filter=latest&per_page=100"
    deadline = time.monotonic() + CI_DEADLINE_SECONDS
    failed_reads = 0
    report(f"waiting for `{REQUIRED_CHECK}` on {request.url}")
    while time.monotonic() < deadline:
        response = github(root, environment, f"repos/{{owner}}/{{repo}}/commits/{head}/check-runs?{query}")
        if isinstance(response, Rejected):
            failed_reads += 1
            if failed_reads == CI_FAILED_READS:
                return response
        else:
            failed_reads = 0
            match required_check(response):
                case RequiredCheck.PASSED:
                    return None
                case RequiredCheck.FAILED:
                    return Rejected(Failure.REQUIRED_CHECK_FAILED,
                                    f"`{REQUIRED_CHECK}` did not pass for {head[:12]}; {request.url} stays open")
                case RequiredCheck.PENDING:
                    pass
                case None:
                    return Rejected(Failure.PULL_REQUEST_FAILED, f"the check runs of {head[:12]} are not readable")
        time.sleep(CI_INTERVAL_SECONDS)
    return Rejected(Failure.REQUIRED_CHECK_PENDING, f"`{REQUIRED_CHECK}` did not finish for {head[:12]} in "
                                                    f"{CI_DEADLINE_SECONDS // 60} minutes; {request.url} stays open")


def merge(root: Path, environment: Mapping[str, str], request: PullRequest, head: str) -> str | Rejected:
    """Merge at exactly `head`; GitHub refuses the merge when the branch holds another commit."""
    for wait in (await_required_check, await_mergeable):
        stopped = wait(root, environment, request, head)
        if stopped is not None:
            return stopped
    response = github(root, environment, "-X", "PUT", "-f", f"sha={head}", "-f", f"merge_method={MERGE_METHOD}",
                      f"repos/{{owner}}/{{repo}}/pulls/{request.number}/merge")
    if isinstance(response, Rejected):
        return Rejected(Failure.MERGE_REFUSED, f"{request.url} is open with the checked commit; {response.detail}")
    sha = merged_sha(response)
    if sha is None:
        return Rejected(Failure.MERGE_REFUSED, f"{request.url} is open with the checked commit; GitHub did not merge it")
    return sha


def description(git: Git, base: str, head: str) -> tuple[str, str] | Rejected:
    """The newest commit's subject is the title; the body lists every commit, oldest first."""
    subjects = git.value("log", "--reverse", "--format=%s", f"{base}..{head}")
    if isinstance(subjects, Rejected):
        return subjects
    lines = subjects.splitlines()
    body = "Shipped with `mise run ship` after its checks passed on this head.\n\n"
    return lines[-1], body + "".join(f"- {line}\n" for line in lines)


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


@contextmanager
def exclusive(path: Path) -> Iterator[Rejected | None]:
    """Hold the ship lock for the block; the operating system releases it if the process dies."""
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a+") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            _ = handle.seek(0)
            holder = handle.read().strip() or "unknown"
            yield Rejected(Failure.SHIP_RUNNING,
                           f"ship pid {holder} holds {path}; ships share one worktree, so run them one at a time")
            return
        _ = handle.seek(0)
        _ = handle.truncate()
        _ = handle.write(str(os.getpid()))
        handle.flush()
        yield None


def reclaim(git: Git, path: Path, start: str) -> Rejected | None:
    """Remove the build outputs an earlier ship left in its own worktree before the space check.

    Each attempt cleans the worktree anyway, so these gigabytes would otherwise refuse a ship
    with LOW_DISK only to be deleted moments later (#1564). A new worktree is not created here.
    """
    if not path.exists():
        return None
    previous = prepare_worktree(git, path, start)
    if isinstance(previous, Rejected):
        return previous
    cleaned = previous.run("clean", "-q", "-ffdx")
    if cleaned.returncode:
        return Rejected(Failure.GIT_FAILED, f"git clean -ffdx in {path}: {cleaned.stderr.strip()}")
    return None


def free_space(path: Path, minimum_gib: int) -> Rejected | None:
    free = shutil.disk_usage(path).free
    if free < minimum_gib << 30:
        return Rejected(Failure.LOW_DISK, f"{free >> 30} GiB free at {path}, after removing ship's own build outputs; "
                                          f"a ship needs {minimum_gib} GiB. {signature(KnownFailure.DISK_FULL).fix}")
    return None


def step_log(logs: Path, step: Step) -> Path:
    return logs / ("-".join(step.name.lower().split()) + ".log")


def run_logged(step: Step, worktree: Git, log: Path) -> int:
    """Stream the step's output to the terminal as it arrives, and keep a copy in its log."""
    log.parent.mkdir(parents=True, exist_ok=True)
    with log.open("wb") as sink:
        try:
            process = subprocess.Popen(step.command, cwd=worktree.directory, env=worktree.environment,
                                       stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        except OSError as error:
            _ = sink.write(f"cannot start {step.command[0]}: {error}\n".encode())
            return 127
        assert process.stdout is not None
        for line in process.stdout:
            _ = sys.stdout.buffer.write(line)
            sys.stdout.buffer.flush()
            _ = sink.write(line)
        return process.wait()


def remedies(output: str) -> str:
    known = diagnose(output)
    if not known:
        return ("\n  no known failure matched; once its fix is clear, add it to KnownFailure in "
                ".github/scripts/ci/ship.py with a test")
    return "".join(f"\n  {failure.value}: {signature(failure).fix}" for failure in known)


def verify(worktree: Git, steps: Sequence[Step], logs: Path) -> Rejected | None:
    for step in steps:
        report(f"running {step.name}: {' '.join(step.command)}")
        log = step_log(logs, step)
        code = run_logged(step, worktree, log)
        if code:
            output = log.read_text(errors="replace")
            return Rejected(Failure.CHECK_FAILED, f"{step.name} exited {code}; its log is {log}{remedies(output)}")
    return None


def follow(git: Git, start: str, head: str) -> None:
    """The remote now holds the checked commit; move the caller's branch to it when nothing else changed.

    This runs right after each successful push, before any later step can fail, so that a second ship
    starts from the commit that the remote holds.
    """
    if git.value("rev-parse", "HEAD") == start and git.value("status", "--porcelain", "--untracked-files=no") == "":
        _ = git.run("reset", "-q", "--keep", head)


def land(git: Git, worktree: Git, landing: Route, start: str, base: str, head: str) -> Outcome | Rejected | None:
    """Land the checked commit. None means the trunk moved before the push, so check again."""
    match landing:
        case CheckOnly():
            return Checked(head)
        case LeasedPullRequest(branch=target, lease=held):
            moved = fetch(git)
            if isinstance(moved, Rejected):
                return moved
            if moved != base:
                return None
            pushed = push_branch(worktree, head, target, held)
            if pushed is not None:
                return pushed
            follow(git, start, head)
            text = description(worktree, base, head)
            if isinstance(text, Rejected):
                return text
            request = open_pull_request(git.directory, git.environment, target, *text)
            if isinstance(request, Rejected):
                return request
            merged = merge(git.directory, git.environment, request, head)
            if isinstance(merged, Rejected):
                return merged
            return merged_onto(git, base, head, merged, request)
        case _:
            assert_never(landing)


def resolve(git: Git, landing: Landing, start: str) -> Route | Rejected:
    match landing:
        case CheckOnly():
            return landing
        case ThroughPullRequest(branch=target):
            held = lease(git, target, start)
            return held if isinstance(held, Rejected) else LeasedPullRequest(target, held)


def ship(root: Path, worktree_path: Path | None, repair: bool, landing: Landing,
         environment: Mapping[str, str], minimum_free_gib: int = MINIMUM_FREE_GIB) -> Outcome | Rejected:
    git = Git(root, environment)
    common = git.value("rev-parse", "--path-format=absolute", "--git-common-dir")
    if isinstance(common, Rejected):
        return common
    path = worktree_path or default_worktree(Path(common), environment)
    with exclusive(path.with_name(path.name + ".lock")) as held:
        if held is not None:
            return held
        return ship_locked(git, path, repair, landing, environment, minimum_free_gib)


def ship_locked(git: Git, path: Path, repair: bool, landing: Landing,
                environment: Mapping[str, str], minimum_free_gib: int) -> Outcome | Rejected:
    root = git.directory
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
    if not isinstance(landing, CheckOnly):
        state = observe_main(root, environment)
        if state.health is Health.UNKNOWN:
            return Rejected(Failure.MAIN_UNKNOWN, "no completed CI run on main could be read with gh")
        if state.health is Health.RED and not repair:
            return Rejected(Failure.MAIN_RED, f"main is red ({state.run}); ship its fix with --repair")
        report(f"main is {state.health.value.lower()}")
    reclaimed = reclaim(git, path, start)
    if reclaimed is not None:
        return reclaimed
    low = free_space(path.parent, minimum_free_gib)
    if low is not None:
        return low
    route = resolve(git, landing, start)
    if isinstance(route, Rejected):
        return route
    worktree = prepare_worktree(git, path, start)
    if isinstance(worktree, Rejected):
        return worktree
    logs = path.with_name(path.name + ".logs")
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
        failed = verify(worktree, steps, logs)
        if failed is not None:
            return failed
        landed = land(git, worktree, route, start, base, head)
        if landed is None:
            moved = git.value("rev-parse", f"refs/remotes/{REMOTE}/{TRUNK}^{{commit}}")
            if isinstance(moved, Rejected):
                return moved
            report(f"{REMOTE}/{TRUNK} moved to {moved[:12]}; rebasing and checking again")
            base = moved
            continue
        return landed
    return Rejected(Failure.MAIN_KEPT_MOVING, f"{REMOTE}/{TRUNK} moved during {ATTEMPTS} attempts")


def main(arguments: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repair", action="store_true", help="land a fix while main's latest completed CI run is not green")
    _ = parser.add_argument("--check-only", action="store_true", help="run the checks on the rebased commit without pushing")
    parser.add_argument("--worktree", type=Path, help="worktree for the checks; defaults to a per-repository cache path")
    parser.add_argument("--minimum-free-gib", type=int, default=MINIMUM_FREE_GIB,
                        help=f"free space the worktree's volume needs before the checks start; default {MINIMUM_FREE_GIB}")
    args = parser.parse_args(arguments)
    environment = dict(os.environ)
    top = subprocess.run(("git", "rev-parse", "--show-toplevel"), capture_output=True, text=True, check=False)
    if top.returncode:
        report(f"{Failure.GIT_FAILED.value}: not inside a Git checkout")
        return 1
    root = Path(top.stdout.strip())
    landing = select_landing(Git(root, environment), args.check_only)
    if isinstance(landing, Rejected):
        report(f"{landing.failure.value}: {landing.detail}")
        return 1
    outcome = ship(root, args.worktree, args.repair, landing, environment, args.minimum_free_gib)
    match outcome:
        case Rejected(failure=failure, detail=detail):
            report(f"{failure.value}: {detail}")
            return 1
        case Checked(head=head):
            report(f"CHECKED {head}; nothing was pushed")
        case Merged(head=head, merged=merged, request=request):
            report(f"SHIPPED {head} to {TRUNK} as {merged} through {request.url}; its CI run qualifies the product")
        case MergedOnMovedBase(head=head, merged=merged, request=request):
            report(f"SHIPPED {head} to {TRUNK} as {merged} through {request.url}; {TRUNK} moved after the checks began, "
                   "so its CI run is the first check of the integrated tree")
        case _:
            assert_never(outcome)
    return 0


def select_landing(git: Git, check_only: bool) -> Landing | Rejected:
    if check_only:
        return CheckOnly()
    current = git.run("symbolic-ref", "-q", "--short", "HEAD")
    selected = branch(current.stdout.strip() if current.returncode == 0 else "")
    return selected if isinstance(selected, Rejected) else ThroughPullRequest(selected)


if __name__ == "__main__":
    sys.exit(main())
