#!/usr/bin/env python3
"""Check the installed Kast against the study's pinned repositories. No agent starts and no model is called.

    kast_check.py run      check each task, print the tables, and exit 1 when a result is worse than its expectation
    kast_check.py tasks    the task ids as a JSON list, one CI job for each
    kast_check.py record   make the results of a finished run the new expectations

A task gets one of two checks. FULL compares the sites of `kast uses` with the compiler's site list. READINESS asks
only if Kast answers at all, about a declaration that has nothing to do with the migration. Until the pilot has ended,
each repository of a pilot task gets READINESS: a comparison there would make the pilot tasks test data for Kast.
The end of the pilot is read from the commit (`records/results.json`), so no option can turn the comparison on early.

Each value of the machine comes from an argument or an environment variable. A missing one stops with a named error.
"""

from __future__ import annotations

import argparse
import json
import re
import shutil
import subprocess
import sys
import time
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path

import episode_runner
import pilot
import site_oracle
import task_builder
from pilot import KastBuild
from site_oracle import Declaration, TaskError

HERE = Path(__file__).resolve().parent
EXPECTATIONS = "kast-check-expectations.json"
FREE_DRAFTS = "kast-check-drafts.json"
PILOT_RESULTS = "records/results.json"


class Check(Enum):
    FULL = "FULL"
    READINESS = "READINESS"


@dataclass(frozen=True)
class Base:
    """What a checkout of a task needs."""

    id: str
    repository: str
    commit: str
    compile_tasks: tuple[str, ...]
    java_version: str


@dataclass(frozen=True)
class Comparable:
    """A task whose declaration Kast may be asked about, with the compiler's site list."""

    base: Base
    declaration: Declaration
    sites: frozenset[str]


@dataclass(frozen=True)
class Reserved:
    """A task of a pilot repository. It holds no site list and no line to query, only what the control must avoid."""

    base: Base
    avoid_name: str
    avoid_file: str


Subject = Comparable | Reserved


def check_of(subject: Subject) -> Check:
    match subject:
        case Comparable():
            return Check.FULL
        case Reserved():
            return Check.READINESS


# What Kast answered to one `kast uses`.


@dataclass(frozen=True)
class CompleteAnswer:
    sites: frozenset[str]


@dataclass(frozen=True)
class NotComplete:
    gaps: tuple[str, ...]


@dataclass(frozen=True)
class Rejected:
    reason: str
    roots: tuple[str, ...]  # The source roots that Kast names as not imported.


@dataclass(frozen=True)
class Unreadable:
    detail: str


Answer = CompleteAnswer | NotComplete | Rejected | Unreadable


# The closed result of one task: NotComplete, Rejected and Unreadable pass through.


@dataclass(frozen=True)
class SameSites:
    count: int


@dataclass(frozen=True)
class Answered:
    """READINESS: Kast gave a complete answer about the control. Its rows are dropped."""


@dataclass(frozen=True)
class OmitsSites:
    """A complete answer that omits a compiler site. This is a Kast defect."""

    omitted: tuple[str, ...]
    extra: tuple[str, ...]


@dataclass(frozen=True)
class ExtraSites:
    """A complete answer with each compiler site, and a site that the compiler list does not hold."""

    extra: tuple[str, ...]


@dataclass(frozen=True)
class NotReady:
    detail: str


@dataclass(frozen=True)
class NotPrepared:
    """The base did not check out or build here, so Kast was not asked."""

    name: str
    detail: str


Result = SameSites | Answered | OmitsSites | ExtraSites | NotComplete | Rejected | Unreadable | NotReady | NotPrepared


class State(Enum):
    """The recorded name of each result, from best to worst."""

    SAME_SITES = "SAME_SITES"
    ANSWERED = "ANSWERED"
    EXTRA_SITES = "EXTRA_SITES"
    NOT_COMPLETE = "NOT_COMPLETE"
    REJECTED = "REJECTED"
    UNREADABLE_ANSWER = "UNREADABLE_ANSWER"
    NOT_READY = "NOT_READY"
    NOT_PREPARED = "NOT_PREPARED"
    OMITS_SITES = "OMITS_SITES"

    @property
    def rank(self) -> int:
        # SAME_SITES and ANSWERED are the best result of their check.
        return max(list(State).index(self), 1)


