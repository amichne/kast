"""The two pinned repositories, their questions and their answer keys."""

from __future__ import annotations

import hashlib
import os
import shutil
import subprocess
import sys
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass
from enum import StrEnum, unique
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "host-work"))  # The strict JSON readers have one copy.
sys.path.insert(0, str(HERE.parent / "evidence"))  # The exact statistics have one copy.

from answer import Key, LibraryFunction, NoLibraryCalls, Site, Target, decode_key, library_function  # noqa: E402
from decoding import ContractError, as_list, as_object, closed_object, decode, positive, text  # noqa: E402

SUBJECTS = HERE / "subjects"
SUBJECT_KIND = "kast.first-answer.subject.v1"
IDENTITY = {
    "GIT_AUTHOR_NAME": "first-answer", "GIT_AUTHOR_EMAIL": "first-answer@invalid", "GIT_AUTHOR_DATE": "1970-01-01T00:00:00Z",
    "GIT_COMMITTER_NAME": "first-answer", "GIT_COMMITTER_EMAIL": "first-answer@invalid", "GIT_COMMITTER_DATE": "1970-01-01T00:00:00Z",
}


class HarnessError(Exception):
    """The harness cannot continue. The first word names the reason."""


@unique
class Revision(StrEnum):
    BASE = "base"
    EDIT = "edit"


@dataclass(frozen=True, slots=True)
class Reviewed:
    """One row that a person read in the source, because the compiler cannot report it or Kast omits it."""

    site: Site
    reason: str


@dataclass(frozen=True, slots=True)
class Build:
    name: str
    command: tuple[str, ...]
    produces: str


@dataclass(frozen=True, slots=True)
class CompiledControl:
    """How to ask the Control that `builds` compiles, instead of the installed one."""

    launch: tuple[str, ...]
    # The script behind `kast uses`. It calls the Control that KAST_RECIPE_KAST names.
    recipe: str


@dataclass(frozen=True, slots=True)
class NoControl:
    """The subject is not Kast, so its build makes no Control."""


@dataclass(frozen=True, slots=True)
class Subject:
    id: str
    repository: str
    commit: str
    target: Target
    known_use: Mapping[Revision, Site]
    reviewed: tuple[Reviewed, ...]
    known_gaps: tuple[Reviewed, ...]
    oracle_tasks: tuple[str, ...]
    # Programs that the build of the subject needs on PATH before Gradle can read it.
    requires: tuple[str, ...]
    builds: tuple[Build, ...]
    compiled_control: CompiledControl | NoControl
    # The library function whose calls the trial also asks for, after the clock stops.
    library: LibraryFunction | NoLibraryCalls

    @property
    def patch(self) -> Path:
        return SUBJECTS / self.id / "source-only.patch"

    def key_path(self, revision: Revision) -> Path:
        return SUBJECTS / self.id / f"key-{revision.value}.json"

    def key(self, revision: Revision) -> Key:
        path = self.key_path(revision)
        if not path.is_file():
            raise HarnessError(f"MISSING_KEY: {path} does not exist; make it with oracle.py")
        return decode_key(path.read_text(), path.name)


def strings(value: object, location: str) -> tuple[str, ...]:
    found = as_list(value, location)
    if not all(isinstance(item, str) and item for item in found):
        raise ContractError(f"{location}: a list of strings is required")
    return tuple(str(item) for item in found)


def reviewed(value: object, location: str) -> tuple[Reviewed, ...]:
    rows: list[Reviewed] = []
    for index, item in enumerate(as_list(value, location)):
        where = f"{location}[{index}]"
        fields = closed_object(item, frozenset({"site", "reason"}), where)
        rows.append(Reviewed(Site.decode(fields["site"], where), text(fields, "reason", where)))
    return tuple(rows)


def compiled_control(value: object, location: str) -> CompiledControl | NoControl:
    kind = text(as_object(value, location), "type", location)
    match kind:
        case "NONE":
            closed_object(value, frozenset({"type"}), location)
            return NoControl()
        case "COMPILED":
            fields = closed_object(value, frozenset({"type", "launch", "recipe"}), location)
            return CompiledControl(strings(fields["launch"], location), text(fields, "recipe", location))
        case _:
            raise ContractError(f"{location}.type: {kind!r} is not NONE or COMPILED")


def library(value: object, location: str) -> LibraryFunction | NoLibraryCalls:
    kind = text(as_object(value, location), "type", location)
    match kind:
        case "NONE":
            closed_object(value, frozenset({"type"}), location)
            return NoLibraryCalls()
        case "FUNCTION":
            return library_function(closed_object(value, frozenset({"type", "package", "name"}), location), location)
        case _:
            raise ContractError(f"{location}.type: {kind!r} is not NONE or FUNCTION")


