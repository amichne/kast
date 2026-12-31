#!/usr/bin/env python3
"""Require each marketplace tree that this repository authors to stay in the xchg host model.

xchg reads a host's catalog and plugins into one model, projects that model to the same host, and
reads the result again. A tree passes when both models are identical and xchg reports exactly the
findings that `TREES` records. The check writes nothing in the checkout. `config/ci/xchg.json` pins
the xchg commit, which this script fetches into a temporary directory. Run it with
`mise run ci:host-model`.
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import tempfile
from collections import Counter
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path, PurePosixPath
from typing import Protocol, TypeGuard

ROOT = Path(__file__).resolve().parents[3]
PIN = "config/ci/xchg.json"
# The scope job has five minutes for all its steps.
TIMEOUT_SECONDS = 60


class Host(StrEnum):
    CODEX = "codex"


def catalog_below(host: Host) -> str:
    """The one place, below the root of a tree, where the host and xchg look for its catalog."""
    match host:
        case Host.CODEX:
            return ".agents/plugins/marketplace.json"


class FindingCode(StrEnum):
    """Every finding code of the pinned xchg."""

    DERIVED = "DERIVED"
    DROPPED = "DROPPED"
    REFERENCE_ONLY = "REFERENCE_ONLY"
    OMITTED = "OMITTED"
    REWRITTEN = "REWRITTEN"
    UNSUPPORTED = "UNSUPPORTED"
    DUPLICATE_NAME = "DUPLICATE_NAME"


@dataclass(frozen=True, slots=True, order=True)
class Finding:
    plugin: str  # empty when the finding concerns the whole marketplace
    code: FindingCode
    subject: str
    detail: str


@dataclass(frozen=True, slots=True)
class Tree:
    host: Host
    root: PurePosixPath  # below this repository; xchg receives this directory
    findings: tuple[Finding, ...]

    @property
    def catalog(self) -> str:
        return str(self.root / catalog_below(self.host))


# Each host tree in this repository, with the exact findings that it may produce.
TREES = (Tree(Host.CODEX, PurePosixPath("."), ()),)


# --- Outcomes -----------------------------------------------------------------------------------


class ToolFailure(StrEnum):
    INVALID_PIN = "INVALID_PIN"
    TOOL_MISSING = "TOOL_MISSING"  # git or uv is not on PATH, or cannot start
    TIMED_OUT = "TIMED_OUT"
    FETCH_FAILED = "FETCH_FAILED"
    UNREADABLE_REPORT = "UNREADABLE_REPORT"  # xchg did not start, or printed something else than its report


@dataclass(frozen=True, slots=True)
class ToolFailed:
    failure: ToolFailure
    detail: str


@dataclass(frozen=True, slots=True)
class Checked:
    host: Host
    plugins: int
    findings: tuple[Finding, ...]


@dataclass(frozen=True, slots=True)
class FindingsDiffer:
    host: Host
    unexpected: tuple[Finding, ...]
    absent: tuple[Finding, ...]


@dataclass(frozen=True, slots=True)
class NotNormal:
    host: Host
    difference: str


@dataclass(frozen=True, slots=True)
class TreeRejected:
    host: Host
    code: str
    message: str


Outcome = Checked | FindingsDiffer | NotNormal | TreeRejected | ToolFailed


# --- Ingress ------------------------------------------------------------------------------------


@dataclass(frozen=True, slots=True)
class Pin:
    repository: str
    commit: str


@dataclass(frozen=True, slots=True)
class Completed:
    exit_code: int
    stdout: str
    stderr: str


@dataclass(frozen=True, slots=True)
class Rejection:
    code: str
    message: str


def mapping(value: object) -> TypeGuard[dict[object, object]]:
    return isinstance(value, dict)


def sequence(value: object) -> TypeGuard[list[object]]:
    return isinstance(value, list)


def json_object(value: object) -> dict[object, object]:
    """The fields of a decoded JSON object; any other value has none, so no reader below accepts it."""
    return value if mapping(value) else {}


def parse(text: str | bytes) -> dict[object, object]:
    try:
        return json_object(json.loads(text))
    except ValueError:
        return {}


def read_pin(document: bytes) -> Pin | ToolFailed:
    match parse(document):
        case {"schemaVersion": 1, "repository": str(repository), "commit": str(commit), **rest} if (
            not rest and repository.startswith("https://") and re.fullmatch(r"[0-9a-f]{40}", commit)
        ):
            return Pin(repository, commit)
        case _:
            return ToolFailed(ToolFailure.INVALID_PIN, f"{PIN} needs schemaVersion 1, an https repository and a full commit")


def read_finding(value: object) -> Finding | None:
    match json_object(value):
        case {"plugin": str(plugin), "code": str(code), "subject": str(subject), "detail": str(detail), **rest} if (
            not rest and code in FindingCode
        ):
            return Finding(plugin, FindingCode(code), subject, detail)
        case _:
            return None


def read_findings(value: object) -> tuple[Finding, ...] | None:
    """Every finding, or None when one of them is not readable."""
    if not sequence(value):
        return None
    read = [read_finding(item) for item in value]
    findings = tuple(finding for finding in read if finding is not None)
    return findings if len(findings) == len(read) else None


def last_line(text: str) -> str:
    return next(reversed(text.strip().splitlines()), "")


def read_report(completed: Completed) -> Checked | Rejection | ToolFailed:
    """The only reader of xchg output: a report on stdout with exit 0, or a rejection on stderr with exit 1."""
    unreadable = ToolFailed(
        ToolFailure.UNREADABLE_REPORT,
        f"xchg exited {completed.exit_code}: {last_line(completed.stderr) or last_line(completed.stdout) or 'no output'}",
    )
    # uv prints its own notices to stderr before xchg starts.
    text = completed.stdout if completed.exit_code == 0 else last_line(completed.stderr)
    match completed.exit_code, parse(text):
        case 0, {
            "type": "CHECKED", "host": str(host), "marketplace": str(), "plugins": int(plugins),
            "findings": items, **rest,
        } if not rest and host in Host:
            findings = read_findings(items)
            return unreadable if findings is None else Checked(Host(host), plugins, findings)
        case 1, {"type": "REJECTED", "code": str(code), "message": str(message), **rest} if not rest:
            return Rejection(code, message)
        case _:
            return unreadable


# --- Decision -----------------------------------------------------------------------------------


def decide(tree: Tree, report: Checked | Rejection | ToolFailed) -> Outcome:
    match report:
        case ToolFailed():
            return report
        case Rejection("NOT_NORMAL", message):
            return NotNormal(tree.host, message)
        case Rejection(code, message):
            return TreeRejected(tree.host, code, message)
        case Checked(host) if host is not tree.host:
            return ToolFailed(ToolFailure.UNREADABLE_REPORT, f"xchg reported {host}, not {tree.host}")
        case Checked(_, _, findings):
            expected, observed = Counter(tree.findings), Counter(findings)
            unexpected, absent = observed - expected, expected - observed
            if unexpected or absent:
                return FindingsDiffer(tree.host, tuple(sorted(unexpected.elements())), tuple(sorted(absent.elements())))
            return report


def describe_finding(label: str, finding: Finding) -> str:
    return f"  {label} {finding.code} plugin={finding.plugin!r} subject={finding.subject!r}: {finding.detail}"


def describe(outcome: Outcome) -> str:
    match outcome:
        case Checked(host, plugins, findings):
            return f"host-model: {host} CHECKED: plugins={plugins} findings={len(findings)}"
        case FindingsDiffer(host, unexpected, absent):
            lines = [f"host-model: {host} FINDINGS_DIFFER: repair the tree, or review TREES in host_model.py"]
            lines.extend(describe_finding("UNEXPECTED_FINDING", finding) for finding in unexpected)
            lines.extend(describe_finding("ABSENT_FINDING", finding) for finding in absent)
            return "\n".join(lines)
        case NotNormal(host, difference):
            return f"host-model: {host} NOT_NORMAL: {difference}"
        case TreeRejected(host, code, message):
            return f"host-model: {host} REJECTED {code}: {message}"
        case ToolFailed(failure, detail):
            return f"host-model: {failure}: {detail}"


# --- Effects ------------------------------------------------------------------------------------


class Executor(Protocol):
    def __call__(self, command: tuple[str, ...], cwd: Path) -> Completed | ToolFailed: ...


def execute(command: tuple[str, ...], cwd: Path) -> Completed | ToolFailed:
    # An inherited GIT_DIR or index, as in a hook, would direct the fetch into this repository.
    owned = {name: value for name, value in os.environ.items()
             if name not in {"GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR"}}
    try:
        result = subprocess.run(command, cwd=cwd, env={**owned, "GIT_TERMINAL_PROMPT": "0"}, stdin=subprocess.DEVNULL,
                                capture_output=True, text=True, errors="replace", check=False,
                                timeout=TIMEOUT_SECONDS)
    except OSError as error:
        return ToolFailed(ToolFailure.TOOL_MISSING, f"{command[0]}: {error.strerror}")
    except subprocess.TimeoutExpired:
        return ToolFailed(ToolFailure.TIMED_OUT, f"{' '.join(command[:2])} after {TIMEOUT_SECONDS} seconds")
    return Completed(result.returncode, result.stdout, result.stderr)


def fetch(pin: Pin, directory: Path, executor: Executor) -> ToolFailed | None:
    """Check out exactly the pinned commit. Git verifies that the content has this identity."""
    for command in (
        ("git", "init", "--quiet"),
        ("git", "fetch", "--quiet", "--depth", "1", pin.repository, pin.commit),
        ("git", "checkout", "--quiet", "--detach", pin.commit),
    ):
        completed = executor(command, directory)
        if isinstance(completed, ToolFailed):
            return completed
        if completed.exit_code:
            return ToolFailed(ToolFailure.FETCH_FAILED, f"git {command[1]} of {pin.commit}: {last_line(completed.stderr)}")
    return None


def check(tree: Tree, launcher: Path, executor: Executor) -> Outcome:
    completed = executor(("uv", "run", "--locked", "--script", str(launcher),
                          "check", "--from", tree.host.value, "--source", str(ROOT / tree.root)), ROOT)
    return completed if isinstance(completed, ToolFailed) else decide(tree, read_report(completed))


def outcomes(executor: Executor, trees: tuple[Tree, ...]) -> tuple[Outcome, ...]:
    try:
        document = (ROOT / PIN).read_bytes()
    except OSError as error:
        return (ToolFailed(ToolFailure.INVALID_PIN, f"{PIN}: {error.strerror}"),)
    pin = read_pin(document)
    if isinstance(pin, ToolFailed):
        return (pin,)
    with tempfile.TemporaryDirectory(prefix="kast-host-model-") as temporary:
        directory = Path(temporary)
        failed = fetch(pin, directory, executor)
        if failed is not None:
            return (failed,)
        return tuple(check(tree, directory / "launch.py", executor) for tree in trees)


def main(executor: Executor = execute, trees: tuple[Tree, ...] = TREES) -> int:
    found = outcomes(executor, trees)
    for outcome in found:
        print(describe(outcome), flush=True)
    return 0 if all(isinstance(outcome, Checked) for outcome in found) else 1


if __name__ == "__main__":
    sys.exit(main())
