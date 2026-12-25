"""Check that an edit which Kast verifies compiles, and that it does not change what existing code calls.

Each case adds one member to a type of http4k `core/core`:

- CAPTURE: an extension function `fun T.name(...)` of the module becomes the member `fun name(...)` of `T`, with
  the same body. In Kotlin a member wins over an extension, so existing calls can move to the new member.
- CONTROL: the same member with a name that no source holds. No existing call can move to it.

`ask` sends each case to `kast edit add-declaration`, records the receipt or the refusal, and restores the file.
`compile` applies each case itself, compiles the module and its tests, and compares the methods that each class
file names before and after. Kast has no part in that step. `report` joins the two:

- a VERIFIED edit that does not compile, or that moves an existing call, is WRONG;
- a refused edit that moves no compiled call is REFUSED. Kast also reads the modules that this build does not compile.

Usage:
  python edit_oracle.py ask --checkout DIR --cases N [--kast PATH] --out ANSWERS.jsonl
  python edit_oracle.py compile --checkout DIR --cases N --task TASK [--task ...] [--gradle-argument ARG ...] \\
      --out COMPILED.jsonl
  python edit_oracle.py report --answers ANSWERS.jsonl --compiled COMPILED.jsonl

Run `ask` and `compile` one after the other on a checkout with no tracked change and with compiled classes.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import time
from collections import Counter
from collections.abc import Callable, Iterator, Mapping, Sequence
from contextlib import contextmanager
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import Any

import closure_oracle as closure
import compiler_oracle as compiler

Record = dict[str, Any]
SOURCES = f"{closure.MODULE}/src/main/kotlin"
_EXTENSION = re.compile(r"^(?P<words>(?:(?:infix|operator) )*)fun (?P<type>[A-Z]\w*)\.(?P<name>\w+)\(", re.MULTILINE)


class Arm(Enum):
    CAPTURE = "CAPTURE"
    CONTROL = "CONTROL"


@dataclass(frozen=True)
class Case:
    arm: Arm
    type: str
    file: str
    line: int  # The line of the type's header.
    name: str
    declaration: str

    @property
    def id(self) -> str:
        return f"{self.arm.value}:{self.type}.{self.name}"


def member_text(text: str, start: int) -> str:
    """The top-level function that starts at `start`, up to the next line that starts another declaration."""
    lines = text[start:].split("\n")
    end = next((n for n, line in enumerate(lines) if n and re.match(r"[^\s)}]", line)), len(lines))
    return "\n".join(lines[:end]).rstrip()


def cases(files: Mapping[str, str], limit: int) -> list[Case]:
    """At most `limit` pairs: one CAPTURE and one CONTROL case for each, spread over the extension functions."""
    types: dict[str, list[tuple[str, int]]] = {}
    for path, text in sorted(files.items()):
        for number, line in enumerate(text.split("\n"), 1):
            header = re.match(r"(?:(?:data|sealed|abstract|open|fun) )*(?:class|interface) (\w+)\b", line)
            if header:
                types.setdefault(header[1], []).append((path, number))
    found: dict[str, tuple[Case, Case]] = {}
    for _, text in sorted(files.items()):
        for match in _EXTENSION.finditer(text):
            homes = types.get(match["type"], [])
            if len(homes) != 1:
                continue
            path, line = homes[0]
            name = match["name"]
            source = member_text(text, match.start())
            member = source.replace(f"fun {match['type']}.{name}(", f"fun {name}(", 1)
            fresh = f"{name}Zq"
            capture = Case(Arm.CAPTURE, match["type"], path, line, name, member)
            control = Case(Arm.CONTROL, match["type"], path, line, fresh,
                           member.replace(f"fun {name}(", f"fun {fresh}(", 1))
            found.setdefault(capture.id, (capture, control))
    pairs = list(found.values())
    chosen = pairs if len(pairs) <= limit else [pairs[i * len(pairs) // limit] for i in range(limit)]
    return [case for pair in chosen for case in pair]


def read_sources(checkout: Path) -> dict[str, str]:
    return {p.relative_to(checkout).as_posix(): p.read_text(encoding="utf-8")
            for p in sorted((checkout / SOURCES).rglob("*.kt"))}


def insert(text: str, case: Case) -> str:
    """The source with the member as the first member of the type, or in a new body when the type has none."""
    lines = text.split("\n")
    offset = len("\n".join(lines[: case.line - 1])) + (1 if case.line > 1 else 0)
    depth = 0
    for at in range(offset, len(text)):
        character = text[at]
        if character == "(":
            depth += 1
        elif character == ")":
            depth -= 1
        elif character == "{" and depth == 0:
            return f"{text[:at + 1]}\n    {case.declaration}\n{text[at + 1:]}"
        elif character == "\n" and depth == 0 and not re.match(r"\s*[:{,]", text[at + 1:]) and not text[:at].rstrip().endswith((",", ":")):
            return f"{text[:at]} {{\n    {case.declaration}\n}}{text[at:]}"
    raise ValueError(f"The type of {case.id} has no end")


@contextmanager
def restored(path: Path) -> Iterator[None]:
    original = path.read_bytes()
    try:
        yield
    finally:
        if path.read_bytes() != original:
            path.write_bytes(original)


def completed_ids(out: Path) -> set[str]:
    return {json.loads(line)["id"] for line in out.read_text().splitlines()} if out.exists() else set()


def target(kast: Callable[..., tuple[int, Record]], case: Case) -> str:
    """The one exact reference that `kast find` gives for the type of the case."""
    _, found = kast(["find", case.type, "--in", closure.MODULE, "--fields", "ref"])
    declarations = [d for d in found.get("declarations", []) if str(d.get("at", "")).startswith(case.file)]
    refs = {str(d["ref"]) for d in declarations if "ref" in d}
    if len(refs) != 1:
        raise SystemExit(f"NO_TARGET: {case.id} has {len(refs)} references")
    return refs.pop()


def next_action(answer: dict) -> str | None:
    """The action that Kast gives for a refused edit. `FIND_TARGET_AGAIN` asks for a new reference and one more try."""
    error = answer.get("document", answer).get("error") or {}
    return (error.get("explanation") or {}).get("next_action")


def command_ask(arguments: argparse.Namespace) -> None:
    checkout, out = Path(arguments.checkout).resolve(), Path(arguments.out)
    compiler._require_clean(checkout)

    def kast(command: Sequence[str], request: Record | None = None) -> tuple[int, Record]:
        run = subprocess.run([arguments.kast, *command, "--json"], cwd=checkout, capture_output=True, text=True,
                             input=json.dumps(request) if request else None, timeout=arguments.timeout, check=False)
        return run.returncode, json.loads(run.stdout) if run.stdout.strip() else {}

    done = completed_ids(out)
    with out.open("a", encoding="utf-8") as ledger:
        for case in cases(read_sources(checkout), arguments.cases):
            if case.id in done:
                continue
            path = checkout / case.file
            before, started = path.read_text(encoding="utf-8"), time.monotonic()
            for attempt in (1, 2):
                with restored(path):
                    status, answer = kast(["edit", "add-declaration", "--request", "-"],
                                          {"exact_target": target(kast, case), "declaration": case.declaration})
                    changed = path.read_text(encoding="utf-8") != before
                if next_action(answer) != "FIND_TARGET_AGAIN":
                    break
            ledger.write(json.dumps({"id": case.id, "status": status, "changed": changed, "answer": answer,
                                     "attempts": attempt, "seconds": round(time.monotonic() - started, 3)}) + "\n")
            ledger.flush()
    compiler._require_clean(checkout)


Calls = Mapping[str, tuple[str, ...]]


def method_calls(checkout: Path) -> dict[str, Calls]:
    """The calls of each method in each class file of the module, in the order of the instructions."""
    return {file.relative_to(checkout).as_posix(): closure.method_calls(file.read_bytes())
            for file in sorted((checkout / closure.MODULE / "build/classes").rglob("*.class"))}


def moved_calls(before: Mapping[str, Calls], after: Mapping[str, Calls]) -> list[str]:
    """The methods that no longer make the same calls in the same order, each with its first different call."""
    moved = []
    for file, methods in before.items():
        for method, calls in methods.items():
            now = after.get(file, {}).get(method, ())
            if now != calls:
                first = next((a for a, b in zip(calls, now) if a != b), "another number of calls")
                moved.append(f"{file}: {method}: {first}")
    return sorted(moved)


def command_compile(arguments: argparse.Namespace) -> None:
    checkout, out = Path(arguments.checkout).resolve(), Path(arguments.out)
    compiler._require_clean(checkout)
    command = ["./gradlew", *arguments.gradle_argument, "--console=plain", "--no-build-cache", *arguments.task]

    def build() -> tuple[bool, str]:
        run = subprocess.run(command, cwd=checkout, capture_output=True, text=True, check=False)
        return run.returncode == 0, run.stdout + run.stderr

    passed, output = build()
    if not passed:
        raise SystemExit(f"BASELINE_FAILED: {output[-2000:]}")
    before = method_calls(checkout)
    done = completed_ids(out)
    with out.open("a", encoding="utf-8") as ledger:
        for case in cases(read_sources(checkout), arguments.cases):
            if case.id in done:
                continue
            path = checkout / case.file
            with restored(path):
                path.write_text(insert(path.read_text(encoding="utf-8"), case), encoding="utf-8")
                passed, output = build()
                moved = moved_calls(before, method_calls(checkout)) if passed else []
            ledger.write(json.dumps({"id": case.id, "compiled": passed, "moved": moved,
                                     "error": None if passed else compiler.first_error(output, checkout)}) + "\n")
            ledger.flush()
    build()
    compiler._require_clean(checkout)


class Outcome(Enum):
    VERIFIED_AND_UNCHANGED = "VERIFIED_AND_UNCHANGED"
    WRONG = "WRONG"
    REFUSED_CAPTURE = "REFUSED_CAPTURE"
    REFUSED_COMPILE_ERROR = "REFUSED_COMPILE_ERROR"
    REFUSED = "REFUSED"


def outcome(answer: Record, compiled: Record) -> Outcome:
    if answer["status"] == 0:
        return Outcome.VERIFIED_AND_UNCHANGED if compiled["compiled"] and not compiled["moved"] else Outcome.WRONG
    if answer["changed"]:
        return Outcome.WRONG  # A refused edit must leave the file as it was.
    if not compiled["compiled"]:
        return Outcome.REFUSED_COMPILE_ERROR
    return Outcome.REFUSED_CAPTURE if compiled["moved"] else Outcome.REFUSED


def command_report(arguments: argparse.Namespace) -> None:
    def ledger(path: str) -> dict[str, Record]:
        return {row["id"]: row for row in map(json.loads, Path(path).read_text(encoding="utf-8").splitlines())}

    answers, compiled = ledger(arguments.answers), ledger(arguments.compiled)
    if set(answers) != set(compiled):
        raise SystemExit("CASES_DIFFER: the two files do not hold the same cases")
    counts: Counter[tuple[str, str]] = Counter()
    for key, answer in answers.items():
        found = outcome(answer, compiled[key])
        counts[key.split(":")[0], found.value] += 1
        if found in (Outcome.WRONG, Outcome.REFUSED):
            reply = answer["answer"]
            message = ((reply.get("document", reply).get("error") or {}).get("explanation") or {}).get("reason", "")
            print(f"{found.value} {key} {compiled[key]['error'] or compiled[key]['moved'][:2]} {message}")
    for (arm, name), count in sorted(counts.items()):
        print(f"{arm:8} {name:24} {count}")


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(required=True)
    ask, build, report = (commands.add_parser(name) for name in ("ask", "compile", "report"))
    for command, run in ((ask, command_ask), (build, command_compile)):
        command.set_defaults(run=run)
        command.add_argument("--checkout", required=True)
        command.add_argument("--cases", type=int, required=True)
        command.add_argument("--out", required=True)
    ask.add_argument("--kast", default="kast")
    ask.add_argument("--timeout", type=float, default=600)
    build.add_argument("--task", action="append", required=True)
    build.add_argument("--gradle-argument", action="append", default=[])
    report.set_defaults(run=command_report)
    report.add_argument("--answers", required=True)
    report.add_argument("--compiled", required=True)
    arguments = parser.parse_args(argv)
    arguments.run(arguments)


if __name__ == "__main__":
    main(sys.argv[1:])
