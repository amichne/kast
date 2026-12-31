"""Check each closure claim of Kast on small Gradle projects whose correct answers are written by hand.

`fixtures/closure/` holds the projects. A comment such as `//#charge-first` names its source line. Each case of
`closure-cases.json` holds a `kast` command and the lines that the answer must hold, read from the source and never
from Kast. A claim has a positive case and, where one can exist, an empty case and a case that Kast must refuse. A
wrong complete answer is the worst result: Kast says that the list is complete, and the list is not the expected one.

Usage:
  python closure_fixture.py prepare --out DIR [--init-script FILE]
  python closure_fixture.py run --workspaces DIR [--kast KAST] [--jobs N] [--only TEXT ...] [--fail-on LEVEL]
      [--out REPORT.json]

`prepare` copies the projects into DIR, gives each one this repository's Gradle wrapper and one commit, and compiles
it. ANDROID_HOME names the Android SDK for the Android project. `run` exits 1 when an answer differs from its case.
With `--fail-on wrong-answer`, an answer that is only not complete is reported and does not fail the run.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
from collections import Counter
from collections.abc import Iterable, Mapping, Sequence
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import Any

HERE = Path(__file__).resolve().parent
REPOSITORY = HERE.parent.parent
FIXTURE = REPOSITORY / "fixtures" / "closure"
CASES = HERE / "closure-cases.json"
SCHEMA = "kast.answer-truth.closure-cases.v1"
TIMEOUT_SECONDS = 600
COMPILE_TASKS = {
    "android": (
        ":app:compileDemoDebugAndroidTestKotlin",
        ":app:compileDemoDebugUnitTestKotlin",
        ":data:compileDemoDebugUnitTestKotlin",
        ":shared:compileKotlinJvm",
    ),
    "jvm": ("classes", "testClasses"),
    "shapes": (
        ":core:classes",
        ":languages:classes",
        ":lombok:classes",
        ":plugins:classes",
        ":shared:compileTestKotlinJvm",
        ":shared:compileKotlinJs",
        ":targets:compileKotlinJvm",
        ":tools:classes",
    ),
}
# The Android plugin and Kast read the location of the SDK from `local.properties`, as in each Android checkout.
ANDROID_PROJECT = "android"
# The commands whose JSON `rows` and `read` can read. `kast query` states its completeness in another form.
READABLE_COMMANDS = frozenset(
    {"affected", "callees", "callers", "find", "impact", "implementations", "recipe", "uses", "walk"}
)
COMPLETE_EXIT = 0
INCOMPLETE_EXIT = 10
_MARKER = re.compile(r"//#([a-z0-9][a-z0-9-]*)\s*$")
_IDENTITY = (
    *("-c", "user.name=closure-fixture"),
    *("-c", "user.email=closure-fixture@invalid"),
    *("-c", "commit.gpgsign=false"),
    *("-c", "core.hooksPath=/dev/null"),
)

Json = dict[str, Any]


class Claim(Exception):
    """An input that this tool cannot use. The message names it."""


class Kind(Enum):
    POSITIVE = "positive"
    EMPTY = "empty"
    REFUSAL = "refusal"


class Verdict(Enum):
    MATCH = "MATCH"
    WRONG_COMPLETE = "WRONG_COMPLETE"
    WRONG_ROWS = "WRONG_ROWS"
    NOT_COMPLETE = "NOT_COMPLETE"
    NOT_REFUSED = "NOT_REFUSED"
    NO_ANSWER = "NO_ANSWER"


class FailOn(Enum):
    """Which verdicts fail a run. A release needs every case to match. A gate on each build stops wrong answers."""

    DIFFERENCE = "difference"
    WRONG_ANSWER = "wrong-answer"


def fails(verdict: Verdict, level: FailOn) -> bool:
    match verdict:
        case Verdict.MATCH:
            return False
        case Verdict.NOT_COMPLETE:
            # Kast states that it does not know. That is a weaker answer and not a wrong one.
            return level is FailOn.DIFFERENCE
        case Verdict.WRONG_COMPLETE | Verdict.WRONG_ROWS | Verdict.NOT_REFUSED | Verdict.NO_ANSWER:
            # NO_ANSWER fails too: a run in which Kast did not answer shows nothing.
            return True


@dataclass(frozen=True, order=True)
class Line:
    path: str
    number: int


@dataclass(frozen=True)
class Edit:
    """One replacement on a marked line. It exists only while its case runs."""

    marker: str
    old: str
    new: str


@dataclass(frozen=True)
class Case:
    id: str
    claim: str
    kind: Kind
    project: str
    command: tuple[str, ...]
    rows: tuple[str, ...]
    # Each earlier command keeps a result. `{NAME}` in the command stands for that result's reference.
    sets: Mapping[str, tuple[str, ...]]
    edits: tuple[Edit, ...]


@dataclass(frozen=True)
class Reply:
    """One JSON document that Kast printed, with its exit status."""

    exit: int
    document: Json


@dataclass(frozen=True)
class Answer:
    exit: int
    complete: bool
    rows: tuple[str, ...]


@dataclass(frozen=True)
class NoAnswer:
    exit: int
    detail: str


@dataclass(frozen=True)
class Graded:
    case: Case
    verdict: Verdict
    detail: str


def markers(project: Path) -> dict[str, Line]:
    """Each marker of one project with its line. One name for two lines is an error."""
    found: dict[str, Line] = {}
    for path in sorted([*project.rglob("*.kt"), *project.rglob("*.java")]):
        relative = path.relative_to(project)
        if "build" in relative.parts:
            continue
        for number, text in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if match := _MARKER.search(text):
                if match[1] in found:
                    raise Claim(f"MARKER_REPEATED: {match[1]}")
                found[match[1]] = Line(relative.as_posix(), number)
    return found


def _case(raw: Json) -> Case:
    kind = Kind(raw["kind"])
    rows = tuple(sorted(raw["rows"]))
    if (kind is Kind.EMPTY) != (not rows) and kind is not Kind.REFUSAL:
        raise Claim(f"CASE_KIND: {raw['id']}")
    if raw["command"][0] not in READABLE_COMMANDS:
        raise Claim(f"CASE_COMMAND: {raw['id']}: {raw['command'][0]}")
    return Case(
        id=raw["id"],
        claim=raw["claim"],
        kind=kind,
        project=raw["project"],
        command=tuple(raw["command"]),
        rows=rows,
        sets={name: tuple(command) for name, command in raw.get("sets", {}).items()},
        edits=tuple(Edit(edit["marker"], edit["old"], edit["new"]) for edit in raw.get("edits", [])),
    )


def load_cases(path: Path = CASES) -> list[Case]:
    document = json.loads(path.read_text(encoding="utf-8"))
    if document.get("schema") != SCHEMA:
        raise Claim(f"CASES_SCHEMA: {path}")
    cases = [_case(raw) for raw in document["cases"]]
    for name, count in Counter(case.id for case in cases).items():
        if count > 1:
            raise Claim(f"CASE_REPEATED: {name}")
    return cases


def arguments(command: Sequence[str], lines: Mapping[str, Line], sets: Mapping[str, str]) -> list[str]:
    """`NAME@MARKER` selects the declaration NAME on the marked line. `{SET}` is an earlier result."""
    out: list[str] = []
    for token in command:
        name, separator, marker = token.partition("@")
        if separator:
            line = lines[marker]
            out += ["--name", name, "--file", line.path, "--line", str(line.number)]
        elif token.startswith("{") and token.endswith("}"):
            out.append(sets[token[1:-1]])
        else:
            out.append(token)
    return out


def _place(path: str, number: int, names: Mapping[Line, str]) -> str:
    return names.get(Line(path, number), f"{path}:{number}")


def _located(row: Json, names: Mapping[Line, str]) -> str:
    if "line" in row:
        return _place(row["file"], row["line"], names)
    if "context" in row:
        return f"{row['target']} {row['context']} {row['owner'] or 'no owner'}"
    # A declaration of a set operation has its name and file only.
    return str(row["name"])


def _site(text: str, names: Mapping[Line, str]) -> str:
    path, _, number = text.rpartition(":")
    return _place(path, int(number), names)


def rows(answer: Json, names: Mapping[Line, str]) -> tuple[str, ...]:
    """Every row of one answer, in the form that a case uses."""
    out: list[str] = []
    for caller in answer.get("callers", []):
        out += [f"{caller['caller']}@{_located(use, names)}" for use in caller["uses"]]
    referenced = "reference:" if "callers" in answer else ""
    out += [referenced + _located(row, names) for row in answer.get("callable_reference_sites", [])]
    for key in ("items", "uses", "declarations"):
        out += [_located(row, names) for row in answer.get(key, [])]
    out += [f"{row['depth']}:{_located(row, names)}" for row in answer.get("records", [])]
    for changed in answer.get("changed", []):
        out += [f"{changed['name']}:{_site(use, names)}" for use in (*changed["production"], *changed["tests"])]
    for path in answer.get("value_paths", []):
        last = path["steps"][-1]["to"]
        out.append(f"path:{_place(last['file'], last['placement']['start']['line'], names)}")
    return tuple(sorted(set(out)))


def ask(kast: str, workspace: Path, command: Sequence[str]) -> Reply | NoAnswer:
    done = subprocess.run(
        [kast, *command, "--json"],
        cwd=workspace,
        capture_output=True,
        text=True,
        timeout=TIMEOUT_SECONDS,
        check=False,
    )
    try:
        document = json.loads(done.stdout)
    except json.JSONDecodeError:
        return NoAnswer(done.returncode, (done.stdout + done.stderr)[-500:])
    if not isinstance(document, dict):
        return NoAnswer(done.returncode, done.stdout[-500:])
    return Reply(done.returncode, document)


def read(reply: Reply | NoAnswer, names: Mapping[Line, str]) -> Answer | NoAnswer:
    if isinstance(reply, NoAnswer):
        return reply
    complete = reply.document.get("completeness", {}).get("state") == "COMPLETE"
    if reply.exit != (COMPLETE_EXIT if complete else INCOMPLETE_EXIT):
        return NoAnswer(reply.exit, json.dumps(reply.document)[:500])
    return Answer(reply.exit, complete, rows(reply.document, names))


def grade(case: Case, answer: Answer | NoAnswer) -> Graded:
    if isinstance(answer, NoAnswer):
        return Graded(case, Verdict.NO_ANSWER, f"exit {answer.exit}: {answer.detail}")
    detail = f"exit {answer.exit}, expected {list(case.rows)}, received {list(answer.rows)}"
    same = answer.rows == case.rows
    if case.kind is Kind.REFUSAL:
        if answer.complete:
            return Graded(case, Verdict.NOT_REFUSED, detail)
        return Graded(case, Verdict.MATCH if same else Verdict.WRONG_ROWS, "" if same else detail)
    if not answer.complete:
        return Graded(case, Verdict.NOT_COMPLETE, detail)
    return Graded(case, Verdict.MATCH if same else Verdict.WRONG_COMPLETE, "" if same else detail)


def _keep_sets(kast: str, workspace: Path, case: Case, lines: Mapping[str, Line]) -> dict[str, str] | NoAnswer:
    kept: dict[str, str] = {}
    for name, command in case.sets.items():
        reply = ask(kast, workspace, arguments(command, lines, kept))
        if isinstance(reply, NoAnswer):
            return reply
        if "result" not in reply.document:
            return NoAnswer(reply.exit, f"no result for {name}: {json.dumps(reply.document)[:400]}")
        kept[name] = reply.document["result"]
    return kept


def check(kast: str, workspaces: Path, case: Case) -> Graded:
    workspace = workspaces / case.project
    lines = markers(workspace)
    original = {edit.marker: (workspace / lines[edit.marker].path).read_bytes() for edit in case.edits}
    try:
        for edit in case.edits:
            _apply(workspace / lines[edit.marker].path, lines[edit.marker].number, edit)
        kept = _keep_sets(kast, workspace, case, lines)
        if isinstance(kept, NoAnswer):
            return grade(case, kept)
        names = {line: name for name, line in lines.items()}
        return grade(case, read(ask(kast, workspace, arguments(case.command, lines, kept)), names))
    finally:
        for marker in reversed(original):
            (workspace / lines[marker].path).write_bytes(original[marker])


def _apply(path: Path, number: int, edit: Edit) -> None:
    """An edit keeps the number of lines, so every marker stays on its line."""
    text = path.read_text(encoding="utf-8").splitlines(keepends=True)
    if text[number - 1].count(edit.old) != 1:
        raise Claim(f"EDIT_TEXT: {edit.marker}")
    text[number - 1] = text[number - 1].replace(edit.old, edit.new)
    path.write_text("".join(text), encoding="utf-8")


def run_cases(kast: str, workspaces: Path, cases: Sequence[Case], jobs: int) -> list[Graded]:
    """Cases that change a source file run alone, after the cases that only read."""
    reading = [case for case in cases if not case.edits]
    with ThreadPoolExecutor(jobs) as pool:
        graded = list(pool.map(lambda case: check(kast, workspaces, case), reading))
    return graded + [check(kast, workspaces, case) for case in cases if case.edits]


def summary(graded: Iterable[Graded]) -> dict[str, dict[str, int]]:
    """The number of matches for each claim, and each other verdict that occurred."""
    out: dict[str, Counter[str]] = {}
    for one in graded:
        out.setdefault(one.case.claim, Counter())[one.verdict.value] += 1
    return {claim: dict(sorted(counts.items())) for claim, counts in sorted(out.items())}


def android_sdk(environment: Mapping[str, str]) -> Path:
    location = environment.get("ANDROID_HOME", "")
    if not location or not Path(location).is_dir():
        raise Claim("ANDROID_HOME: set it to an Android SDK that holds the platform of `fixtures/closure/android`")
    return Path(location).resolve()


def prepare(out: Path, init_script: Path | None, sdk: Path) -> None:
    for project, tasks in COMPILE_TASKS.items():
        workspace = out / project
        shutil.copytree(FIXTURE / project, workspace)
        shutil.copy(FIXTURE / ".gitignore", workspace)
        shutil.copy(REPOSITORY / "gradlew", workspace)
        shutil.copytree(REPOSITORY / "gradle" / "wrapper", workspace / "gradle" / "wrapper")
        for command in (("init", "-q"), ("add", "-A"), (*_IDENTITY, "commit", "-qm", "Closure fixture")):
            subprocess.run(["git", *command], cwd=workspace, check=True)
        if project == ANDROID_PROJECT:
            (workspace / "local.properties").write_text(f"sdk.dir={sdk.as_posix()}\n", encoding="utf-8")
        initialized = ["-I", str(init_script.resolve())] if init_script else []
        subprocess.run(["./gradlew", "-q", *initialized, *tasks], cwd=workspace, check=True)
        print(workspace)


def cases_digest(path: Path = CASES) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(options: argparse.Namespace) -> int:
    started = time.monotonic()
    cases = [case for case in load_cases() if not options.only or any(text in case.id for text in options.only)]
    if not cases:
        raise Claim("NO_CASE_SELECTED")
    workspaces = options.workspaces.resolve()
    version = subprocess.run([options.kast, "--version"], capture_output=True, text=True, check=True).stdout.strip()
    graded = run_cases(options.kast, workspaces, cases, options.jobs)
    for one in graded:
        if one.verdict is not Verdict.MATCH:
            print(f"{one.verdict.value} {one.case.id}: {one.detail}")
    counts = Counter(one.verdict for one in graded)
    report = {
        "kast": version,
        "cases_sha256": cases_digest(),
        "seconds": round(time.monotonic() - started),
        "cases": len(graded),
        "verdicts": {verdict.value: counts[verdict] for verdict in Verdict},
        "claims": summary(graded),
    }
    print(json.dumps(report, indent=2))
    if options.out:
        differences = [
            {"id": one.case.id, "verdict": one.verdict.value, "detail": one.detail}
            for one in graded
            if one.verdict is not Verdict.MATCH
        ]
        options.out.write_text(json.dumps({**report, "differences": differences}, indent=2) + "\n", encoding="utf-8")
    return 1 if any(fails(one.verdict, options.fail_on) for one in graded) else 0


def main(argv: Sequence[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    preparing = commands.add_parser("prepare")
    preparing.add_argument("--out", type=Path, required=True)
    preparing.add_argument("--init-script", type=Path)
    running = commands.add_parser("run")
    running.add_argument("--workspaces", type=Path, required=True)
    running.add_argument("--kast", default="kast")
    running.add_argument("--jobs", type=int, default=4)
    running.add_argument("--only", nargs="+", default=[])
    running.add_argument("--fail-on", type=FailOn, choices=list(FailOn), default=FailOn.DIFFERENCE,
                         metavar="{" + ",".join(level.value for level in FailOn) + "}")
    running.add_argument("--out", type=Path)
    options = parser.parse_args(argv)
    try:
        if options.command == "prepare":
            prepare(options.out, options.init_script, android_sdk(os.environ))
            return 0
        return run(options)
    except Claim as problem:
        print(problem, file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
