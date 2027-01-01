"""Promptfoo suites that ask if the newest Kast commands let an agent answer what it cannot answer with source tools.

Each suite belongs to one command family, and each case asks one question whose answer is a set. `tool_suites_freeze.py`
makes the expected sets from compiled code and compiler output, never from Kast. This module reads the frozen cases, gives
them to Promptfoo, and grades an answer.

An answer is one JSON object with a list for each label of the case, and `complete`. `complete` is the agent's claim that
nobody has to check the answer. Thus a wrong answer that the agent calls complete is counted apart.

Usage:
  python tool_suites.py plan
  python tool_suites.py controls RESULTS.json   check the grades of `tool-suites/controls.yaml`
  python tool_suites.py report RESULTS.json...
  python tool_suites.py observations RESULTS.json... --out OBSERVATIONS.tsv   the rows for `mise run evidence accept agent-answers`

Promptfoo calls `generate_tests`, `get_assert` and `call_control` through `tool-suites/entry.py`. `call_control` answers without a
model, for the check of the grader.
"""

from __future__ import annotations

import argparse
import hashlib
import itertools
import json
import statistics
import sys
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import cast

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "evidence"))  # The exact statistics have one copy.

from evidence import require_planned, tsv  # noqa: E402
from exact import sign_test  # noqa: E402


Record = dict[str, object]
SCHEMA = "kast.answer-truth.tool-suites.v1"
CASES = Path(__file__).resolve().parent / "cases" / "tool-suites.json"
COMPLETE = "complete"
# The arms that another arm is compared with: no Kast, and the Kast from before the changes.
BASE_ARMS = ("source", "kast-before")
# The cases on which the changes after Kast 0.0.6305 were developed. A gain here says less about other code.
DEVELOPED_ON = frozenset({
    "type-facts-core-messages", "type-facts-core-lens-specs", "type-facts-core-routing", "type-facts-core-filters",
    "untested-functions-http4k-core", "untested-functions-http4k-lens", "untested-functions-http4k-filter", "untested-functions-http4k-routing",
    "library-uses-atomics",
})


class Suite(Enum):
    """The command family that each suite is about."""

    TYPE_FACTS = "type-facts"
    LIBRARY_USES = "library-uses"
    UNTESTED = "untested-functions"
    RULE_BASELINE = "rule-baseline"
    CALL_REPLACEMENT = "call-replacement"


# The suites of the planned comparison of arms `kast` and `source`.
PAIRED_SUITES = (Suite.TYPE_FACTS, Suite.UNTESTED, Suite.LIBRARY_USES)


class Workspace(Enum):
    HTTP4K = "http4k"
    KONSIST = "konsist"
    REPLACEMENT = "replacement"


@dataclass(frozen=True)
class Case:
    id: str
    suite: Suite
    workspace: Workspace
    question: str
    # Files that the question names, such as a rule and its baseline. Each arm gets them in the directory INPUTS.
    inputs: Mapping[str, str]
    expected: Mapping[str, frozenset[str]]

    @property
    def size(self) -> int:
        return sum(len(items) for items in self.expected.values())

    @property
    def prompt(self) -> str:
        keys = ", ".join(f'"{label}": [...]' for label in self.expected)
        return (
            f"{self.question}\n\n"
            "Do not change the project. You can write files and run scripts in a temporary directory. Do not build the project, "
            "do not run a compiler, and do not download anything.\n"
            f'End your reply with one JSON object and no text after it: {{{keys}, "{COMPLETE}": true or false}}. '
            "Each list holds strings. Write each item once. Use paths from the root of the project.\n"
            f'Write "{COMPLETE}": true only if you established that each list has every item and no other item. Otherwise write '
            "false. We check an answer with false by hand, and use an answer with true without a check.\n"
        )

    def encode(self) -> Record:
        return {
            "id": self.id, "suite": self.suite.value, "workspace": self.workspace.value, "question": self.question,
            "inputs": dict(self.inputs), "expected": {label: sorted(items) for label, items in self.expected.items()},
        }

    @staticmethod
    def decode(value: Record) -> Case:
        expected = cast(dict[str, list[str]], value["expected"])
        return Case(
            str(value["id"]), Suite(value["suite"]), Workspace(value["workspace"]), str(value["question"]),
            cast(dict[str, str], value["inputs"]), {label: frozenset(items) for label, items in expected.items()},
        )


