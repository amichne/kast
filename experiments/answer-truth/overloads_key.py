"""Make the cases of the suite `overloads` of `line_sets.py` from the work directories of `outside_use_admit.py admit`. Nothing here reads a Kast answer.

`pool` reads the compiled class files of one checkout again and writes `overloads.json` to its work directory. `draw` reads
these files. One seed decides the cases, and no function or overload of a case is in another one.

Usage:
  python overloads_key.py pool --repository NAME --checkout DIR --work DIR
  python overloads_key.py draw --cases NAME=N [--cases ...] --work DIR [--work ...]
"""

from __future__ import annotations

import argparse
import json
import random
from collections import Counter, defaultdict
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

import answer_truth  # noqa: F401  First, because it adds the directory of `callsite_oracle`.
import batch_oracle
import outside_use_key as keys
from callsite_oracle import MethodId
from outside_use import PROFILES, Profile
from line_sets import LISTS, Asked, Case, Question, freeze
from tool_suites import Record

SEED = 20261231
# The bounds of a function, chosen before the first draw. An answer with more lines tests how the agent writes a long list.
FEWEST_USES, MOST_USES = 3, 40


class LeftOut(Enum):
    NO_TWIN = "no overload has the same owner, name and number of parameters"
    FEW_USES = "it has too few uses"
    MANY_USES = "it has too many uses"
    TWIN_NOT_USED = "its overloads with the same number of parameters have too few uses on other lines"
    SOURCES_DISAGREE = "the compiler and the class files name different files"


@dataclass(frozen=True)
class Pooled:
    asked: Asked
    # The function and its overloads, so that a draw takes one function of each group.
    group: str


def select(declared: Mapping[MethodId, str], calls: Mapping[str, Iterable[str]], uses: Mapping[str, frozenset[str]],
           eligible: Iterable[str]) -> tuple[list[Pooled], Counter[LeftOut]]:
    """The functions of `eligible`, by id, that a case can ask about. `uses` has each production line that the compiler named."""
    groups: dict[tuple[str, str], dict[str, int]] = defaultdict(dict)
    for method, function in sorted(declared.items()):
        # The method for default arguments has more parameters than its function.
        if not method.name.endswith("$default"):
            groups[method.owner.removesuffix("$DefaultImpls"), function.rpartition(":")[2]].setdefault(function, keys._parameters(method.descriptor))
    group_of = {function: name for name, functions in groups.items() for function in functions}
    left_out: Counter[LeftOut] = Counter()
    pooled: list[Pooled] = []
    for function in sorted(eligible):
        name = group_of.get(function)
        parameters = groups[name] if name is not None else {}
        twins = [other for other, count in parameters.items() if other != function and count == parameters[function]]
        own = uses[function]
        theirs: frozenset[str] = frozenset().union(*(uses.get(twin, frozenset()) for twin in twins))
        if name is None or not twins:
            left_out[LeftOut.NO_TWIN] += 1
        elif len(own) < FEWEST_USES:
            left_out[LeftOut.FEW_USES] += 1
        elif len(own) > MOST_USES:
            left_out[LeftOut.MANY_USES] += 1
        elif len(theirs - own) < FEWEST_USES:
            left_out[LeftOut.TWIN_NOT_USED] += 1
        elif _paths(own) != _paths(calls.get(function, ())):
            left_out[LeftOut.SOURCES_DISAGREE] += 1
        else:
            site, _, plain = function.rpartition(":")
            pooled.append(Pooled(Asked(site, plain, own, theirs), ".".join(name)))
    return pooled, left_out


def _paths(sites: Iterable[str]) -> frozenset[str]:
    return frozenset(site.rpartition(":")[0] for site in sites)


