#!/usr/bin/env python3
"""Check every checked-in generated artifact against its source, or regenerate it with --write.

Each artifact names the source to edit, so a reader who finds a stale or hand-edited output
changes the source and regenerates it instead of editing the output. `mise run ship` runs the
check first, so a stale output fails in seconds instead of after the full pull-request checks.
"""

from __future__ import annotations

import argparse
import subprocess
import sys
from collections.abc import Sequence
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from typing import Protocol

ROOT = Path(__file__).resolve().parents[3]
# ship.py matches this word in a failed step's output to name the fix.
REJECTED = "GENERATED_REJECTED"


class Artifact(StrEnum):
    INSTALLER = "installer"
    QUERY_PROJECTIONS = "query-projections"
    OKF_PAGES = "okf-pages"
    CALLABLE_PAGES = "callable-pages"


class Mode(StrEnum):
    CHECK = "check"
    WRITE = "write"


@dataclass(frozen=True, slots=True)
class Generator:
    sources: tuple[str, ...]
    prepare: tuple[tuple[str, ...], ...]
    check: tuple[str, ...]
    write: tuple[str, ...]


DOCS_PYTHON = ("uv", "run", "--locked", "--project", "docs/internal/tooling", "python")
MARKDOWN_DEPENDENCIES = ("npm", "ci", "--ignore-scripts", "--engine-strict", "--prefix", "docs/internal/tooling/markdown")


def generator(artifact: Artifact) -> Generator:
    match artifact:
        case Artifact.INSTALLER:
            script = ("uv", "run", "--locked", "--project", "packaging", "python",
                      "packaging/internal/bootstrap/generate_bootstrap.py")
            return Generator(("packaging/internal/bootstrap/bootstrap.sh.in",), (), (*script, "--check"), script)
        case Artifact.QUERY_PROJECTIONS:
            script = ("python3", "packaging/internal/query/generate-public-query.py")
            return Generator(
                ("app-server/src/main/resources/io/github/amichne/kast/appserver/query/tools.schema.json",
                 "cli/src/main/resources/query-delivery.schema.json"),
                (), (*script, "--check"), script,
            )
        case Artifact.OKF_PAGES:
            script = (*DOCS_PYTHON, "docs/internal/tooling/okf_public.py")
            return Generator(("docs/okf-public.json", "openwiki/"), (MARKDOWN_DEPENDENCIES,),
                             (*script, "--check"), (*script, "--write"))
        case Artifact.CALLABLE_PAGES:
            script = ("python3", "docs/internal/tooling/callables/build.py")
            return Generator(("docs/public/reference/callables.openapi.json",), (), (*script, "--check"), script)


class Executor(Protocol):
    def __call__(self, command: tuple[str, ...], *, cwd: Path) -> int: ...


def execute(command: tuple[str, ...], *, cwd: Path) -> int:
    try:
        return subprocess.run(command, cwd=cwd, stdin=subprocess.DEVNULL, check=False).returncode
    except OSError as error:
        print(f"generated: cannot start {command[0]}: {error}", file=sys.stderr, flush=True)
        return 127


@dataclass(frozen=True, slots=True)
class Current:
    artifact: Artifact


@dataclass(frozen=True, slots=True)
class Written:
    artifact: Artifact


@dataclass(frozen=True, slots=True)
class Rejected:
    artifact: Artifact
    command: tuple[str, ...]
    exit_code: int


Outcome = Current | Written | Rejected


def run_one(artifact: Artifact, mode: Mode, root: Path, executor: Executor) -> Outcome:
    selected = generator(artifact)
    for command in selected.prepare:
        if code := executor(command, cwd=root):
            return Rejected(artifact, command, code)
    command = selected.check if mode is Mode.CHECK else selected.write
    if code := executor(command, cwd=root):
        return Rejected(artifact, command, code)
    match mode:
        case Mode.CHECK:
            return Current(artifact)
        case Mode.WRITE:
            return Written(artifact)


def describe(outcome: Outcome) -> str:
    match outcome:
        case Current(artifact):
            return f"generated: {artifact.value} is current"
        case Written(artifact):
            return f"generated: wrote {artifact.value}"
        case Rejected(artifact, command, code):
            sources = ", ".join(generator(artifact).sources)
            return (f"generated: {REJECTED} {artifact.value}: `{' '.join(command)}` exited {code}. "
                    f"Edit {sources}, never the output; regenerate with `mise run generated --write {artifact.value}`")


def run(artifacts: Sequence[Artifact], mode: Mode, root: Path, executor: Executor) -> tuple[Outcome, ...]:
    return tuple(run_one(artifact, mode, root, executor) for artifact in artifacts)


def main(arguments: Sequence[str] | None = None, root: Path = ROOT, executor: Executor = execute) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--write", action="store_true", help="regenerate instead of checking")
    _ = parser.add_argument("artifacts", nargs="*", choices=[artifact.value for artifact in Artifact],
                            metavar="ARTIFACT", help=f"any of: {', '.join(artifact.value for artifact in Artifact)}; default all")
    args = parser.parse_args(arguments)
    names: list[str] = args.artifacts
    selected = tuple(Artifact(name) for name in names) or tuple(Artifact)
    outcomes = run(selected, Mode.WRITE if args.write else Mode.CHECK, root, executor)
    for outcome in outcomes:
        print(describe(outcome), flush=True)
    return 1 if any(isinstance(outcome, Rejected) for outcome in outcomes) else 0


if __name__ == "__main__":
    sys.exit(main())