@dataclass(frozen=True)
class Finding:
    """A result in the form that is recorded and compared: the state, and the facts that a later run can add to."""

    state: State
    details: tuple[str, ...]


def finding(result: Result) -> Finding:
    match result:
        case SameSites():
            return Finding(State.SAME_SITES, ())
        case Answered():
            return Finding(State.ANSWERED, ())
        case OmitsSites(omitted=omitted, extra=extra):
            return Finding(State.OMITS_SITES, (*(f"omits {site}" for site in omitted), *(f"extra {site}" for site in extra)))
        case ExtraSites(extra=extra):
            return Finding(State.EXTRA_SITES, tuple(f"extra {site}" for site in extra))
        case NotComplete(gaps=gaps):
            return Finding(State.NOT_COMPLETE, gaps)
        case Rejected(reason=reason, roots=roots):
            return Finding(State.REJECTED, (reason, *(f"not imported {root}" for root in roots)))
        case Unreadable():
            return Finding(State.UNREADABLE_ANSWER, ())
        case NotReady():
            return Finding(State.NOT_READY, ())
        case NotPrepared(name=name):
            return Finding(State.NOT_PREPARED, (name,))


def explanation(result: Result) -> str:
    """The free text of a failure. It is printed and never compared."""
    match result:
        case Unreadable(detail=detail) | NotReady(detail=detail) | NotPrepared(detail=detail):
            return detail
        case SameSites(count=count):
            return f"{count} sites"
        case Answered() | OmitsSites() | ExtraSites() | NotComplete() | Rejected():
            return ""


class Verdict(Enum):
    AS_EXPECTED = "as expected"
    BETTER = "BETTER"
    WORSE = "WORSE"


def judge(found: Finding, expected: Finding) -> Verdict:
    """A worse state, or a new fact in the same state, is worse. A fact that is gone is better."""
    if found.state.rank != expected.state.rank:
        return Verdict.WORSE if found.state.rank > expected.state.rank else Verdict.BETTER
    if set(found.details) - set(expected.details):
        return Verdict.WORSE
    return Verdict.BETTER if set(expected.details) - set(found.details) else Verdict.AS_EXPECTED


@dataclass(frozen=True)
class Expectation:
    """What a run of the task gave before, and each issue that its known problem waits for."""

    finding: Finding
    issues: tuple[str, ...]


def best(check: Check) -> Finding:
    """The expectation of a task that has no record: a new task or a new check must be proved good first."""
    match check:
        case Check.FULL:
            return Finding(State.SAME_SITES, ())
        case Check.READINESS:
            return Finding(State.ANSWERED, ())


def compare(answer: Answer, compiler: frozenset[str]) -> Result:
    """The unit is a distinct `path:line`, the oracle's unit. Two uses on one line are one site on both sides."""
    match answer:
        case CompleteAnswer(sites=sites):
            omitted, extra = ordered(compiler - sites), ordered(sites - compiler)
            if omitted:
                return OmitsSites(omitted, extra)
            return ExtraSites(extra) if extra else SameSites(len(sites))
        case NotComplete() | Rejected() | Unreadable():
            return answer


def readiness(answer: Answer) -> Result:
    match answer:
        case CompleteAnswer():
            return Answered()
        case NotComplete() | Rejected() | Unreadable():
            return answer


def ordered(sites: Iterable[str]) -> tuple[str, ...]:
    return tuple(sorted(sites, key=site_oracle.site_key))


