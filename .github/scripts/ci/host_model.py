#!/usr/bin/env python3
"""Require each marketplace tree that this repository authors to stay in the xchg host model.

xchg reads a host's catalog and plugins into one model, projects that model to the same host, and
reads the result again. A tree passes when both models are identical, xchg read exactly the local
plugins that `TREES` records, and it reports exactly the recorded findings. The check writes nothing
in the checkout. `config/ci/xchg.json` pins the xchg commit, which this script fetches into a
temporary directory. Run it with `mise run ci:host-model`.
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import tempfile
import time
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path, PurePosixPath
from typing import Protocol, TypeGuard

ROOT = Path(__file__).resolve().parents[3]
PIN = "config/ci/xchg.json"
# For all commands together. The scope job has five minutes, and its other steps need the rest.
BUDGET_SECONDS = 60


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
class LocalPlugin:
    """A plugin that xchg reads from this repository."""

    name: str
    directory: str  # below the root of its tree


@dataclass(frozen=True, slots=True)
class RemotePlugin:
    """A plugin that the catalog only refers to. xchg reads none of its files."""

    name: str


Plugin = LocalPlugin | RemotePlugin


@dataclass(frozen=True, slots=True)
class Tree:
    host: Host
    root: PurePosixPath  # below this repository; xchg receives this directory
    plugins: tuple[LocalPlugin, ...]
    findings: tuple[Finding, ...]

    @property
    def catalog(self) -> str:
        return str(self.root / catalog_below(self.host))


# Each host tree in this repository, with its exact plugins and the exact findings that it may produce.
TREES = (Tree(Host.CODEX, PurePosixPath("."), (LocalPlugin("kast", "agent-tools"),), ()),)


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
class MissingPlugin:
    expected: LocalPlugin


@dataclass(frozen=True, slots=True)
class UnexpectedPlugin:
    observed: Plugin


@dataclass(frozen=True, slots=True)
class MisplacedPlugin:
    """The catalog names the plugin, but xchg read another directory for it, or none."""

    expected: LocalPlugin
    observed: Plugin


PluginDifference = MissingPlugin | UnexpectedPlugin | MisplacedPlugin


@dataclass(frozen=True, slots=True)
class TreeDiffers:
    """At least one difference from the entry in `TREES`."""

    host: Host
    plugins: tuple[PluginDifference, ...]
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


Outcome = Checked | TreeDiffers | NotNormal | TreeRejected | ToolFailed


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
    except (ValueError, RecursionError):  # not JSON, or nested too deeply for the decoder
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


@dataclass(frozen=True, slots=True)
class Catalog:
    """What `xchg ingest` read. Each name occurs once."""

    host: Host
    plugins: tuple[Plugin, ...]


def unreadable(completed: Completed) -> ToolFailed:
    return ToolFailed(
        ToolFailure.UNREADABLE_REPORT,
        f"xchg exited {completed.exit_code}: {last_line(completed.stderr) or last_line(completed.stdout) or 'no output'}",
    )


def read_output(completed: Completed) -> dict[object, object] | Rejection | ToolFailed:
    """The only reader of xchg output: a document on stdout with exit 0, or a rejection on stderr with exit 1."""
    # uv prints its own notices to stderr before xchg starts.
    text = completed.stdout if completed.exit_code == 0 else last_line(completed.stderr)
    match completed.exit_code, parse(text):
        case 0, document:
            return document
        case 1, {"type": "REJECTED", "code": str(code), "message": str(message), **rest} if not rest:
            return Rejection(code, message)
        case _:
            return unreadable(completed)


def read_report(completed: Completed) -> Checked | Rejection | ToolFailed:
    """The report of `xchg check`."""
    match read_output(completed):
        case Rejection() | ToolFailed() as failed:
            return failed
        case {
            "type": "CHECKED", "host": str(host), "marketplace": str(), "plugins": int(plugins),
            "findings": items, **rest,
        } if not rest and host in Host:
            findings = read_findings(items)
            return unreadable(completed) if findings is None else Checked(Host(host), plugins, findings)
        case _:
            return unreadable(completed)


def read_plugin(value: object) -> Plugin | None:
    fields = json_object(value)
    match fields.get("name"), json_object(fields.get("source")):
        case str(name), {"type": "LOCAL", "path": str(path), **rest} if not rest:
            return LocalPlugin(name, path)
        case str(name), {"type": "REMOTE", "host": str(), "spec": spec, **rest} if not rest and mapping(spec):
            return RemotePlugin(name)
        case _:
            return None


def read_catalog(completed: Completed) -> Catalog | Rejection | ToolFailed:
    """The marketplace model that `xchg ingest` prints, of which only the plugin sources matter here."""
    match read_output(completed):
        case Rejection() | ToolFailed() as failed:
            return failed
        case {"type": "XCHG_MARKETPLACE", "schemaVersion": 2, "origin": str(host), "plugins": items} if (
            host in Host and sequence(items)
        ):
            plugins = tuple(plugin for plugin in map(read_plugin, items) if plugin is not None)
            distinct = {plugin.name for plugin in plugins}
            return Catalog(Host(host), plugins) if len(distinct) == len(items) else unreadable(completed)
        case _:
            return unreadable(completed)


# --- Decision -----------------------------------------------------------------------------------


def compare_plugins(expected: tuple[LocalPlugin, ...], observed: tuple[Plugin, ...]) -> tuple[PluginDifference, ...]:
    found = {plugin.name: plugin for plugin in observed}
    known = {plugin.name for plugin in expected}
    return (
        *(MissingPlugin(plugin) for plugin in expected if plugin.name not in found),
        *(MisplacedPlugin(plugin, found[plugin.name]) for plugin in expected
          if plugin.name in found and found[plugin.name] != plugin),
        *(UnexpectedPlugin(plugin) for plugin in observed if plugin.name not in known),
    )


def refuse(tree: Tree, failed: Rejection | ToolFailed) -> NotNormal | TreeRejected | ToolFailed:
    match failed:
        case ToolFailed():
            return failed
        case Rejection("NOT_NORMAL", message):
            return NotNormal(tree.host, message)
        case Rejection(code, message):
            return TreeRejected(tree.host, code, message)


def decide(tree: Tree, catalog: Catalog | Rejection | ToolFailed, report: Checked | Rejection | ToolFailed) -> Outcome:
    if not isinstance(catalog, Catalog):
        return refuse(tree, catalog)
    if not isinstance(report, Checked):
        return refuse(tree, report)
    # Two xchg commands read the tree, so both must describe the same one.
    if catalog.host is not tree.host or report.host is not tree.host or len(catalog.plugins) != report.plugins:
        return ToolFailed(
            ToolFailure.UNREADABLE_REPORT,
            f"xchg ingest read {len(catalog.plugins)} plugins of {catalog.host}, and xchg check {report.plugins} of "
            f"{report.host}, for a tree of {tree.host}",
        )
    plugins = compare_plugins(tree.plugins, catalog.plugins)
    expected, observed = Counter(tree.findings), Counter(report.findings)
    unexpected, absent = observed - expected, expected - observed
    if plugins or unexpected or absent:
        return TreeDiffers(tree.host, plugins, tuple(sorted(unexpected.elements())), tuple(sorted(absent.elements())))
    return report


def describe_source(plugin: Plugin) -> str:
    match plugin:
        case LocalPlugin(_, directory):
            return f"xchg read it from {directory}"
        case RemotePlugin():
            return "it has a remote source, which xchg does not read"


def describe_plugin(difference: PluginDifference) -> str:
    match difference:
        case MissingPlugin(expected):
            return f"  MISSING_PLUGIN {expected.name}: expected in {expected.directory}"
        case UnexpectedPlugin(observed):
            return f"  UNEXPECTED_PLUGIN {observed.name}: {describe_source(observed)}"
        case MisplacedPlugin(expected, observed):
            return f"  MISPLACED_PLUGIN {expected.name}: expected in {expected.directory}, but {describe_source(observed)}"


def describe_finding(label: str, finding: Finding) -> str:
    return f"  {label} {finding.code} plugin={finding.plugin!r} subject={finding.subject!r}: {finding.detail}"


def describe(outcome: Outcome) -> str:
    match outcome:
        case Checked(host, plugins, findings):
            return f"host-model: {host} CHECKED: plugins={plugins} findings={len(findings)}"
        case TreeDiffers(host, plugins, unexpected, absent):
            lines = [f"host-model: {host} TREE_DIFFERS: repair the tree, or review TREES in host_model.py"]
            lines.extend(describe_plugin(difference) for difference in plugins)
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
    def __call__(self, command: tuple[str, ...], cwd: Path, seconds: float) -> Completed | ToolFailed: ...


Clock = Callable[[], float]


@dataclass(frozen=True, slots=True)
class Runner:
    """Give each command only the time that remains until the one deadline of the check."""

    executor: Executor
    clock: Clock
    deadline: float

    def __call__(self, command: tuple[str, ...], cwd: Path) -> Completed | ToolFailed:
        remaining = self.deadline - self.clock()
        return self.executor(command, cwd, remaining) if remaining > 0 else timed_out(command)


def timed_out(command: tuple[str, ...]) -> ToolFailed:
    return ToolFailed(
        ToolFailure.TIMED_OUT, f"{' '.join(command[:2])}: the check has {BUDGET_SECONDS} seconds in total")


def execute(command: tuple[str, ...], cwd: Path, seconds: float) -> Completed | ToolFailed:
    # An inherited GIT_DIR or index, as in a hook, would direct the fetch into this repository.
    owned = {name: value for name, value in os.environ.items()
             if name not in {"GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR"}}
    try:
        result = subprocess.run(command, cwd=cwd, env={**owned, "GIT_TERMINAL_PROMPT": "0"}, stdin=subprocess.DEVNULL,
                                capture_output=True, text=True, errors="replace", check=False,
                                timeout=seconds)
    except OSError as error:
        return ToolFailed(ToolFailure.TOOL_MISSING, f"{command[0]}: {error.strerror}")
    except subprocess.TimeoutExpired:
        return timed_out(command)
    return Completed(result.returncode, result.stdout, result.stderr)


def fetch(pin: Pin, directory: Path, run: Runner) -> ToolFailed | None:
    """Check out exactly the pinned commit. Git verifies that the content has this identity."""
    for command in (
        ("git", "init", "--quiet"),
        ("git", "fetch", "--quiet", "--depth", "1", pin.repository, pin.commit),
        ("git", "checkout", "--quiet", "--detach", pin.commit),
    ):
        completed = run(command, directory)
        if isinstance(completed, ToolFailed):
            return completed
        if completed.exit_code:
            return ToolFailed(ToolFailure.FETCH_FAILED, f"git {command[1]} of {pin.commit}: {last_line(completed.stderr)}")
    return None


def xchg(verb: str, tree: Tree, launcher: Path, run: Runner) -> Completed | ToolFailed:
    return run(("uv", "run", "--locked", "--script", str(launcher),
                verb, "--from", tree.host.value, "--source", str(ROOT / tree.root)), ROOT)


def check(tree: Tree, launcher: Path, run: Runner) -> Outcome:
    """The report of `xchg check` only counts the plugins; `xchg ingest` names them and their sources."""
    ingested = xchg("ingest", tree, launcher, run)
    checked = xchg("check", tree, launcher, run)
    return decide(tree,
                  ingested if isinstance(ingested, ToolFailed) else read_catalog(ingested),
                  checked if isinstance(checked, ToolFailed) else read_report(checked))


def outcomes(run: Runner, trees: tuple[Tree, ...]) -> tuple[Outcome, ...]:
    try:
        document = (ROOT / PIN).read_bytes()
    except OSError as error:
        return (ToolFailed(ToolFailure.INVALID_PIN, f"{PIN}: {error.strerror}"),)
    pin = read_pin(document)
    if isinstance(pin, ToolFailed):
        return (pin,)
    # A child of a command that ran out of time can still write here. That must not replace the result.
    with tempfile.TemporaryDirectory(prefix="kast-host-model-", ignore_cleanup_errors=True) as temporary:
        directory = Path(temporary)
        failed = fetch(pin, directory, run)
        if failed is not None:
            return (failed,)
        return tuple(check(tree, directory / "launch.py", run) for tree in trees)


def main(executor: Executor = execute, clock: Clock = time.monotonic, trees: tuple[Tree, ...] = TREES) -> int:
    found = outcomes(Runner(executor, clock, clock() + BUDGET_SECONDS), trees)
    for outcome in found:
        print(describe(outcome), flush=True)
    return 0 if all(isinstance(outcome, Checked) for outcome in found) else 1


if __name__ == "__main__":
    sys.exit(main())
