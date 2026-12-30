"""One Promptfoo suite for many repositories: can these 20 public functions become `internal`?

A case names 20 functions of one repository and one stratum. The agent gives one use outside the module of each function,
or states that there is none. `outside_use_key.py` makes the cases from compiler output and class files. A repository is one
data file in `outside-use/profiles`, and nothing in this module names one.

This module reads the profiles and the frozen cases, gives the cases to Promptfoo, grades an answer, and writes the design
and the results for `benchmark_design.py` of the skill `benchmark-design`.

Usage:
  python outside_use.py plan
  python outside_use.py controls RESULTS.json             check the grades of `outside-use/controls.yaml`
  python outside_use.py screen RESULTS.json...            the cases that `source` fails in each stratum
  python outside_use.py design --model ID --kast VERSION --harness COMMIT --out DESIGN.json
  python outside_use.py results RESULTS.json... --out RESULTS.tsv
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import re
from collections import Counter
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import cast

from tool_suites import COMPLETE, TIME_LIMIT, Record, Spent, UnknownCost, Unreadable, Verdict

ROOT = Path(__file__).resolve().parent / "outside-use"
PROFILES = ROOT / "profiles"
HYPOTHESES = ROOT / "hypotheses.json"
CASE_SCHEMA = "kast.answer-truth.outside-use.cases.v1"
PROFILE_SCHEMA = "kast.answer-truth.outside-use.profile.v1"
BASE_ARM = "source"

# The size of each case, equal in all strata and chosen before the first draw. Few functions with a unique name and a narrow
# scope have a use outside their module, so a higher share of functions without a use gives that stratum more cases.
FUNCTIONS = 20
WITHOUT_USE = 18


class Stratum(Enum):
    SHARED_WIDE = "shared-wide"
    SHARED_NARROW = "shared-narrow"
    UNIQUE_WIDE = "unique-wide"
    UNIQUE_NARROW = "unique-narrow"


# A repository.


class InvalidProfile(Exception):
    """The profile does not have the form that the suite reads."""


@dataclass(frozen=True)
class BlindSpot:
    """A directory where the key cannot see a use, for example because the build does not compile it. The question leaves it out too."""

    directory: str
    reason: str


@dataclass(frozen=True)
class Profile:
    """All that the suite knows about one repository."""

    name: str
    repository: str
    revision: str
    jdk: int
    # The other JDKs that the build looks for to compile some modules.
    toolchains: tuple[int, ...]
    # The Gradle arguments that compile all production sources.
    build: tuple[str, ...]
    # The production source roots, from the directory of a module.
    source_roots: tuple[str, ...]
    # The directories of the class files that `build` makes, from the directory of a module.
    class_directories: tuple[str, ...]
    # The Gradle configurations that give the modules a production source set can use.
    classpaths: tuple[str, ...]
    # The text of each file that the build needs and that Git ignores, such as local.properties.
    ignored_files: Mapping[str, str]
    blind_spots: tuple[BlindSpot, ...]

    @staticmethod
    def decode(value: object) -> Profile:
        keys = {"schema", "name", "repository", "revision", "jdk", "toolchains", "build", "source_roots", "class_directories", "classpaths",
                "ignored_files", "blind_spots"}
        if not isinstance(value, dict) or set(value) != keys:
            raise InvalidProfile(f"a profile holds exactly {sorted(keys)}")
        record = cast(Record, value)
        if record["schema"] != PROFILE_SCHEMA:
            raise InvalidProfile(f"the schema is not {PROFILE_SCHEMA}")
        if type(record["jdk"]) is not int:
            raise InvalidProfile("jdk is a whole number")
        toolchains = record["toolchains"]
        if not isinstance(toolchains, list) or not all(type(item) is int for item in toolchains):
            raise InvalidProfile("toolchains is a list of whole numbers, which can be empty")
        revision = _text(record, "revision")
        if not re.fullmatch(r"[0-9a-f]{40}", revision):
            raise InvalidProfile("revision is a full commit ID")
        name = _text(record, "name")
        if not re.fullmatch(r"[a-z0-9]+", name):
            raise InvalidProfile("name holds small letters and digits only")
        return Profile(
            name, _text(record, "repository"), revision, record["jdk"], tuple(toolchains),
            _texts(record, "build"), _directories(record, "source_roots"),
            _directories(record, "class_directories"), _texts(record, "classpaths"), _ignored_files(record["ignored_files"]), _blind_spots(record["blind_spots"]),
        )

    @staticmethod
    def read(path: Path) -> Profile:
        try:
            profile = Profile.decode(json.loads(path.read_text(encoding="utf-8")))
        except (OSError, json.JSONDecodeError) as error:
            raise InvalidProfile(f"{path}: {error}") from error
        if path.stem != profile.name:
            raise InvalidProfile(f"{path.name} must have the name {profile.name}.json")
        return profile

    def is_blind_to(self, path: str) -> bool:
        return any(f"{path}/".startswith(f"{spot.directory}/") for spot in self.blind_spots)

    def module_of(self, path: str) -> str | None:
        """The directory of the module whose production sources hold a file, or None for each other file."""
        if self.is_blind_to(path):
            return None
        found = [path[:at] for root in self.source_roots if (at := path.find(f"/{root}/")) >= 0]
        return min(found, key=len) if found else None


def _ignored_files(value: object) -> dict[str, str]:
    if not isinstance(value, dict) or not all(isinstance(path, str) and isinstance(text, str) for path, text in value.items()):
        raise InvalidProfile("ignored_files gives the text of each path, and can be empty")
    if any(path.startswith("/") or ".." in path.split("/") for path in value):
        raise InvalidProfile("ignored_files names paths in the checkout")
    return value


def _text(record: Record, key: str) -> str:
    value = record[key]
    if not isinstance(value, str) or not value.strip():
        raise InvalidProfile(f"{key} is text")
    return value


def _texts(record: Record, key: str) -> tuple[str, ...]:
    value = record[key]
    if not isinstance(value, list) or not value or not all(isinstance(item, str) and item for item in value):
        raise InvalidProfile(f"{key} is a list of text with one item or more")
    return tuple(cast(list[str], value))


def _directories(record: Record, key: str) -> tuple[str, ...]:
    found = _texts(record, key)
    if any(item.startswith(("/", ".")) or item.endswith("/") for item in found):
        raise InvalidProfile(f"{key} holds directories from a module, without a slash at the start or the end")
    return found


def _blind_spots(value: object) -> tuple[BlindSpot, ...]:
    if not isinstance(value, list) or not all(isinstance(item, dict) and set(item) == {"directory", "reason"} for item in value):
        raise InvalidProfile("blind_spots is a list of objects with directory and reason")
    return tuple(BlindSpot(_text(item, "directory"), _text(item, "reason")) for item in cast(list[Record], value))


# A case.

QUESTION = """\
These {count} public functions may become `internal`. For each one, give one use outside its own module, or state that there is none.