def parse_answer(status: int, output: str) -> Answer:
    """Read the one JSON document of `kast uses --json`. A form that is not known here is never a good result.

    `uses` holds the calls, type uses and other uses; `callable_reference_sites` holds each `::name`. The oracle has both
    in one list. Kast counts imports and documentation links and lists neither; the oracle leaves them out too.
    """
    try:
        document = json.loads(output)
        if document.get("type") == "RECIPE_REJECTED":
            return Rejected(str(document["failure"]), ())
        if document.get("type") == "REJECTED_DOCUMENT":
            if "rejection" not in document["document"]:
                return Rejected(failure_reason(document["document"]), ())
            rejection = document["document"]["rejection"]
            reason = rejection.get("reason") or (rejection.get("detail") or {}).get("reason") or rejection["type"]
            return Rejected(str(reason), tuple(rejection.get("unimported_source_roots", ())))
        if "boundary" in document:
            return Rejected(f"{document['boundary']} {failure_reason(document)}", ())
        completeness = document["completeness"]
        if completeness["state"] == "PARTIAL":
            cause = [completeness["cause"]] if "cause" in completeness else []
            return NotComplete(tuple(sorted({*completeness["gaps"], *cause})))
        if completeness["state"] != "COMPLETE" or completeness["gaps"] or status != 0:
            return Unreadable(f"exit {status} with completeness {completeness['state']}")
        references = document["callable_reference_sites"]
        if len(references) != document["callable_references"]:
            return NotComplete(("CALLABLE_REFERENCES_NOT_LISTED",))
        return CompleteAnswer(frozenset(f"{use['file']}:{int(use['line'])}" for use in [*document["uses"], *references]))
    except (json.JSONDecodeError, AttributeError, KeyError, TypeError, ValueError) as error:
        # The text can hold rows of a pilot repository, so only its form is reported.
        return Unreadable(f"exit {status}, {len(output)} characters, {type(error).__name__}")


def failure_reason(document: Mapping[str, object]) -> str:
    """The code of a failure of Kast itself, and the short facts of its detail, such as the module that it names."""
    detail = document.get("detail")
    facts = {key: value["value"] if isinstance(value, dict) and "value" in value else value
             for key, value in (detail.items() if isinstance(detail, dict) else ())}
    return " ".join([str(document["failure"]), *(f"{key}={value}" for key, value in facts.items() if isinstance(value, str))])


# Which declaration a READINESS check asks about.

_CONTROL = re.compile(r"^(?:(?:public|internal|data|sealed|abstract|open|enum) )*(?:class|interface|object) (?P<name>\w+)")


@dataclass(frozen=True)
class Control:
    name: str
    file: str
    line: int


def control(checkout: Path, subject: Reserved) -> Control:
    """The fixed rule. Read the tracked Kotlin files under the `src` directory that holds the migrated declaration, in
    path order, without test directories. Skip the declaration's own file and each file that holds its name as a word.
    The control is the first class, interface or object that starts at column 1 of the first file that has one.
    """
    root = subject.avoid_file.partition("src/")[0] + "src/"
    listed = subprocess.run(["git", "ls-files", "-z", "--", root], cwd=checkout, capture_output=True, text=True, check=True)
    avoid = re.compile(rf"(?<![\w$]){re.escape(subject.avoid_name)}(?![\w$])")
    for file in sorted(listed.stdout.split("\0")):
        inside = file.removeprefix(root).split("/")[:-1]
        if not file.endswith(".kt") or file == subject.avoid_file or any("test" in part.lower() for part in inside):
            continue
        text = (checkout / file).read_text(encoding="utf-8")
        if avoid.search(text):
            continue
        for number, line in enumerate(text.split("\n"), start=1):
            found = _CONTROL.match(line)
            if found:
                return Control(found["name"], file, number)
    raise TaskError("NO_CONTROL_DECLARATION", f"no file under {root} gives a declaration that is unrelated to the task")


# The task list.


def pilot_ended() -> bool:
    """True when the commit holds the pilot's results. A file that is not committed does not count."""
    return subprocess.run(["git", "cat-file", "-e", f"HEAD:./{PILOT_RESULTS}"], cwd=HERE, capture_output=True).returncode == 0