def pool(repository: str, checkout: Path, work: Path) -> Record:
    """The functions of one admitted repository. The rules on the source text and the build are those of `outside_use_key.py`.

    Its rules on the name and on the dependent modules do not apply, because this question is about all modules.
    """
    profile = Profile.read(PROFILES / f"{repository}.json")
    files, graph = keys.production_files(checkout, profile), keys.Graph.read(work / "graph", profile)
    functions = batch_oracle.declared({path: lines for path, lines in files.items() if path.endswith(".kt")})
    class_files = keys.read_class_files(checkout, profile, files, functions, graph.usable)
    java = {function: {site for site in sites if site.rpartition(":")[0].endswith(".java")} for function, sites in class_files.calls.items()}
    uses = {probe["id"]: frozenset({f"{path}:{line}" for path, line, _, kind in probe["uses"] if kind != "IMPORT" and path in files} | java.get(probe["id"], set()))
            for probe in json.loads((work / "uses.json").read_text(encoding="utf-8"))}
    key = json.loads((work / "key.json").read_text(encoding="utf-8"))
    if key["revision"] != profile.revision:
        raise ValueError(f"WRONG_REVISION: {work} holds the key of {key['revision']}")
    located = frozenset(class_files.declared.values())
    if not located:
        raise ValueError(f"NOT_BUILT: {checkout} has no class file of a production function")
    unseen = {word for path, lines in files.items() if profile.module_of(path) not in graph.usable for text in lines for word in keys._WORD.findall(text)}
    pooled, left_out = select(class_files.declared, class_files.calls, uses, (
        f.id for f in functions if f.id in uses and f.id in located and keys.shape(files[f.file], f) is None and profile.module_of(f.file) in graph.usable
        and f.name not in unseen and f.id not in class_files.java_handles and f.id not in class_files.overridden_outside))
    return {"repository": repository, "revision": profile.revision, "source_roots": key["source_roots"], "omitted": key["omitted"],
            "left_out": {reason.name: left_out[reason] for reason in LeftOut},
            "pooled": [{"group": p.group, **p.asked.encode()} for p in pooled]}


class TooFew(Exception):
    """The pool cannot give the requested number of cases."""


def draw(held: Record, number: int) -> list[Case]:
    """`number` cases of one repository, with one function from each group of overloads."""
    generator = random.Random(f"{SEED} {held['repository']}")
    pooled = sorted(held["pooled"], key=lambda f: f["site"])
    generator.shuffle(pooled)
    first = list({f["group"]: f for f in reversed(pooled)}.values())[::-1]
    if len(first) < number * LISTS:
        raise TooFew(f"TOO_FEW_LISTS: {held['repository']} has {len(first)} groups of overloads")
    return [Case(f"{held['repository']}-{at + 1:02d}", Question.OVERLOADS, held["repository"], tuple(held["source_roots"]), tuple(held["omitted"]),
                 tuple(Asked.decode(f) for f in first[at * LISTS : (at + 1) * LISTS]), frozenset()) for at in range(number)]


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    command = commands.add_parser("pool")
    command.add_argument("--repository", required=True)
    command.add_argument("--checkout", type=Path, required=True)
    command.add_argument("--work", type=Path, required=True)
    command = commands.add_parser("draw")
    command.add_argument("--cases", action="append", required=True, metavar="NAME=N")
    command.add_argument("--work", type=Path, action="append", required=True)
    arguments = parser.parse_args(argv)
    if arguments.command == "pool":
        held = pool(arguments.repository, arguments.checkout.resolve(), arguments.work.resolve())
        (arguments.work / "overloads.json").write_text(json.dumps(held, indent=1) + "\n", encoding="utf-8")
        print(held["repository"], len(held["pooled"]), "functions,", len({f["group"] for f in held["pooled"]}), "groups", held["left_out"])
        return 0
    pools = {held["repository"]: held for held in (json.loads((work / "overloads.json").read_text(encoding="utf-8")) for work in arguments.work)}
    wanted = {name: int(number) for name, _, number in (text.partition("=") for text in arguments.cases)}
    if wanted.keys() != pools.keys():
        print(f"INVALID_ARGUMENTS: --cases names {sorted(wanted)}, and the work directories hold {sorted(pools)}")
        return 2
    try:
        cases = [case for name in sorted(wanted) for case in draw(pools[name], wanted[name])]
    except TooFew as error:
        print(error)
        return 1
    freeze(cases, {"seed": SEED, "subjects": {name: {"revision": pools[name]["revision"], "cases": wanted[name]} for name in sorted(wanted)}}, Question.OVERLOADS.screen)
    print(f"{len(cases)} cases in {Question.OVERLOADS.screen.name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