def load_subject(identity: str) -> Subject:
    path = SUBJECTS / identity / "subject.json"
    if not path.is_file():
        raise HarnessError(f"UNKNOWN_SUBJECT: {identity}; the subjects are {subject_ids()}")
    where = f"{identity}/subject.json"
    names = {"kind", "repository", "commit", "target", "knownUse", "reviewed", "knownGaps", "oracleTasks", "requires", "builds", "compiledControl", "library"}
    root = closed_object(decode(path.read_text(), where), frozenset(names), where)
    if text(root, "kind", where) != SUBJECT_KIND:
        raise ContractError(f"{where}.kind: {SUBJECT_KIND} is required")
    target = closed_object(root["target"], frozenset({"name", "qualifiedIdentity", "file", "line"}), f"{where}.target")
    known = closed_object(root["knownUse"], frozenset(item.value for item in Revision), f"{where}.knownUse")
    builds: list[Build] = []
    for index, item in enumerate(as_list(root["builds"], f"{where}.builds")):
        location = f"{where}.builds[{index}]"
        fields = closed_object(item, frozenset({"name", "command", "produces"}), location)
        builds.append(Build(text(fields, "name", location), strings(fields["command"], location), text(fields, "produces", location)))
    return Subject(
        id=identity,
        repository=text(root, "repository", where),
        commit=text(root, "commit", where),
        target=Target(
            text(target, "name", where), text(target, "qualifiedIdentity", where), text(target, "file", where), positive(target, "line", where)
        ),
        known_use={revision: Site.decode(known[revision.value], f"{where}.knownUse") for revision in Revision},
        reviewed=reviewed(root["reviewed"], f"{where}.reviewed"),
        known_gaps=reviewed(root["knownGaps"], f"{where}.knownGaps"),
        oracle_tasks=strings(root["oracleTasks"], f"{where}.oracleTasks"),
        requires=strings(root["requires"], f"{where}.requires"),
        builds=tuple(builds),
        compiled_control=compiled_control(root["compiledControl"], f"{where}.compiledControl"),
        library=library(root["library"], f"{where}.library"),
    )


def subject_ids() -> list[str]:
    return sorted(path.parent.name for path in SUBJECTS.glob("*/subject.json"))


def run(command: Sequence[str], cwd: Path, reason: str, extra: Mapping[str, str] | None = None) -> str:
    done = subprocess.run(list(command), cwd=cwd, capture_output=True, text=True, check=False, env={**os.environ, **(extra or {})})
    if done.returncode != 0:
        tail = (done.stdout[-1500:] + "\n" + done.stderr[-1500:]).strip()
        raise HarnessError(f"{reason}: `{' '.join(command[:4])}` ended with exit code {done.returncode}\n{tail}")
    return done.stdout


def require_tools(subject: Subject) -> None:
    missing = [tool for tool in subject.requires if shutil.which(tool) is None]
    if missing:
        raise HarnessError(f"MISSING_TOOL: the build of {subject.id} needs {missing} on PATH; install the versions of its mise.toml")


def check_out(subject: Subject, revision: Revision, destination: Path) -> None:
    """A clean checkout of the pinned commit, or of that commit and the source-only change."""
    if destination.exists():
        raise HarnessError(f"CHECKOUT_EXISTS: {destination}; the harness needs a new path")
    destination.mkdir(parents=True)
    git = ["git", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null"]
    run([*git, "init", "--quiet"], destination, "CHECKOUT_FAILED")
    run([*git, "remote", "add", "origin", subject.repository], destination, "CHECKOUT_FAILED")
    run([*git, "fetch", "--quiet", "--no-tags", "--depth=1", "origin", subject.commit], destination, "CHECKOUT_FAILED")
    run([*git, "checkout", "--quiet", "--detach", subject.commit], destination, "CHECKOUT_FAILED")
    if revision is Revision.EDIT:
        run([*git, "apply", "--index", str(subject.patch)], destination, "PATCH_FAILED")
        run([*git, "commit", "--quiet", "--no-verify", "--message", "source-only change"], destination, "PATCH_FAILED", IDENTITY)


def add_policy(policy: Path, checkout: Path) -> None:
    """Commit the policy of a baseline, as a project that uses one does."""
    shutil.copyfile(policy, checkout / "kast-baseline.json")
    git = ["git", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null"]
    run([*git, "add", "--force", "kast-baseline.json"], checkout, "POLICY_FAILED")
    run([*git, "commit", "--quiet", "--no-verify", "--message", "baseline policy"], checkout, "POLICY_FAILED", IDENTITY)


def source_digest(checkout: Path) -> str:
    """Changes when a tracked file, or a file that Git does not ignore, changes."""
    digest = hashlib.sha256()
    for command in (
        ["git", "rev-parse", "HEAD^{tree}"], ["git", "diff", "--binary", "HEAD"],
    ):
        digest.update(run(command, checkout, "SOURCE_DIGEST_FAILED").encode() + b"\0")
    untracked = run(["git", "ls-files", "-z", "--others", "--exclude-standard"], checkout, "SOURCE_DIGEST_FAILED")
    for name in filter(None, untracked.split("\0")):
        path = checkout / name
        content = os.readlink(path).encode() if path.is_symlink() else path.read_bytes()
        digest.update(name.encode() + b"\0" + hashlib.sha256(content).digest())
    return "sha256:" + digest.hexdigest()


def reader(checkout: Path) -> Callable[[str], str]:
    """Reads one source file once. IntelliJ counts a CRLF as one character, and `read_text` does too."""
    cache: dict[str, str] = {}

    def read(file: str) -> str:
        if file not in cache:
            path = checkout / file
            if not path.is_file():
                raise ContractError(f"{file}: the answer names a file that the checkout does not have")
            cache[file] = path.read_text(encoding="utf-8")
        return cache[file]

    return read
