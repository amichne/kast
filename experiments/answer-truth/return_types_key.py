"""Make the cases of the suite `return-types` of `line_sets.py` from the class files of a checkout. Nothing here reads a Kast answer.

The compiler writes the return type of each method in its descriptor, also when the source leaves it out. Each function of
the source is one of these: it writes its type, it has a body in braces and returns `Unit`, or the class files decide its
type. A function that they cannot decide is open, and the grader ignores its line.

Usage:
  python return_types_key.py draw --cases NAME=N [--cases ...] --checkouts DIR --work NAME=DIR [--work ...]

Each work directory is one of `outside_use_admit.py admit`, which holds the module graph of the build.
"""

from __future__ import annotations

import argparse
import random
import re
from collections import Counter, defaultdict
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

import answer_truth  # noqa: F401  First, because it adds the directory of `callsite_oracle`.
import batch_oracle
import closure_oracle
import outside_use_key as keys
import tool_suites_freeze as freezer
from line_sets import LISTS, Asked, Case, Question, freeze
from outside_use import PROFILES, Profile

SEED = 20261231
# The bounds of a list, chosen before the first draw and equal to those of the suite `overloads`.
FEWEST_LINES, MOST_LINES = 3, 40
# A larger share of open functions means that the build left out a part of the code.
MOST_OPEN = 0.01


@dataclass(frozen=True)
class Inferred:
    """The function writes no type. `class_name` is the JVM name of a class, or None for any other type."""

    class_name: str | None


@dataclass(frozen=True)
class Written:
    class_name: str | None


class Other(Enum):
    LEFT_OUT = "the question leaves the function out, or it returns Unit"
    OPEN = "the class files do not decide the type"


Returned = Inferred | Written | Other


def source_name(method: str, renamed: Mapping[str, str]) -> str | None:
    """The name in the source of a compiled method. None for a method that the compiler made."""
    plain, _, rest = method.partition("$")
    if rest and (plain in ("", "access") or "$" in rest or rest.startswith(("lambda", "default", "suspendImpl", "annotations"))):
        return None
    # After `$` stands the module of an internal function, and after `-` the hash of a value class.
    return renamed.get(plain, plain).split("-")[0]


def headers(lines: Sequence[str]) -> list[freezer.Header]:
    """Each line that declares a function. The caller sets the file."""
    found = []
    for number, written in enumerate(lines, 1):
        text = batch_oracle._without_text(written)
        declared = batch_oracle._DECLARED.search(text) or freezer._ON_FUNCTION_TYPE.search(text)
        if declared and not text.lstrip().startswith(("*", "//", "/*")):
            found.append(freezer.Header("", number, declared["name"].strip("`")))
    return found


def returned(lines: Sequence[str], header: freezer.Header, compiled: frozenset[str]) -> Returned:
    """What the source and the compiled descriptors, with `T` for a type parameter, say about one function."""
    if freezer.is_local(lines, header.line) or freezer.in_unnamed_type(lines, header.line):
        return Other.LEFT_OUT
    if re.search(r"\bsuspend\b", batch_oracle._without_text(lines[header.line - 1]).split("fun ")[0]):
        return Other.LEFT_OUT
    try:
        after = freezer._after_parameters(lines, header)
    except (freezer.Undecided, ValueError):
        return Other.OPEN
    held = next(iter(compiled)) if len(compiled) == 1 else None
    name = held[1:-1] if held is not None and held.startswith("L") else None
    if after.startswith(":"):
        return Written(name)
    if after.startswith("="):
        return Other.OPEN if held is None else Inferred(name)
    return Other.OPEN if after.startswith("where") else Other.LEFT_OUT


@dataclass(frozen=True)
class Pool:
    profile: Profile
    asked: tuple[Asked, ...]
    open: frozenset[str]


_DECLARATION = r"\b(?:class|interface|object|enum)\s+{}\b"


