#!/usr/bin/env python3
"""A scripted `gh` for publication tests: it answers only the finite calls that a case expects.

Each call starts this file as a new process. It imports only the standard library, so a case
with dozens of calls does not pay for the release modules on every call.
"""

from __future__ import annotations

import json
import os
import sys
from dataclasses import asdict, dataclass
from pathlib import Path


@dataclass
class ScriptedCall:
    arguments: list[str]
    stdout: str = ""
    exit_code: int = 0
    upload: bool = False
    retained_validation: str | None = None
    payload: str | None = None
    retained_files: tuple[str, ...] | None = None
    retained_payload: tuple[str, ...] = ()


@dataclass
class GhScript:
    calls: list[ScriptedCall]
    consumed: int = 0


@dataclass
class GhInvocation:
    arguments: list[str]


def scripted_gh(state: Path, calls: Path, violation: Path, arguments: list[str]) -> int:
    """Respond only to the case's finite external calls; never delegate to GitHub."""
    try:
        raw = json.loads(state.read_text())
        script = GhScript([ScriptedCall(**call) for call in raw["calls"]], raw["consumed"])
        if script.consumed >= len(script.calls):
            raise AssertionError("unexpected extra GitHub call")
        expected = script.calls[script.consumed]
        if expected.upload:
            if arguments[:-1] != expected.arguments[:-1]:
                raise AssertionError("unexpected release upload command")
            source, observed = Path(expected.arguments[-1]), Path(arguments[-1])
            if source.name != observed.name or source.read_bytes() != observed.read_bytes():
                raise AssertionError("unexpected release upload bytes")
        elif expected.retained_validation is not None or expected.retained_files is not None:
            if arguments[:-1] != expected.arguments:
                raise AssertionError("unexpected validation download command")
            destination = Path(arguments[-1])
            if (
                destination.is_symlink()
                or not destination.is_dir()
                or destination.resolve().parent != Path(os.environ["TMPDIR"]).resolve()
            ):
                raise AssertionError("validation download must use an owned temporary directory")
            if expected.retained_validation is not None:
                (destination / "validation.json").write_bytes(
                    Path(expected.retained_validation).read_bytes()
                )
            for name in expected.retained_files or ():
                source = Path(name)
                (destination / source.name).write_bytes(source.read_bytes())
            if expected.retained_payload:
                payload = destination / "payload"
                payload.mkdir()
                for name in expected.retained_payload:
                    source = Path(name)
                    (payload / source.name).write_bytes(source.read_bytes())
        elif arguments != expected.arguments:
            raise AssertionError(
                f"unexpected GitHub command: {arguments!r}; expected {expected.arguments!r}"
            )
        if expected.payload is not None and json.loads(sys.stdin.read()) != json.loads(
            expected.payload
        ):
            raise AssertionError("unexpected GitHub request body")
        with calls.open("a") as log:
            log.write(json.dumps(asdict(GhInvocation(arguments))) + "\n")
        script.consumed += 1
        state.write_text(json.dumps(asdict(script)))
        sys.stdout.write(expected.stdout)
        return expected.exit_code
    except Exception as error:
        violation.write_text(f"{type(error).__name__}: {error}\n")
        return 97


if __name__ == "__main__":
    if len(sys.argv) < 4:
        sys.stderr.write("usage: scripted_gh.py STATE CALLS VIOLATION [GH ARGUMENTS...]\n")
        raise SystemExit(2)
    state, calls, violation = (Path(argument) for argument in sys.argv[1:4])
    raise SystemExit(scripted_gh(state, calls, violation, sys.argv[4:]))