def subjects(document: Mapping[str, list[dict]], free: Sequence[dict], ended: bool) -> list[Subject]:
    """Every task with its check. Before the end of the pilot, a repository with a pilot task gives only `Reserved`."""
    reserved = set() if ended else {task["repository"] for task in document["tasks"]}
    found: list[Subject] = []
    for task in sorted([*document["development"], *document["tasks"], *free], key=lambda item: item["id"]):
        base = Base(task["id"], task["repository"], task["base_commit"], tuple(task["compile_tasks"]), str(task["java_version"]))
        declaration = Declaration.decode(task["declaration"])
        if base.repository in reserved:
            found.append(Reserved(base, declaration.name, declaration.file))
        else:
            found.append(Comparable(base, declaration, frozenset(task["oracle"]["sites"])))
    return found


def read_json(name: str) -> dict:
    return json.loads((HERE / name).read_text(encoding="utf-8"))


def free_drafts() -> list[dict]:
    """Drafts that the study did not select, each with the compiler list that site_oracle.py gave for it."""
    return [{**read_json(f"screen/drafts/{name}.json"), "oracle": {"sites": sites}}
            for name, sites in read_json(FREE_DRAFTS)["sites"].items()]


# One task.


@dataclass(frozen=True)
class Tools:
    state: pilot.State
    gradle_home: Path
    kast: str
    repositories: str
    ready_seconds: int


@dataclass
class Clock:
    seconds: dict[str, float] = field(default_factory=dict)

    def lap(self, name: str, started: float) -> None:
        self.seconds[name] = round(time.monotonic() - started, 1)


def check(subject: Subject, tools: Tools, clock: Clock) -> Result:
    """Build the base, then let Kast prepare a second checkout, as pilot.py does for an episode. Both are removed after
    the check, except a base that `pilot.py warm` or an earlier step left there."""
    base = subject.base
    built, workspace = tools.state.area("bases") / base.id, tools.state.area("check") / base.id
    keep = built.exists()
    try:
        env = site_oracle.build_environment(pilot.java_home(base.java_version), tools.gradle_home)
        env = {key: value for key, value in env.items() if not key.startswith("KAST_")}
        started = time.monotonic()
        if not (built / ".git").is_dir():
            episode_runner.prepare(tools.repositories.format(repository=base.repository), base.commit, built)
        if not (tools.state.area("warm") / f"{base.id}.json").is_file():
            ok, _, output = task_builder.warm(built, base.compile_tasks, env, attempts=2)
            if not ok:
                return NotPrepared("BASE_DOES_NOT_BUILD", task_builder.failure_line(output))
        discard(workspace, tools.kast, env)
        episode_runner.prepare(str(built), base.commit, workspace)
        (workspace / ".gradle").mkdir(exist_ok=True)
        (workspace / ".gradle" / "config.properties").write_text(f"java.home={env['JAVA_HOME']}\n", encoding="utf-8")
        clock.lap("base", started)
        try:
            return ask(subject, workspace, tools, env, clock)
        finally:
            discard(workspace, tools.kast, env)
    except TaskError as error:
        return NotPrepared(error.name, str(error))
    except (OSError, subprocess.SubprocessError) as error:
        return NotPrepared("CHECK_FAILED", f"{type(error).__name__}: {error}"[:600])
    finally:
        if not keep:
            shutil.rmtree(built, ignore_errors=True)


def discard(workspace: Path, kast: str, env: Mapping[str, str]) -> None:
    if workspace.exists():
        subprocess.run([kast, "stop", "--workspace", str(workspace)], capture_output=True, env=dict(env))
        shutil.rmtree(workspace, ignore_errors=True)


