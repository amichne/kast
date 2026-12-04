"""Run existing documentation contract checks with a publication-bound receipt."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Literal

from publication import Failure, InputDigest, State, snapshot

ROOT = Path(__file__).resolve().parents[3]
type CheckState = Literal[State.PASSED, State.FAILED]


@dataclass(frozen=True, slots=True)
class Command:
    arguments: tuple[str, ...]
    directory: str = "."


@dataclass(frozen=True, slots=True)
class Step:
    name: str
    commands: tuple[Command, ...]


@dataclass(frozen=True, slots=True)
class ProcessResult:
    returncode: int
    stdout: str
    stderr: str


@dataclass(frozen=True, slots=True)
class Check:
    name: str
    status: CheckState
    evidence: tuple[InputDigest, ...]
    reason: str


@dataclass(frozen=True, slots=True)
class Receipt:
    sourceRevision: str
    inputs: tuple[InputDigest, ...]
    checks: tuple[Check, ...]
    limits: tuple[str, ...]
    status: Literal["completed", "failed"]
    kind: Literal["KAST_DOCUMENTATION_PROSE"] = "KAST_DOCUMENTATION_PROSE"
    schemaVersion: Literal[1] = 1


@dataclass(frozen=True, slots=True)
class CommandLog:
    command: Command
    result: ProcessResult | Failure


@dataclass(frozen=True, slots=True)
class Summary:
    status: Literal["FAILED", "completed", "failed"]
    report: str


def plan(root: Path, mint: str) -> tuple[Step, ...]:
    uv = ("uv", "run", "--locked", "--project", "docs/internal/tooling", "python")
    return (
        Step(
            "terminology",
            (
                Command(
                    (
                        *uv,
                        "docs/internal/tooling/check_glossary.py",
                        "docs/glossary.json",
                        "README.md",
                        "docs",
                    )
                ),
            ),
        ),
        Step(
            "examples",
            (
                Command(
                    (
                        str(root / "gradlew"),
                        ":app-server:test",
                        "--rerun",
                        "--tests",
                        "io.github.amichne.kast.appserver.query.PublicToolContractTest",
                        "--tests",
                        "io.github.amichne.kast.appserver.query.PublicToolRecipeTest",
                        "--console=plain",
                    )
                ),
                Command(
                    (
                        "uv",
                        "run",
                        "--locked",
                        "--project",
                        "packaging",
                        "python",
                        "packaging/tests/test-installer-entrypoint.py",
                    )
                ),
            ),
        ),
        Step("mint-validate", (Command((mint, "validate"), "docs/public"),)),
        Step("broken-links", (Command((mint, "broken-links"), "docs/public"),)),
        Step(
            "callable-parity",
            (
                Command((sys.executable, "docs/internal/tooling/callables/build.py", "--check")),
                Command(
                    (
                        str(root / "gradlew"),
                        ":cli:verifyMintlifyCallableReference",
                        "--console=plain",
                    )
                ),
            ),
        ),
        Step(
            "glossary-parity",
            (
                Command(
                    (
                        *uv,
                        "docs/internal/tooling/check_glossary.py",
                        "docs/glossary.json",
                        "--check-render",
                        "docs/GLOSSARY.md",
                        "--check-public-render",
                        "docs/public/glossary.mdx",
                    )
                ),
            ),
        ),
    )


def run_command(root: Path, command: Command) -> ProcessResult | Failure:
    executable = shutil.which(command.arguments[0])
    if executable is None:
        return Failure("process", "Missing executable: " + command.arguments[0])
    try:
        result = subprocess.run(
            (executable, *command.arguments[1:]),
            cwd=root / command.directory,
            env=dict(os.environ),
            capture_output=True,
            text=True,
            timeout=1800,
            check=False,
        )
    except (OSError, UnicodeError, subprocess.TimeoutExpired) as error:
        return Failure("process", type(error).__name__ + " at " + command.arguments[0])
    return ProcessResult(result.returncode, result.stdout, result.stderr)


def run(root: Path, output: Path, mint: str) -> Receipt | Failure:
    if not output.resolve().is_relative_to((root / "build").resolve()):
        return Failure(
            "output", "Contract evidence must reside under the repository build directory"
        )
    before = snapshot(root)
    if isinstance(before, Failure):
        return before
    output.mkdir(parents=True, exist_ok=True)
    checks: list[Check] = []

    def evidence(path: Path) -> InputDigest:
        return InputDigest(
            path.relative_to(root).as_posix(), hashlib.sha256(path.read_bytes()).hexdigest()
        )

    for step in plan(root, mint):
        refs: list[InputDigest] = []
        state: CheckState = State.PASSED
        reason = "The named existing procedure passed"
        for index, command in enumerate(step.commands):
            result = run_command(root, command)
            log = output / f"{step.name}-{index}.json"
            log.write_text(json.dumps(asdict(CommandLog(command, result)), indent=2) + "\n")
            refs.append(evidence(log))
            if isinstance(result, Failure):
                state, reason = State.FAILED, result.detail
                break
            if result.returncode != 0:
                state, reason = State.FAILED, "The procedure exited " + str(result.returncode)
        checks.append(Check(step.name, state, tuple(refs), reason))
    after = snapshot(root)
    if isinstance(after, Failure) or before != after:
        checks.append(
            Check(
                "candidate-identity",
                State.FAILED,
                (),
                "Candidate inputs changed during assessment",
            )
        )
    return Receipt(
        before.sourceRevision,
        before.inputs,
        tuple(checks),
        (
            "Contract checks do not establish reader comprehension, native task execution, or current semantic truth.",
            "Historical request captures remain revision-scoped and do not establish current request admission.",
        ),
        "completed" if all(check.status == State.PASSED for check in checks) else "failed",
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--root", type=Path, default=ROOT)
    _ = parser.add_argument(
        "--output", type=Path, default=Path("build/reports/documentation/prose")
    )
    _ = parser.add_argument(
        "--mint-bin", type=Path, default=Path(".github/tools/mintlify/node_modules/.bin/mint")
    )
    _ = parser.add_argument(
        "--report", type=Path, default=Path("build/reports/documentation/prose-receipt.json")
    )
    args = parser.parse_args()
    root = args.root.resolve()
    try:
        result = run(
            root,
            (root / args.output).resolve(),
            str((root / args.mint_bin).resolve()),
        )
    except (OSError, UnicodeError) as error:
        result = Failure("evidence-write", type(error).__name__)
    report = root / args.report
    report.parent.mkdir(parents=True, exist_ok=True)
    report.write_text(json.dumps(asdict(result), indent=2) + "\n")
    print(
        json.dumps(
            asdict(
                Summary(result.type if isinstance(result, Failure) else result.status, str(report))
            )
        )
    )
    return 2 if isinstance(result, Failure) else 0 if result.status == "completed" else 1


if __name__ == "__main__":
    raise SystemExit(main())