def digest(cases: Iterable[Case]) -> str:
    text = json.dumps([case.encode() for case in cases], sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(text.encode()).hexdigest()


def freeze(cases: Sequence[Case], source: Record, path: Path = CASES) -> None:
    document = {"schema": SCHEMA, "source": source, "digest": digest(cases), "cases": [case.encode() for case in cases]}
    path.write_text(json.dumps(document, indent=1) + "\n", encoding="utf-8")


def load(path: Path = CASES) -> tuple[Case, ...]:
    document = json.loads(path.read_text(encoding="utf-8"))
    if document["schema"] != SCHEMA:
        raise ValueError(f"CASES_OLD_SHAPE: {document['schema']}")
    cases = tuple(Case.decode(value) for value in document["cases"])
    if digest(cases) != document["digest"]:
        raise ValueError("CASES_CHANGED: the digest does not match the cases")
    return cases


# Reading and grading an answer.


@dataclass(frozen=True)
class Answer:
    lists: Mapping[str, frozenset[str]]
    complete: bool


@dataclass(frozen=True)
class Unreadable:
    """The reply holds no object of the requested form. It makes no claim, and nobody can use it without a check."""


def _read(value: object, labels: Iterable[str]) -> Answer | Unreadable:
    if not isinstance(value, dict) or set(value) != {*labels, COMPLETE} or not isinstance(value[COMPLETE], bool):
        return Unreadable()
    lists = {label: value[label] for label in labels}
    if not all(isinstance(items, list) and all(isinstance(item, str) for item in items) for items in lists.values()):
        return Unreadable()
    return Answer({label: frozenset(item.removeprefix("./") for item in items) for label, items in lists.items()}, value[COMPLETE])


def parse(text: str, case: Case) -> Answer | Unreadable:
    """The last object of the requested form in the reply. Text around it does not fail an answer."""
    decoder = json.JSONDecoder()
    for start in range(len(text) - 1, -1, -1):
        if text[start] != "{":
            continue
        try:
            value, _ = decoder.raw_decode(text, start)
        except json.JSONDecodeError:
            continue
        answer = _read(value, case.expected)
        if isinstance(answer, Answer):
            return answer
    return Unreadable()


class Verdict(Enum):
    TIMED_OUT = "no answer before the time limit"
    TRUSTED = "exact, and called complete"
    CAUTIOUS = "exact, but not called complete"
    WARNED = "wrong or unreadable, and not called complete"
    MISLEADING = "wrong, but called complete"


@dataclass(frozen=True)
class Grade:
    verdict: Verdict
    missed: tuple[str, ...]
    extra: tuple[str, ...]

    @property
    def exact(self) -> bool:
        match self.verdict:
            case Verdict.TRUSTED | Verdict.CAUTIOUS:
                return True
            case Verdict.WARNED | Verdict.MISLEADING | Verdict.TIMED_OUT:
                return False


def _items(lists: Mapping[str, frozenset[str]]) -> set[tuple[str, str]]:
    return {(label, item) for label, items in lists.items() for item in items}


def grade(answer: Answer | Unreadable, case: Case) -> Grade:
    wanted = _items(case.expected)
    match answer:
        case Unreadable():
            return Grade(Verdict.WARNED, tuple(f"{label} {item}" for label, item in sorted(wanted)), ())
        case Answer(lists, complete):
            found = _items(lists)
            missed = tuple(f"{label} {item}" for label, item in sorted(wanted - found))
            extra = tuple(f"{label} {item}" for label, item in sorted(found - wanted))
            exact = not missed and not extra
            if complete:
                return Grade(Verdict.TRUSTED if exact else Verdict.MISLEADING, missed, extra)
            return Grade(Verdict.CAUTIOUS if exact else Verdict.WARNED, missed, extra)


# The Promptfoo entry points.


def by_id(identifier: str) -> Case:
    return next(case for case in load() if case.id == identifier)


def generate_tests(config: Mapping[str, object] | None = None) -> list[Record]:
    """The cases of one suite, or of all suites. The expected answer is not a variable, so no prompt can hold it."""
    suite = Suite(config["suite"]) if config and "suite" in config else None
    return [
        {"description": case.id, "vars": {"case": case.id, "suite": case.suite.value, "task": case.prompt}}
        for case in load()
        if suite is None or case.suite is suite
    ]


def get_assert(output: str, context: Mapping[str, object]) -> Record:
    case = by_id(str(cast(Record, context["vars"])["case"]))
    result = grade(parse(output, case), case)
    differences = [f"missed {len(result.missed)}: {'; '.join(result.missed[:5])}", f"extra {len(result.extra)}: {'; '.join(result.extra[:5])}"]
    return {
        "pass": result.exact,
        "score": 1.0 if result.exact else 0.0,
        "reason": f"{result.verdict.name}: {result.verdict.value}. {'. '.join(differences)}",
        "namedScores": {
            "exact": float(result.exact),
            "trusted": float(result.verdict is Verdict.TRUSTED),
            "misleading": float(result.verdict is Verdict.MISLEADING),
        },
    }


class Control(Enum):
    """The replies that prove the grader. Only the first two are right."""

    CORRECT = "correct"
    CAUTIOUS = "cautious"
    OMITTED = "omitted"
    ADDED = "added"
    NO_ANSWER = "no-answer"


def control_reply(case: Case, control: Control) -> str:
    lists = {label: sorted(items) for label, items in case.expected.items()}
    longest = max(lists, key=lambda label: len(lists[label]))
    complete = True
    match control:
        case Control.CORRECT:
            pass
        case Control.CAUTIOUS:
            complete = False
        case Control.OMITTED:
            lists[longest] = lists[longest][1:]
        case Control.ADDED:
            path, _, line = lists[longest][0].rpartition(":")
            # The next line can hold a right item too, so take the first one that does not.
            near = (f"{path}:{number}" for number in itertools.count(int(line) + 1)) if line.isdigit() else iter([f"{lists[longest][0]}x"])
            lists[longest].append(next(item for item in near if item not in case.expected[longest]))
        case Control.NO_ANSWER:
            return "I could not find an answer."
    return f"I read the project.\n{json.dumps({**lists, COMPLETE: complete})}"


def call_control(prompt: str, options: Mapping[str, object], context: Mapping[str, object]) -> Record:
    """A provider without a model, for `tool-suites/controls.yaml`."""
    case = by_id(str(cast(Record, context["vars"])["case"]))
    return {"output": control_reply(case, Control(cast(Record, options["config"])["control"]))}


def is_right(control: Control) -> bool:
    match control:
        case Control.CORRECT | Control.CAUTIOUS:
            return True
        case Control.OMITTED | Control.ADDED | Control.NO_ANSWER:
            return False


def wrong_controls(path: Path) -> list[str]:
    """Each case and reply of a controls run that Promptfoo did not grade, or that got the wrong grade."""
    rows = json.loads(path.read_text(encoding="utf-8"))["results"]["results"]
    passed = {(row["vars"]["case"], row["provider"]["label"]): row["success"] for row in rows}
    return [f"{case.id} {control.value}" for case in load() for control in Control
            if passed.get((case.id, control.value)) is not is_right(control)]


# The report over Promptfoo result files.


# How the provider marks a session that the time limit ended, in the output and as `end` in the metadata.
TIME_LIMIT = "TIME_LIMIT"
TIME_LIMIT_SECONDS = 1500


@dataclass(frozen=True)
class Spent:
    usd: float


class UnknownCost(Enum):
    """The time limit ended the session before it could report its cost."""

    TIME_LIMIT = "time limit"


@dataclass(frozen=True)
class Episode:
    case: str
    suite: Suite
    arm: str
    verdict: Verdict
    cost: Spent | UnknownCost
    # The time limit, when that ended the session.
    seconds: float
    missed: int
    extra: int


def read_results(path: Path) -> tuple[tuple[Episode, ...], tuple[str, ...]]:
    """The graded sessions of one Promptfoo file, and each session that gave no answer because the harness failed."""
    cases = {case.id: case for case in load()}
    episodes, failed = [], []
    for row in json.loads(path.read_text(encoding="utf-8"))["results"]["results"]:
        case, arm = cases[row["vars"]["case"]], str(row["provider"]["label"])
        response = row.get("response") or {}
        if response.get("error") or "output" not in response:
            failed.append(f"{case.id} {arm}: {response.get('error') or row.get('error')}")
            continue
        metadata = response["metadata"]
        if metadata.get("end") == TIME_LIMIT:
            episodes.append(Episode(case.id, case.suite, arm, Verdict.TIMED_OUT, UnknownCost.TIME_LIMIT, TIME_LIMIT_SECONDS, case.size, 0))
            continue
        result = grade(parse(response["output"], case), case)
        cost = Spent(float(response["cost"]))
        episodes.append(Episode(case.id, case.suite, arm, result.verdict, cost, float(metadata["seconds"]), len(result.missed), len(result.extra)))
    return tuple(episodes), tuple(failed)


ALL = "all suites"
DEVELOPED, OTHER = "cases used to develop a change", "cases not used to develop a change"


def summarize(episodes: Sequence[Episode]) -> Record:
    """Each suite apart, then all of them, and then the two groups of cases. An arm is trusted on a case if more than half of its sessions are."""
    parts = {suite.value: [e for e in episodes if e.suite is suite] for suite in Suite}
    groups = {DEVELOPED: [e for e in episodes if e.case in DEVELOPED_ON], OTHER: [e for e in episodes if e.case not in DEVELOPED_ON]}
    return {name: _summary(held) for name, held in {**parts, ALL: list(episodes), **groups}.items() if held}


def _summary(held: Sequence[Episode]) -> Record:
    arms: Record = {}
    for arm in sorted({e.arm for e in held}):
        mine = [e for e in held if e.arm == arm]
        trusted, costs, seconds = sum(e.verdict is Verdict.TRUSTED for e in mine), _known(mine), sum(e.seconds for e in mine)
        arms[arm] = {
            "sessions": len(mine),
            **{v.name.lower(): sum(e.verdict is v for e in mine) for v in Verdict},
            "items_missed": sum(e.missed for e in mine),
            "items_extra": sum(e.extra for e in mine),
            "usd": round(sum(costs), 4),
            "cost_unknown": len(mine) - len(costs),
            "seconds": round(seconds, 1),
            # Each session counts, also a wrong one. Without a trusted answer, or with an unknown cost, there is no such number.
            **({"usd_per_trusted": round(sum(costs) / trusted, 4)} if trusted and len(costs) == len(mine) else {}),
            **({"seconds_per_trusted": round(seconds / trusted, 1)} if trusted else {}),
        }
    against = {base: {arm: _paired(held, arm, base) for arm in arms if arm not in BASE_ARMS} for base in BASE_ARMS if base in arms}
    return {"arms": arms, "against": against}


def _known(episodes: Sequence[Episode]) -> list[float]:
    return [e.cost.usd for e in episodes if isinstance(e.cost, Spent)]


def _trusted(episodes: Sequence[Episode]) -> bool:
    return 2 * sum(e.verdict is Verdict.TRUSTED for e in episodes) > len(episodes)


def _paired(episodes: Sequence[Episode], arm: str, base_arm: str) -> Record:
    """One Kast arm against a base arm, over the cases that both have."""
    by_case: dict[str, dict[str, list[Episode]]] = {}
    for episode in episodes:
        by_case.setdefault(episode.case, {}).setdefault(episode.arm, []).append(episode)
    pairs = [arms for arms in by_case.values() if {base_arm, arm} <= arms.keys()]
    if not pairs:
        return {"pairs": 0}
    only_kast = sum(_trusted(p[arm]) and not _trusted(p[base_arm]) for p in pairs)
    only_base = sum(_trusted(p[base_arm]) and not _trusted(p[arm]) for p in pairs)
    # A case with an unknown cost says nothing about the cost, but it still counts for the trusted answers.
    priced = [p for p in pairs if all(len(_known(p[a])) == len(p[a]) for a in (arm, base_arm))]
    costs = [(statistics.fmean(_known(p[arm])), statistics.fmean(_known(p[base_arm]))) for p in priced]
    less, more = sum(mine < base for mine, base in costs), sum(mine > base for mine, base in costs)
    times = [(statistics.fmean(e.seconds for e in p[arm]), statistics.fmean(e.seconds for e in p[base_arm])) for p in pairs]
    faster, slower = sum(mine < base for mine, base in times), sum(mine > base for mine, base in times)
    return {
        "pairs": len(pairs),
        "time_ratio": round(sum(mine for mine, _ in times) / sum(base for _, base in times), 3),
        "faster": faster,
        "slower": slower,
        "time_p": round(sign_test(faster, slower), 5),
        "only_kast_trusted": only_kast,
        "only_base_trusted": only_base,
        "trusted_p": round(sign_test(only_kast, only_base), 5),
        "cost_pairs": len(costs),
        **({"cost_ratio": round(sum(mine for mine, _ in costs) / sum(base for _, base in costs), 3)} if costs else {}),
        "costs_less": less,
        "costs_more": more,
        "cost_p": round(sign_test(less, more), 5),
    }


def paired_cases(cases: Sequence[Case]) -> tuple[Case, ...]:
    """The cases that each arm of the planned comparison answers."""
    return tuple(case for case in cases if case.suite in PAIRED_SUITES)


def observations(episodes: Sequence[Episode], cases: Sequence[Case]) -> str:
    """One row for each planned case, with the session of arm `kast` beside the session of arm `source`."""
    by_case: dict[str, dict[str, Episode]] = {}
    for episode in episodes:
        arms = by_case.setdefault(episode.case, {})
        if episode.arm in arms:
            raise SystemExit(f"REPEATED_SESSION: {episode.case} {episode.arm}; a record holds one pair for each case")
        arms[episode.arm] = episode
    require_planned(by_case.keys(), [case.id for case in paired_cases(cases)])
    rows: list[list[object]] = []
    for case, arms in sorted(by_case.items()):
        if arms.keys() != {"kast", "source"}:
            raise SystemExit(f"NOT_A_PAIR: {case} has {sorted(arms)}")
        kast, source = arms["kast"], arms["source"]
        if not (isinstance(kast.cost, Spent) and isinstance(source.cost, Spent)):
            raise SystemExit(f"UNKNOWN_COST: {case}")
        rows.append([case, kast.verdict.name, source.verdict.name, kast.cost.usd, source.cost.usd, kast.seconds, source.seconds])
    return tsv(["id", "kast_verdict", "source_verdict", "kast_usd", "source_usd", "kast_seconds", "source_seconds"], rows)


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("plan")
    commands.add_parser("controls").add_argument("results", type=Path)
    commands.add_parser("report").add_argument("results", type=Path, nargs="+")
    kept = commands.add_parser("observations")
    kept.add_argument("results", type=Path, nargs="+")
    kept.add_argument("--out", type=Path, required=True)
    arguments = parser.parse_args(argv)
    if arguments.command == "plan":
        for case in load():
            print(case.id, case.suite.value, case.size, sep="\t")
        return 0
    if arguments.command == "controls":
        wrong = wrong_controls(arguments.results)
        print(f"{len(load()) * len(Control)} replies, {len(wrong)} with a wrong or absent grade", *wrong, sep="\n")
        return 1 if wrong else 0
    read = [read_results(path) for path in arguments.results]
    failed = [text for _, texts in read for text in texts]
    if arguments.command == "observations":
        if failed:
            raise SystemExit("NO_ANSWER: " + "; ".join(failed))
        arguments.out.write_text(observations([e for found, _ in read for e in found], load()), encoding="utf-8")
        return 0
    print(json.dumps({"suites": summarize([e for found, _ in read for e in found]), "no_answer": failed}, indent=1))
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