def ask(subject: Subject, workspace: Path, tools: Tools, env: Mapping[str, str], clock: Clock) -> Result:
    started = time.monotonic()
    ready = subprocess.run([tools.kast, "workspace", "wait", "--workspace", str(workspace), "--wait", str(tools.ready_seconds * 1000)],
                           capture_output=True, text=True, env=dict(env))
    clock.lap("ready", started)
    if ready.returncode != 0:
        return NotReady(f"exit {ready.returncode}: {(ready.stdout.strip() or ready.stderr.strip())[-300:]}")
    started = time.monotonic()
    try:
        match subject:
            case Comparable(declaration=target, sites=sites):
                return compare(uses(target.name, target.file, target.line, workspace, tools, env), sites)
            case Reserved():
                chosen = control(workspace, subject)
                return readiness(uses(chosen.name, chosen.file, chosen.line, workspace, tools, env))
    finally:
        clock.lap("answer", started)


def uses(name: str, file: str, line: int, workspace: Path, tools: Tools, env: Mapping[str, str]) -> Answer:
    command = [tools.kast, "uses", "--name", name, "--file", file, "--line", str(line), "--json"]
    try:
        done = subprocess.run(command, cwd=workspace, capture_output=True, text=True, env=dict(env), timeout=tools.ready_seconds)
    except subprocess.TimeoutExpired:
        return Unreadable(f"no answer in {tools.ready_seconds} seconds")
    return parse_answer(done.returncode, done.stdout)


# The record and the tables.


@dataclass(frozen=True)
class Row:
    id: str
    repository: str
    check: Check
    found: Finding
    expected: Expectation
    note: str
    seconds: Mapping[str, float]

    @property
    def verdict(self) -> Verdict:
        return judge(self.found, self.expected.finding)


def encode_finding(value: Finding) -> dict[str, object]:
    return {"state": value.state.value, "details": list(value.details)}


def decode_finding(value: Mapping[str, object]) -> Finding:
    details = value["details"]
    assert isinstance(details, list)
    return Finding(State(value["state"]), tuple(str(item) for item in details))


def decode_expectation(value: Mapping[str, object]) -> Expectation:
    issues = value["issues"]
    assert isinstance(issues, list)
    return Expectation(decode_finding(value), tuple(str(item) for item in issues))


def expectation(recorded: Mapping[str, Mapping[str, Mapping[str, object]]], task: str, check: Check) -> Expectation:
    found = recorded.get(task, {}).get(check.value)
    return Expectation(best(check), ()) if found is None else decode_expectation(found)


def table(rows: Sequence[Row], check: Check, kast: KastBuild) -> str:
    """One Markdown table for one check. Each fact of a result that is not the best one is in its row."""
    titles = {Check.FULL: "Full comparison with the compiler's site list", Check.READINESS: "Readiness of the pilot repositories"}
    lines = [f"### {titles[check]}", "", f"Kast {kast.version}, main commit `{kast.main_commit}`", "",
             "| Task | Repository | Result | Facts | Against the expectation | Base s | Ready s | Answer s |",
             "| --- | --- | --- | --- | --- | ---: | ---: | ---: |"]
    for row in rows:
        facts = "<br>".join([*row.found.details, *(f"known: {issue}" for issue in row.expected.issues), *([row.note] if row.note else [])]).replace("|", "\\|").replace("\n", " ")
        times = " | ".join(str(row.seconds.get(name, "")) for name in ("base", "ready", "answer"))
        lines.append(f"| `{row.id}` | {row.repository} | {row.found.state.value} | {facts} | {row.verdict.value} | {times} |")
    return "\n".join(lines) + "\n"


def tables(rows: Sequence[Row], kast: KastBuild) -> str:
    return "\n".join(table(chosen, check, kast) for check in Check if (chosen := [row for row in rows if row.check is check]))


def encode(rows: Sequence[Row], kast: KastBuild) -> str:
    return json.dumps({
        "schema": "kast.eval.site-migration.kast-check.v1",
        "kast": {"version": kast.version, "main_commit": kast.main_commit},
        "tasks": [{"id": row.id, "repository": row.repository, "check": row.check.value, **encode_finding(row.found),
                   "note": row.note, "verdict": row.verdict.name, "seconds": dict(row.seconds)} for row in rows],
    }, indent=1) + "\n"


