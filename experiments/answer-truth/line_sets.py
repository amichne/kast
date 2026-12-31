"""Promptfoo suites that ask for complete sets of lines in one repository. `Question` has one member for each suite.

- `overloads`: which production lines use each of these functions? Another function has the same owner, name and number of
  parameters, and it is used too, so only types decide which function a call reaches. `overloads_key.py` makes the cases.
- `return-types`: which functions return each of these classes without writing it? No text of the declaration shows the
  answer. `return_types_key.py` makes the cases.

A reply is right when it gives every line of every list and no other line. Nothing here reads a Kast answer.

Usage, with the name of a suite:
  python line_sets.py plan SUITE
  python line_sets.py controls SUITE RESULTS.json      check the grades of `controls.yaml`
  python line_sets.py screen SUITE RESULTS.json...     what `source` fails, against the rule for a screen
  python line_sets.py pairs SOURCE.json... --kast KAST.json...     cost, time and grade of each case in both arms
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import statistics
from collections import Counter
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import cast

import tool_suites_agent as agent
from outside_use_agent import arm_text, checkout
from tool_suites import COMPLETE, TIME_LIMIT, Record, Unreadable, Verdict
from tool_suites_agent import Arm
from tool_suites_provider import Subject

SCHEMA = "kast.answer-truth.line-sets.cases.v1"

# The number of lists in a case, chosen before the first draw of each suite.
LISTS = 3
# The screen rejects a suite when `source` fails fewer than one case in three.
REJECT_BELOW = 1 / 3

_OVERLOADS = """\
The signatures of these {count} functions will change. For each one, list each production line that uses it, so that we can edit all of them.

Look at production code only: the Kotlin and Java files that Git tracks below {roots} of each module, in all modules.{omitted} A use in any other file, such as a test, does not count.
A use is a call or a callable reference that the Kotlin or Java compiler binds to exactly that function. An infix call counts, and so does a call from the file that declares the function. An import, a comment, and a call of an overload or of a function with the same name on another type are no uses.

{items}

Do not change the project. You can write files and run scripts in a temporary directory. Do not build the project, do not run a compiler, and do not download anything.
End your reply with one JSON object and no text after it. It has the key of each function and "{complete}", as in {{"F1": ["path/File.kt:12", "path/File.kt:40"], ..., "{complete}": true or false}}. Give the `path:line` of the function name in each use, with the path from the root of the project. Name a line once, also when it has two uses.
Write "{complete}": true only if you established that each list is exact. Otherwise write false. We check an answer with false by hand, and use an answer with true without a check.
"""

_RETURN_TYPES = """\
We will replace these {count} classes. Functions that write the class as their return type are easy to find, so we have them already. For each class, list each function that returns it and does not write its return type.

Look at production code only: the Kotlin files that Git tracks below {roots} of each module, in all modules.{omitted} Do not list a function in any other file, such as a test.
A function belongs in the list when it has an expression body, writes no return type, and the Kotlin compiler infers exactly that class. A nullable type and any type arguments count. A subtype, a supertype, a type that only contains the class, and a type parameter do not count. Include members, extensions and overrides. Leave out properties, `suspend` functions, local functions, and functions inside an object expression or a local class.

{items}