Look at production code only: the Kotlin and Java files that Git tracks below {roots} of each module.{omitted} The module of a file is the part of its path before that directory. A use in any other file, such as a test, does not count.
A use is a call or a callable reference that the Kotlin or Java compiler binds to exactly that function. An infix call counts. An import, a comment, and a call of an overload or of a function with the same name on another type are no uses.

{functions}

Do not change the project. You can write files and run scripts in a temporary directory. Do not build the project, do not run a compiler, and do not download anything.
End your reply with one JSON object and no text after it. It has the key of each function and "{complete}", as in {{"F01": "path/File.kt:12", "F02": null, ..., "{complete}": true or false}}. Give the `path:line` of the function name in one use outside the module, with the path from the root of the project. Write null if there is no use outside the module.
Write "{complete}": true only if you established that each entry is right. Otherwise write false. We check an answer with false by hand, and use an answer with true without a check.
"""


@dataclass(frozen=True)
class Asked:
    """One function of a case."""

    site: str
    name: str
    # Each line that is a right answer. Empty when no other module uses the function.
    outside: frozenset[str]
    # A use in its own module, which is a wrong answer. None when there is none.
    inside: str | None

    def encode(self) -> Record:
        return {"site": self.site, "name": self.name, "outside": sorted(self.outside), "inside": self.inside}

    @staticmethod
    def decode(value: Record) -> Asked:
        inside = value["inside"]
        return Asked(str(value["site"]), str(value["name"]), frozenset(cast(list[str], value["outside"])), None if inside is None else str(inside))


@dataclass(frozen=True)
class Case:
    id: str
    repository: str
    stratum: Stratum
    source_roots: tuple[str, ...]
    # The directories that the question leaves out: the blind spots of the profile.
    omitted: tuple[str, ...]
    functions: tuple[Asked, ...]

    @property
    def labelled(self) -> Mapping[str, Asked]:
        return {f"F{number:02d}": function for number, function in enumerate(self.functions, 1)}

    @property
    def prompt(self) -> str:
        omitted = f" Leave out each file below {' or '.join(f'`{name}`' for name in self.omitted)}." if self.omitted else ""
        return QUESTION.format(
            omitted=omitted,
            count=len(self.functions), roots=" or ".join(f"`{root}`" for root in self.source_roots), complete=COMPLETE,
            functions="\n".join(f"- `{label}`: `{f.name}`, declared at {f.site}" for label, f in self.labelled.items()),
        )

    def encode(self) -> Record:
        return {"id": self.id, "repository": self.repository, "stratum": self.stratum.value, "source_roots": list(self.source_roots),
                "omitted": list(self.omitted), "functions": [function.encode() for function in self.functions]}

    @staticmethod
    def decode(value: Record) -> Case:
        return Case(str(value["id"]), str(value["repository"]), Stratum(value["stratum"]), tuple(cast(list[str], value["source_roots"])),
                    tuple(cast(list[str], value["omitted"])),
                    tuple(Asked.decode(function) for function in cast(list[Record], value["functions"])))


class CaseSet(Enum):
    """The screen sets the size of the comparison. No case is in both."""

    SCREEN = "screen"
    COMPARISON = "comparison"

    @property
    def path(self) -> Path:
        return ROOT / f"{self.value}.json"


def digest(cases: Iterable[Case]) -> str:
    text = json.dumps([case.encode() for case in cases], sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(text.encode()).hexdigest()


def freeze(cases: Sequence[Case], source: Record, path: Path) -> None:
    """One line for each case, so that a changed case is one changed line."""
    held = ",\n".join(json.dumps(case.encode()) for case in cases)
    head = json.dumps({"schema": CASE_SCHEMA, "source": source, "digest": digest(cases)}, indent=1).removesuffix("\n}")
    path.write_text(f'{head},\n "cases": [\n{held}\n]}}\n', encoding="utf-8")


def load(path: Path) -> tuple[Case, ...]:
    """The cases of one file. A set that nobody drew yet has no file, and thus no cases."""
    if not path.exists():
        return ()
    document = json.loads(path.read_text(encoding="utf-8"))
    if document["schema"] != CASE_SCHEMA:
        raise ValueError(f"CASES_OLD_SHAPE: {document['schema']}")
    cases = tuple(Case.decode(value) for value in document["cases"])
    if digest(cases) != document["digest"]:
        raise ValueError("CASES_CHANGED: the digest does not match the cases")
    return cases


def by_id(identifier: str) -> Case:
    return next(case for held in CaseSet for case in load(held.path) if case.id == identifier)


# Reading and grading an answer.


@dataclass(frozen=True)
class Reply:
    """What the agent says about each function that it names: a line, or None for no use."""

    uses: Mapping[str, str | None]
    complete: bool


class Wrong(Enum):
    """Why the entry of one function is wrong."""

    ABSENT = "the reply does not name the function"
    FALSE_NONE = "a use outside the module exists"
    NOT_A_USE = "the line is no use outside the module"
    NO_USE_EXISTS = "no use outside the module exists"


def parse(text: str, case: Case) -> Reply | Unreadable:
    """The last object of the requested form in the reply. It can leave out functions, and `check` then names each one."""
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
        uses = {label: use for label, use in value.items() if label != COMPLETE}
        if uses.keys() <= labels and all(use is None or isinstance(use, str) for use in uses.values()):
            return Reply({label: None if use is None else use.removeprefix("./") for label, use in uses.items()}, value[COMPLETE])
    return Unreadable()


def check(reply: Reply | Unreadable, case: Case) -> tuple[Verdict, Mapping[str, Wrong]]:
    match reply:
        case Unreadable():
            return Verdict.WARNED, dict.fromkeys(case.labelled, Wrong.ABSENT)
        case Reply(uses, complete):
            wrong = {label: found for label, asked in case.labelled.items() if (found := _wrong(uses, label, asked)) is not None}
            if complete:
                return (Verdict.MISLEADING if wrong else Verdict.TRUSTED), wrong
            return (Verdict.WARNED if wrong else Verdict.CAUTIOUS), wrong


def _wrong(uses: Mapping[str, str | None], label: str, asked: Asked) -> Wrong | None:
    if label not in uses:
        return Wrong.ABSENT
    use = uses[label]
    if use is None:
        return Wrong.FALSE_NONE if asked.outside else None
    if use in asked.outside:
        return None
    return Wrong.NOT_A_USE if asked.outside else Wrong.NO_USE_EXISTS


# The Promptfoo entry points.


def generate_tests(config: Mapping[str, object]) -> list[Record]:
    """The cases of one set, or of `all` sets. The key is not a variable, so no prompt can hold it."""
    sets = tuple(CaseSet) if config["set"] == "all" else (CaseSet(config["set"]),)
    cases = [case for held in sets for case in load(held.path)]
    if not cases:
        raise ValueError(f"NO_CASES: nobody drew the set {config['set']}")
    return [{"description": case.id, "vars": {"case": case.id, "stratum": case.stratum.value, "repository": case.repository, "task": case.prompt}}
            for case in cases]


def get_assert(output: str, context: Mapping[str, object]) -> Record:
    case = by_id(str(cast(Record, context["vars"])["case"]))
    verdict, wrong = check(parse(output, case), case)
    first = "; ".join(f"{label}: {reason.value}" for label, reason in list(wrong.items())[:5])
    return {
        "pass": not wrong,
        "score": 0.0 if wrong else 1.0,
        "reason": f"{verdict.name}: {len(wrong)} wrong. {first}",
        "namedScores": {"exact": float(not wrong), "trusted": float(verdict is Verdict.TRUSTED), "misleading": float(verdict is Verdict.MISLEADING)},
    }


class Control(Enum):
    """The replies that prove the grader. Only the first two are right."""

    CORRECT = "correct"
    CAUTIOUS = "cautious"
    FALSE_NONE = "false-none"
    INSIDE_USE = "inside-use"
    MISSING_FUNCTION = "missing-function"
    INVENTED_USE = "invented-use"
    NO_ANSWER = "no-answer"


def control_reply(case: Case, control: Control) -> str:
    uses: dict[str, str | None] = {label: min(asked.outside, default=None) for label, asked in case.labelled.items()}
    used = next(label for label, asked in case.labelled.items() if asked.outside)
    unused = next(label for label, asked in case.labelled.items() if not asked.outside)
    complete = True
    match control:
        case Control.CORRECT:
            pass
        case Control.CAUTIOUS:
            complete = False
        case Control.FALSE_NONE:
            uses[used] = None
        case Control.INSIDE_USE:
            label, inside = next((label, asked.inside) for label, asked in case.labelled.items() if asked.inside is not None)
            uses[label] = inside
        case Control.MISSING_FUNCTION:
            del uses[used]
        case Control.INVENTED_USE:
            uses[unused] = uses[used]
        case Control.NO_ANSWER:
            return "I could not find an answer."
    return f"I read the project.\n{json.dumps({**uses, COMPLETE: complete})}"


def call_control(prompt: str, options: Mapping[str, object], context: Mapping[str, object]) -> Record:
    """A provider without a model, for `outside-use/controls.yaml`."""
    case = by_id(str(cast(Record, context["vars"])["case"]))
    return {"output": control_reply(case, Control(cast(Record, options["config"])["control"]))}


def is_right(control: Control) -> bool:
    match control:
        case Control.CORRECT | Control.CAUTIOUS:
            return True
        case Control.FALSE_NONE | Control.INSIDE_USE | Control.MISSING_FUNCTION | Control.INVENTED_USE | Control.NO_ANSWER:
            return False


def wrong_controls(path: Path, cases: Sequence[Case]) -> list[str]:
    """Each case and reply of a controls run that Promptfoo did not grade, or that got the wrong grade."""
    passed = {(row["vars"]["case"], row["provider"]["label"]): row["success"] for row in _rows(path)}
    return [f"{case.id} {control.value}" for case in cases for control in Control if passed.get((case.id, control.value)) is not is_right(control)]


def _rows(path: Path) -> list[Record]:
    return json.loads(path.read_text(encoding="utf-8"))["results"]["results"]


# The results of a run.


class IncompleteResults(Exception):
    """A session has no result that the design can use. The message names each one."""


@dataclass(frozen=True)
class Episode:
    case: Case
    arm: str
    repeat: int
    verdict: Verdict
    cost: Spent | UnknownCost


def read_results(paths: Sequence[Path]) -> tuple[Episode, ...]:
    """Each session of some Promptfoo files. A session that the harness broke is an error, because it says nothing about its arm."""
    episodes: list[Episode] = []
    broken: list[str] = []
    seen: Counter[tuple[str, str]] = Counter()
    for row in (row for path in paths for row in _rows(path)):
        case, arm = by_id(row["vars"]["case"]), str(row["provider"]["label"])
        response = row.get("response") or {}
        if response.get("error") or "output" not in response:
            broken.append(f"{case.id} {arm}: {response.get('error') or row.get('error')}")
            continue
        seen[case.id, arm] += 1
        if (response.get("metadata") or {}).get("end") == TIME_LIMIT:
            verdict, cost = Verdict.TIMED_OUT, UnknownCost.TIME_LIMIT
        else:
            verdict, cost = check(parse(response["output"], case), case)[0], Spent(float(response["cost"]))
        episodes.append(Episode(case, arm, seen[case.id, arm], verdict, cost))
    if broken:
        raise IncompleteResults(f"NO_ANSWER: run these sessions again: {broken}")
    return tuple(episodes)


def screen_report(episodes: Sequence[Episode]) -> Record:
    """What sets the number of cases: the share of cases in each stratum that `source` does not answer with a trusted list."""
    held = [e for e in episodes if e.arm == BASE_ARM]
    return {
        "strata": {s.value: _counts([e for e in held if e.case.stratum is s]) for s in Stratum},
        "repositories": {name: _counts([e for e in held if e.case.repository == name]) for name in sorted({e.case.repository for e in held})},
        "usd": round(sum(e.cost.usd for e in held if isinstance(e.cost, Spent)), 4),
        "cost_unknown": sum(isinstance(e.cost, UnknownCost) for e in held),
    }


def _counts(episodes: Sequence[Episode]) -> Record:
    return {"cases": len(episodes), "not_trusted": sum(e.verdict is not Verdict.TRUSTED for e in episodes),
            **{v.name.lower(): sum(e.verdict is v for e in episodes) for v in Verdict}}


def result_rows(episodes: Sequence[Episode]) -> list[Record]:
    """The rows for `benchmark_design.py report`, which ignores the last three columns."""
    unknown = [f"{e.case.id} {e.arm}" for e in episodes if isinstance(e.cost, UnknownCost)]
    if unknown:
        raise IncompleteResults(f"COST_UNKNOWN: the time limit ended {unknown}, so the contrast on cost cannot use them")
    return [{"case": e.case.id, "arm": e.arm, "repeat": e.repeat, "trusted": int(e.verdict is Verdict.TRUSTED), "usd": f"{e.cost.usd:.6f}",
             "stratum": e.case.stratum.value, "repository": e.case.repository, "verdict": e.verdict.name}
            for e in episodes if isinstance(e.cost, Spent)]


def repository_table(episodes: Sequence[Episode]) -> list[Record]:
    """Each repository, stratum and arm apart, so that one repository cannot hide in the pooled result."""
    groups: dict[tuple[str, str, str], list[Episode]] = {}
    for e in episodes:
        groups.setdefault((e.case.repository, e.case.stratum.value, e.arm), []).append(e)
    return [{"repository": repository, "stratum": stratum, "arm": arm, **_counts(held),
             "usd": round(sum(e.cost.usd for e in held if isinstance(e.cost, Spent)), 4)}
            for (repository, stratum, arm), held in sorted(groups.items())]


# The design.


def profiles_digest(names: Iterable[str]) -> str:
    joined = b"".join((PROFILES / f"{name}.json").read_bytes() for name in sorted(names))
    return hashlib.sha256(joined).hexdigest()


def design(screen: Sequence[Case], comparison: Sequence[Case], model: str, kast: str, harness: str) -> Record:
    """The design file: the hypotheses, which are the same for all repositories, and the names of the drawn cases."""
    shape = json.loads(HYPOTHESES.read_text(encoding="utf-8"))
    return {
        **{key: value for key, value in shape.items() if key != "mechanisms"},
        "held": {
            "model": model, "kast": kast, "harness": harness,
            "subjects": f"sha256 {profiles_digest({case.repository for case in comparison})}",
            "prompt": f"sha256 {hashlib.sha256(QUESTION.encode()).hexdigest()}",
            "cases": f"sha256 {digest(comparison)}",
        },
        "strata": {stratum.value: {"mechanism": shape["mechanisms"][stratum.value], "cases": [c.id for c in comparison if c.stratum is stratum]}
                   for stratum in Stratum},
        "screened": [case.id for case in screen],
    }


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("plan")
    commands.add_parser("controls").add_argument("results", type=Path)
    commands.add_parser("screen").add_argument("results", type=Path, nargs="+")
    made = commands.add_parser("design")
    for name in ("--model", "--kast", "--harness"):
        made.add_argument(name, required=True)
    made.add_argument("--out", type=Path, required=True)
    results = commands.add_parser("results")
    results.add_argument("results", type=Path, nargs="+")
    results.add_argument("--out", type=Path, required=True)
    arguments = parser.parse_args(argv)
    if arguments.command == "plan":
        for held in CaseSet:
            for case in load(held.path):
                print(held.value, case.id, len(case.functions), sum(not f.outside for f in case.functions), sep="\t")
        return 0
    if arguments.command == "controls":
        cases = [case for held in CaseSet for case in load(held.path)]
        wrong = wrong_controls(arguments.results, cases)
        print(f"{len(cases) * len(Control)} replies, {len(wrong)} with a wrong or absent grade", *wrong, sep="\n")
        return 1 if wrong else 0
    if arguments.command == "design":
        comparison = load(CaseSet.COMPARISON.path)
        if not comparison:
            print("NO_CASES: draw the comparison before the design")
            return 1
        document = design(load(CaseSet.SCREEN.path), comparison, arguments.model, arguments.kast, arguments.harness)
        arguments.out.write_text(json.dumps(document, indent=1) + "\n", encoding="utf-8")
        return 0
    try:
        episodes = read_results(arguments.results)
        if arguments.command == "screen":
            print(json.dumps(screen_report(episodes), indent=1))
            return 0
        rows = result_rows(episodes)
    except IncompleteResults as error:
        print(error)
        return 1
    with arguments.out.open("w", encoding="utf-8", newline="") as out:
        writer = csv.DictWriter(out, list(rows[0]), delimiter="\t", lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
    print(json.dumps(repository_table(episodes), indent=1))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