def select(found: Sequence[Subject], names: Sequence[str] | None) -> list[Subject]:
    if not names:
        return list(found)
    unknown = sorted(set(names) - {subject.base.id for subject in found})
    if unknown:
        raise TaskError("UNKNOWN_TASK", ", ".join(unknown))
    return [subject for subject in found if subject.base.id in names]


def command_run(arguments: argparse.Namespace, found: Sequence[Subject]) -> int:
    chosen = select(found, arguments.task)
    identity = pilot.kast_build()
    state = pilot.open_state(arguments.state)
    pilot.require_one_freeze(state)
    tools = Tools(state, pilot.gradle_home(state, read_json("tasks.json")), str(shutil.which("kast")), arguments.repositories,
                  int(read_json("protocol.json")["limits"]["kast_ready_seconds"]))
    recorded = read_json(EXPECTATIONS)["tasks"]
    rows: list[Row] = []
    for subject in chosen:
        clock = Clock()
        result = check(subject, tools, clock)
        kind = check_of(subject)
        row = Row(subject.base.id, subject.base.repository, kind, finding(result),
                  expectation(recorded, subject.base.id, kind), explanation(result), clock.seconds)
        rows.append(row)
        print(json.dumps({"checked": row.id, "state": row.found.state.value, "verdict": row.verdict.name}), file=sys.stderr, flush=True)
        # Written after each task, so that an interrupted run keeps its results.
        if arguments.out is not None:
            arguments.out.write_text(encode(rows, identity), encoding="utf-8")
    text = tables(rows, identity)
    print(text)
    if arguments.summary is not None:
        with arguments.summary.open("a", encoding="utf-8") as summary:
            summary.write(text)
    worse = [row.id for row in rows if row.verdict is Verdict.WORSE]
    if worse:
        print(f"WORSE_THAN_EXPECTED: {', '.join(worse)}", file=sys.stderr)
    return 1 if worse else 0


def command_tasks(arguments: argparse.Namespace, found: Sequence[Subject]) -> int:
    names = json.dumps([subject.base.id for subject in found])
    print(names)
    if arguments.github_output is not None:
        with arguments.github_output.open("a", encoding="utf-8") as output:
            output.write(f"tasks={names}\n")
    return 0


def command_record(arguments: argparse.Namespace) -> int:
    """Take the state and facts of each task of a results file. Tasks and checks that it does not hold stay.
    The issues of a task stay only while its result is the same: a person adds the issue of a new problem."""
    document = read_json(EXPECTATIONS)
    results = json.loads(arguments.results.read_text(encoding="utf-8"))
    for task in results["tasks"]:
        found, before = decode_finding(task), expectation(document["tasks"], task["id"], Check(task["check"]))
        issues = list(before.issues) if before.finding == found else []
        document["tasks"].setdefault(task["id"], {})[task["check"]] = {
            **encode_finding(found), "issues": issues, "kast": results["kast"]["version"]}
    (HERE / EXPECTATIONS).write_text(json.dumps(document, indent=1, sort_keys=True) + "\n", encoding="utf-8")
    return 0


def main(argv: Sequence[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    run = commands.add_parser("run")
    run.add_argument("--state", type=Path, help="Or SITE_MIGRATION_STATE.")
    run.add_argument("--task", action="append", help="A task id. Repeat it for more tasks. Default: each task.")
    run.add_argument("--repositories", default="https://github.com/{repository}")
    run.add_argument("--out", type=Path, help="Write the results as JSON.")
    run.add_argument("--summary", type=Path, help="Append the tables to this file.")
    listed = commands.add_parser("tasks")
    listed.add_argument("--github-output", type=Path, help="Append `tasks=[...]` to this file.")
    record = commands.add_parser("record")
    record.add_argument("results", type=Path)
    arguments = parser.parse_args(argv)
    if arguments.command == "record":
        return command_record(arguments)
    found = subjects(read_json("tasks.json"), free_drafts(), pilot_ended())
    return command_run(arguments, found) if arguments.command == "run" else command_tasks(arguments, found)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