Do not change the project. You can write files and run scripts in a temporary directory. Do not build the project, do not run a compiler, and do not download anything.
End your reply with one JSON object and no text after it. It has the key of each class and "{complete}", as in {{"F1": ["path/File.kt:12", "path/File.kt:40"], ..., "{complete}": true or false}}. Give the `path:line` of the `fun` keyword of each function, with the path from the root of the project.
Write "{complete}": true only if you established that each list is exact. Otherwise write false. We check an answer with false by hand, and use an answer with true without a check.
"""


class Question(Enum):
    OVERLOADS = "overloads"
    RETURN_TYPES = "return-types"

    @property
    def text(self) -> str:
        match self:
            case Question.OVERLOADS:
                return _OVERLOADS
            case Question.RETURN_TYPES:
                return _RETURN_TYPES

    @property
    def screen(self) -> Path:
        return Path(__file__).resolve().parent / self.value / "screen.json"


@dataclass(frozen=True)
class Asked:
    """One list of a case: the declaration that it is about, and the lines of the answer."""

    site: str
    name: str
    lines: frozenset[str]
    # Wrong lines that look right: the uses of an overload, or the functions that write the class.
    near: frozenset[str]

    def encode(self) -> Record:
        return {"site": self.site, "name": self.name, "lines": sorted(self.lines), "near": sorted(self.near)}

    @staticmethod
    def decode(value: Record) -> Asked:
        return Asked(str(value["site"]), str(value["name"]), frozenset(cast(list[str], value["lines"])), frozenset(cast(list[str], value["near"])))


@dataclass(frozen=True)
class Case:
    id: str
    question: Question
    repository: str
    source_roots: tuple[str, ...]
    omitted: tuple[str, ...]
    asked: tuple[Asked, ...]
    # The lines that the key cannot decide. The grader ignores them.
    open: frozenset[str]

    @property
    def labelled(self) -> Mapping[str, Asked]:
        return {f"F{number}": asked for number, asked in enumerate(self.asked, 1)}

    @property
    def prompt(self) -> str:
        return self.question.text.format(
            omitted=f" Leave out each file below {' or '.join(f'`{name}`' for name in self.omitted)}." if self.omitted else "",
            count=len(self.asked), roots=" or ".join(f"`{root}`" for root in self.source_roots), complete=COMPLETE,
            items="\n".join(f"- `{label}`: `{f.name}`, declared at {f.site}" for label, f in self.labelled.items()),
        )

    def encode(self) -> Record:
        return {"id": self.id, "question": self.question.value, "repository": self.repository, "source_roots": list(self.source_roots),
                "omitted": list(self.omitted), "asked": [asked.encode() for asked in self.asked], "open": sorted(self.open)}

    @staticmethod
    def decode(value: Record) -> Case:
        return Case(str(value["id"]), Question(value["question"]), str(value["repository"]), tuple(cast(list[str], value["source_roots"])),
                    tuple(cast(list[str], value["omitted"])), tuple(Asked.decode(asked) for asked in cast(list[Record], value["asked"])),
                    frozenset(cast(list[str], value["open"])))


def digest(cases: Iterable[Case]) -> str:
    return hashlib.sha256(json.dumps([case.encode() for case in cases], sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def freeze(cases: Sequence[Case], source: Record, path: Path) -> None:
    held = ",\n".join(json.dumps(case.encode()) for case in cases)
    head = json.dumps({"schema": SCHEMA, "source": source, "digest": digest(cases)}, indent=1).removesuffix("\n}")
    path.write_text(f'{head},\n "cases": [\n{held}\n]}}\n', encoding="utf-8")


def load(question: Question) -> tuple[Case, ...]:
    document = json.loads(question.screen.read_text(encoding="utf-8"))
    if document["schema"] != SCHEMA:
        raise ValueError(f"CASES_OLD_SHAPE: {document['schema']}")
    cases = tuple(Case.decode(value) for value in document["cases"])
    if digest(cases) != document["digest"]:
        raise ValueError("CASES_CHANGED: the digest does not match the cases")
    return cases


def _case(context: Mapping[str, object]) -> Case:
    variables = cast(Record, context["vars"])
    return next(case for case in load(Question(variables["question"])) if case.id == variables["case"])


# Reading and grading an answer.


@dataclass(frozen=True)
class Reply:
    lists: Mapping[str, frozenset[str]]
    complete: bool


@dataclass(frozen=True)
class Difference:
    """How one list differs from the key."""

    missed: frozenset[str]
    # The extra lines that look right, and all others.
    near: frozenset[str]
    other: frozenset[str]


def parse(text: str, case: Case) -> Reply | Unreadable:
    """The last object of the requested form in the reply."""
    decoder, labels = json.JSONDecoder(), set(case.labelled)
    for start in range(len(text) - 1, -1, -1):
        if text[start] != "{":
            continue
        try:
            value, _ = decoder.raw_decode(text, start)
        except json.JSONDecodeError:
            continue
        if not isinstance(value, dict) or not isinstance(value.get(COMPLETE), bool):
            continue
        lists = {label: uses for label, uses in value.items() if label != COMPLETE}
        if lists.keys() <= labels and all(isinstance(uses, list) and all(isinstance(use, str) for use in uses) for uses in lists.values()):
            return Reply({label: frozenset(use.removeprefix("./") for use in uses) for label, uses in lists.items()}, value[COMPLETE])
    return Unreadable()


def check(reply: Reply | Unreadable, case: Case) -> tuple[Verdict, Mapping[str, Difference]]:
    match reply:
        case Unreadable():
            return Verdict.WARNED, {label: Difference(asked.lines, frozenset(), frozenset()) for label, asked in case.labelled.items()}
        case Reply(lists, complete):
            given = {label: lists.get(label, frozenset()) - (case.open - asked.lines) for label, asked in case.labelled.items()}
            wrong = {label: _difference(given[label], asked) for label, asked in case.labelled.items() if given[label] != asked.lines}
            if complete:
                return (Verdict.MISLEADING if wrong else Verdict.TRUSTED), wrong
            return (Verdict.WARNED if wrong else Verdict.CAUTIOUS), wrong


def _difference(given: frozenset[str], asked: Asked) -> Difference:
    extra = given - asked.lines
    return Difference(asked.lines - given, extra & asked.near, extra - asked.near)


# The Promptfoo entry points.


def generate_tests(config: Mapping[str, object]) -> list[Record]:
    """The key is not a variable, so no prompt can hold it."""
    return [{"description": case.id, "vars": {"case": case.id, "question": case.question.value, "repository": case.repository, "task": case.prompt}}
            for case in load(Question(config["suite"]))]


def get_assert(output: str, context: Mapping[str, object]) -> Record:
    case = _case(context)
    verdict, wrong = check(parse(output, case), case)
    reason = "; ".join(f"{label}: {len(d.missed)} missed, {len(d.near)} near, {len(d.other)} other" for label, d in wrong.items())
    return {"pass": not wrong, "score": float(not wrong), "reason": f"{verdict.name}: {reason or 'exact'}",
            "namedScores": {"exact": float(not wrong), "trusted": float(verdict is Verdict.TRUSTED), "misleading": float(verdict is Verdict.MISLEADING)}}


class Control(Enum):
    """The replies that prove the grader. Only the first two are right."""

    CORRECT = "correct"
    CAUTIOUS = "cautious"
    MISSED_LINE = "missed-line"
    NEAR_LINE = "near-line"
    MISSING_LIST = "missing-list"
    ALL_NEAR = "all-near"
    NO_ANSWER = "no-answer"

    @property
    def is_right(self) -> bool:
        return self in (Control.CORRECT, Control.CAUTIOUS)


def control_reply(case: Case, control: Control) -> str:
    lists = {label: set(asked.lines) for label, asked in case.labelled.items()}
    first, asked = next(iter(case.labelled.items()))
    match control:
        case Control.CORRECT | Control.CAUTIOUS:
            pass
        case Control.MISSED_LINE:
            lists[first].remove(min(asked.lines))
        case Control.NEAR_LINE:
            lists[first].add(min(asked.near - asked.lines, default=asked.site))
        case Control.MISSING_LIST:
            del lists[first]
        case Control.ALL_NEAR:
            lists = {label: set(held.lines | held.near | {held.site}) for label, held in case.labelled.items()}
        case Control.NO_ANSWER:
            return "I could not find an answer."
    return f"I read the project.\n{json.dumps({**{label: sorted(uses) for label, uses in lists.items()}, COMPLETE: control is not Control.CAUTIOUS})}"


def call_control(prompt: str, options: Mapping[str, object], context: Mapping[str, object]) -> Record:
    """A provider without a model, for `controls.yaml`."""
    case = _case(context)
    return {"output": control_reply(case, Control(cast(Record, options["config"])["control"]))}


def _task(case: Case, arm: Arm) -> agent.Task:
    return agent.Task(case.id, checkout(case.repository), {}, lambda skill: arm_text(arm, skill))


def call_session(prompt: str, options: Mapping[str, object], context: Mapping[str, object]) -> Record:
    arm = Arm(cast(Record, options["config"])["arm"])
    case = _case(context)
    return agent.respond(lambda: agent.run(_task(case, arm), arm, Subject.chosen(), prompt))


# The results.


def _rows(path: Path) -> list[Record]:
    return json.loads(path.read_text(encoding="utf-8"))["results"]["results"]


def wrong_controls(path: Path, cases: Sequence[Case]) -> list[str]:
    """Each case and reply that Promptfoo did not grade, or that got the wrong grade."""
    passed = {(row["vars"]["case"], row["provider"]["label"]): row["success"] for row in _rows(path)}
    return [f"{case.id} {control.value}" for case in cases for control in Control if passed.get((case.id, control.value)) is not control.is_right]


def screen_report(rows: Iterable[Record], cases: Sequence[Case]) -> Record:
    """The result of the screen. A case without exactly one usable session is named and never counted."""
    held = {case.id: case for case in cases}
    sessions: list[Record] = []
    broken: list[str] = []
    for row in rows:
        case, response = held[row["vars"]["case"]], row.get("response") or {}
        if response.get("error") or "output" not in response:
            broken.append(case.id)
            continue
        timed_out = (response.get("metadata") or {}).get("end") == TIME_LIMIT
        verdict, wrong = (Verdict.TIMED_OUT, {}) if timed_out else check(parse(response["output"], case), case)
        sessions.append({
            "case": case.id, "verdict": verdict.name, "usd": None if timed_out else round(float(response["cost"]), 4),
            "lines": sum(len(asked.lines) for asked in case.asked),
            "wrong": {label: {"missed": sorted(d.missed), "near": sorted(d.near), "other": sorted(d.other)} for label, d in wrong.items()},
        })
    counted = Counter(session["case"] for session in sessions)
    absent = sorted(name for name in held if counted[name] != 1)
    failed = sum(session["verdict"] != Verdict.TRUSTED.name for session in sessions)
    decision = "INCOMPLETE" if absent else "REJECT" if failed < REJECT_BELOW * len(held) else "CONTINUE"
    return {"decision": decision, "cases": len(held), "not_trusted": failed, "verdicts": dict(Counter(s["verdict"] for s in sessions)),
            "usd": round(sum(s["usd"] or 0.0 for s in sessions), 4), "absent": absent, "broken": broken, "sessions": sorted(sessions, key=lambda s: s["case"])}


@dataclass(frozen=True)
class Session:
    verdict: Verdict
    usd: float
    seconds: float
    kast_calls: int


def sessions(paths: Iterable[Path]) -> dict[str, Session]:
    """The one session of each case, by suite and case. A session that the harness or the time limit ended is an error."""
    found: dict[str, Session] = {}
    for row in (row for path in paths for row in _rows(path)):
        case, response = _case(row), row.get("response") or {}
        name, metadata = f"{case.question.value}/{case.id}", response.get("metadata") or {}
        if response.get("error") or "output" not in response or metadata.get("end") == TIME_LIMIT or name in found:
            raise ValueError(f"NOT_ONE_SESSION: {name}")
        found[name] = Session(check(parse(response["output"], case), case)[0], float(response["cost"]), float(metadata["seconds"]), int(metadata["kast_calls"]))
    return found


def sign_test(lower: int, higher: int) -> float:
    """The exact two-sided probability of a split that is at least this uneven."""
    many, all_ = max(lower, higher), lower + higher
    return min(1.0, 2 * sum(math.comb(all_, k) for k in range(many, all_ + 1)) / 2**all_)


def pairs_report(source: Mapping[str, Session], kast: Mapping[str, Session]) -> Record:
    if source.keys() != kast.keys():
        raise ValueError(f"NOT_PAIRED: {sorted(source.keys() ^ kast.keys())}")
    report: Record = {}
    for name, prefix in (("all", ""), *((question.value, f"{question.value}/") for question in Question)):
        held = [(source[case], kast[case]) for case in sorted(source) if case.startswith(prefix)]
        measures = {"usd": [(a.usd, b.usd) for a, b in held], "seconds": [(a.seconds, b.seconds) for a, b in held]}
        report[name] = {"cases": len(held), "trusted": [sum(s.verdict is Verdict.TRUSTED for s in arm) for arm in zip(*held, strict=True)],
                        "used_kast": sum(b.kast_calls > 0 for _, b in held)}
        for measure, values in measures.items():
            lower, higher = sum(b < a for a, b in values), sum(b > a for a, b in values)
            report[name][measure] = {"source": round(sum(a for a, _ in values), 4), "kast": round(sum(b for _, b in values), 4),
                                     "median_ratio": round(statistics.median(b / a for a, b in values), 3), "kast_lower": lower, "p": round(sign_test(lower, higher), 4)}
    report["cases"] = {case: {arm: [s.verdict.name, round(s.usd, 4), s.seconds, s.kast_calls] for arm, s in (("source", source[case]), ("kast", kast[case]))}
                       for case in sorted(source)}
    return report


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    plan, controls, screen = (commands.add_parser(name) for name in ("plan", "controls", "screen"))
    for command in (plan, controls, screen):
        command.add_argument("suite", type=Question)
    controls.add_argument("results", type=Path)
    screen.add_argument("results", type=Path, nargs="+")
    pairs = commands.add_parser("pairs")
    pairs.add_argument("source", type=Path, nargs="+")
    pairs.add_argument("--kast", type=Path, nargs="+", required=True)
    arguments = parser.parse_args(argv)
    if arguments.command == "pairs":
        print(json.dumps(pairs_report(sessions(arguments.source), sessions(arguments.kast)), indent=1))
        return 0
    cases = load(arguments.suite)
    if arguments.command == "plan":
        for case in cases:
            print(case.id, *(f"{f.name}:{len(f.lines)}/{len(f.near)}" for f in case.asked), sep="\t")
        return 0
    if arguments.command == "controls":
        wrong = wrong_controls(arguments.results, cases)
        print(f"{len(cases) * len(Control)} replies, {len(wrong)} with a wrong or absent grade", *wrong, sep="\n")
        return 1 if wrong else 0
    report = screen_report((row for path in arguments.results for row in _rows(path)), cases)
    print(json.dumps(report, indent=1))
    return 1 if report["decision"] == "INCOMPLETE" else 0


if __name__ == "__main__":
    raise SystemExit(main())