def pool(profile: Profile, checkout: Path, work: Path) -> Pool:
    """Each class of the project that a case can ask about, with its functions."""
    files, graph = keys.production_files(checkout, profile), keys.Graph.read(work / "graph", profile)
    kotlin = {path: lines for path, lines in files.items() if path.endswith(".kt")}
    declared = {path: headers(lines) for path, lines in kotlin.items()}
    index = keys.SourceIndex(files, profile)
    compiled: dict[tuple[str, int], set[str]] = defaultdict(set)
    named: dict[str, str] = {}
    for module, directory in keys._class_directories(checkout, profile, graph.usable):
        for file in directory.rglob("*.class"):
            read = closure_oracle.read_class(file.read_bytes())
            source = index.find(read.name.rpartition("/")[0], read.source, module) if read.source else None
            if source is None or read.unnamed:
                continue
            # The descriptor of a value class is that of its content, so no question can ask about one.
            if not any(method.name == "box-impl" for method in read.methods):
                named[read.name] = source
            if source not in kotlin:
                continue
            renamed = closure_oracle.jvm_names("\n".join(kotlin[source]))
            for method in read.methods:
                if method.flags & keys.ACC_BRIDGE or method.first_line is None or method.first_line > len(kotlin[source]):
                    continue
                name = source_name(method.name, renamed)
                line = max((h.line for h in declared[source] if h.name == name and h.line <= method.first_line), default=None)
                if line is not None:
                    compiled[source, line].add("T" if method.returns_type_parameter else method.descriptor.rpartition(")")[2])
    inferred: dict[str, set[str]] = defaultdict(set)
    written: dict[str, set[str]] = defaultdict(set)
    undecided: set[str] = set()
    for path, found in declared.items():
        for header in found:
            site = f"{path}:{header.line}"
            match returned(kotlin[path], freezer.Header(path, header.line, header.name), frozenset(compiled[path, header.line])):
                case Inferred(str(name)):
                    inferred[name].add(site)
                case Written(str(name)):
                    written[name].add(site)
                case Other.OPEN:
                    undecided.add(site)
                case Inferred(None) | Written(None) | Other.LEFT_OUT:
                    pass
    functions = sum(map(len, declared.values()))
    if len(undecided) > MOST_OPEN * functions:
        raise ValueError(f"KEY_TOO_OPEN: the class files of {profile.name} do not decide {len(undecided)} of {functions} functions")
    asked = []
    for name, sites in sorted(inferred.items()):
        if name not in named or not FEWEST_LINES <= len(sites) <= MOST_LINES:
            continue
        simple = re.split(r"[/$]", name)[-1]
        places = [n for n, text in enumerate(files[named[name]], 1) if re.search(_DECLARATION.format(re.escape(simple)), text)]
        # A case names the class by its declaration, so exactly one line must declare it.
        if len(places) == 1:
            asked.append(Asked(f"{named[name]}:{places[0]}", re.sub(r"[/$]", ".", name), frozenset(sites), frozenset(written[name])))
    return Pool(profile, tuple(asked), frozenset(undecided))


class TooFew(Exception):
    """The pool cannot give the requested number of cases."""


def draw(held: Pool, number: int) -> list[Case]:
    generator = random.Random(f"{SEED} {held.profile.name}")
    asked = list(held.asked)
    generator.shuffle(asked)
    if len(asked) < number * LISTS:
        raise TooFew(f"TOO_FEW_CLASSES: {held.profile.name} has {len(asked)}")
    return [Case(f"{held.profile.name}-{at + 1:02d}", Question.RETURN_TYPES, held.profile.name, held.profile.source_roots,
                 tuple(spot.directory for spot in held.profile.blind_spots), tuple(asked[at * LISTS : (at + 1) * LISTS]), held.open)
            for at in range(number)]


def _pairs(texts: Sequence[str]) -> dict[str, str]:
    return {name: value for name, _, value in (text.partition("=") for text in texts)}


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    command = parser.add_subparsers(dest="command", required=True).add_parser("draw")
    command.add_argument("--cases", action="append", required=True, metavar="NAME=N")
    command.add_argument("--work", action="append", required=True, metavar="NAME=DIR")
    command.add_argument("--checkouts", type=Path, required=True)
    arguments = parser.parse_args(argv)
    wanted, work = _pairs(arguments.cases), _pairs(arguments.work)
    if wanted.keys() != work.keys():
        print(f"INVALID_ARGUMENTS: --cases names {sorted(wanted)}, and --work names {sorted(work)}")
        return 2
    cases: list[Case] = []
    subjects = {}
    for name in sorted(wanted):
        profile = Profile.read(PROFILES / f"{name}.json")
        held = pool(profile, (arguments.checkouts / name).resolve(), Path(work[name]).resolve())
        try:
            cases += draw(held, int(wanted[name]))
        except TooFew as error:
            print(error)
            return 1
        subjects[name] = {"revision": profile.revision, "cases": int(wanted[name]), "classes": len(held.asked), "open": len(held.open)}
        print(name, subjects[name], "lists by length:", sorted(Counter(len(a.lines) for a in held.asked).items()))
    freeze(cases, {"seed": SEED, "subjects": subjects}, Question.RETURN_TYPES.screen)
    print(f"{len(cases)} cases in {Question.RETURN_TYPES.screen}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
