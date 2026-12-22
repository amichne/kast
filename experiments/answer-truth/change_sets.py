"""Wide change sets: every call site of every probed function in one file, graded by the Kotlin compiler.

One case is one production source file. The question is the one that a change to that file raises: which
lines of the module call each of its functions? The expected lines come from the frozen compiler oracle.
No case, size or expected line comes from Kast.

An override is not in the question. A call through the overridden declaration can run it, but the oracle counts only
calls that the compiler binds to the override itself. An agent that lists both kinds would be marked wrong.

A file is a case only when it is larger than every task that the capable runner already solved with source
tools alone. `SOLVED` holds that size. See corpus.md for the evidence and for the order of work.

Usage:
  python change_sets.py plan --checkout HTTP4K
  python change_sets.py prompt --checkout HTTP4K --case NAME
  python change_sets.py grade --checkout HTTP4K --case NAME --answer ANSWER.txt

An answer holds one line for each function label: the label, then `path:line` items, or `-` for no call site.
"""

from __future__ import annotations

import argparse
import json
import re
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path

import compiler_oracle as oracle
import navigation
from review_placement import exact_mcnemar

CASES = Path(__file__).resolve().parent / "cases" / "compiler-http4k-core.json"
ALPHA = 0.05
OVERRIDE = re.compile(r"\boverride\b.*\bfun\b")


@dataclass(frozen=True)
class Size:
    """How much one question asks for: the functions, and their call sites added over the functions."""

    functions: int
    sites: int

    def exceeds(self, other: Size) -> bool:
        return self.functions > other.functions and self.sites > other.sites


# The largest number of functions, and of call sites, in one caller task that Sol 6.2 low solved exactly
# with source tools alone. The records are at the revision that corpus.md names.
SOLVED = Size(functions=4, sites=56)


@dataclass(frozen=True)
class Function:
    label: str
    name: str
    line: int
    expected: frozenset[str]
    text: frozenset[str]  # What a whole-word search for the name returns. This is a floor, not an agent.


@dataclass(frozen=True)
class ChangeSet:
    file: str
    functions: tuple[Function, ...]

    @property
    def name(self) -> str:
        return self.file.removeprefix(f"{navigation.MODULE}/src/main/kotlin/org/http4k/").removesuffix(".kt")

    @property
    def size(self) -> Size:
        return Size(len(self.functions), sum(len(f.expected) for f in self.functions))


@dataclass(frozen=True)
class Malformed:
    """The answer does not follow the format, so no function in it is graded as exact."""

    reason: str


@dataclass(frozen=True)
class Sites:
    by_label: Mapping[str, frozenset[str]]


Answer = Sites | Malformed


@dataclass(frozen=True)
class Score:
    functions: int
    exact: int
    expected: int
    found: int
    extra: int

    @property
    def solved(self) -> bool:
        return self.exact == self.functions


def discordant_pairs_needed(alpha: float = ALPHA) -> int:
    """The fewest one-sided wins, with no loss, that an exact two-sided McNemar test can call significant."""
    if not 0 < alpha < 1:
        raise ValueError("alpha is between 0 and 1")
    wins = 1
    while exact_mcnemar(wins, 0) >= alpha:
        wins += 1
    return wins


def can_show_gain(source_misses: int, alpha: float = ALPHA) -> bool:
    """A case set can show a completion gain only when the source arm misses at least this many cases."""
    return source_misses >= discordant_pairs_needed(alpha)


def _label(number: int) -> str:
    return f"F{number:02d}"


def change_sets(probes: Sequence[oracle.Probe], files: Mapping[str, Sequence[str]]) -> tuple[ChangeSet, ...]:
    """Every production file of the module that is larger than the solved size, in path order."""
    grouped: dict[str, list[oracle.Compiled]] = {}
    for probe in probes:
        file = probe.id.rsplit(":", 2)[0]
        if not isinstance(probe, oracle.Compiled) or not file.startswith(f"{navigation.MODULE}/src/main/"):
            continue
        if not OVERRIDE.search(files[file][int(probe.id.rsplit(":", 2)[1]) - 1]):
            grouped.setdefault(file, []).append(probe)
    module = {path: lines for path, lines in files.items() if path.startswith(f"{navigation.MODULE}/src/")}
    result = []
    for file, group in sorted(grouped.items()):
        functions = []
        for number, probe in enumerate(sorted(group, key=lambda p: int(p.id.rsplit(":", 2)[1])), 1):
            _, line, name = probe.id.rsplit(":", 2)
            expected = oracle.expected_sites(probe.uses, lambda site: site.rsplit(":", 1)[0] in module)
            functions.append(Function(_label(number), name, int(line), expected, frozenset()))
        candidate = ChangeSet(file, tuple(functions))
        if candidate.size.exceeds(SOLVED):
            searched = tuple(
                Function(f.label, f.name, f.line, f.expected, oracle.text_sites(f.name, f"{file}:{f.line}", module))
                for f in functions
            )
            result.append(ChangeSet(file, searched))
    return tuple(result)


def prompt(case: ChangeSet) -> str:
    """The task that every arm receives. An arm adds only its own tool guidance."""
    rows = "\n".join(f"{f.label} {f.name} at line {f.line}" for f in case.functions)
    return (
        f"We will change the behavior of each function listed below in {case.file}. The change compiles without an "
        "edit at any call, so no build or test reports a call that you miss.\n"
        f"Find every line under {navigation.MODULE}/src that calls each function, in main, test and testFixtures. "
        "Include implicit and operator calls, and calls inside the same file. Exclude imports, callable references, "
        "documentation, declarations and calls to another function with the same name. "
        "Count a call only for the function that the compiler selects there.\n"
        "Write one line for each label: the label, then full repository-relative path:line items separated by "
        "spaces, or - for no call. Write each location once for a label. Write no other text.\n"
        f"Functions\n{rows}\n"
    )


def parse(text: str, case: ChangeSet) -> Answer:
    labels = {f.label for f in case.functions}
    found: dict[str, frozenset[str]] = {}
    for line in filter(None, map(str.strip, text.splitlines())):
        label, *items = line.split()
        if label not in labels or label in found:
            return Malformed(f"Unknown or repeated label: {label}")
        sites = [] if items == ["-"] else items
        if not items or not all(map(navigation.valid_site, sites)):
            return Malformed(f"Invalid locations for {label}")
        found[label] = frozenset(sites)
    if found.keys() != labels:
        return Malformed(f"Missing labels: {' '.join(sorted(labels - found.keys()))}")
    return Sites(found)


def grade(answer: Answer, case: ChangeSet) -> Score:
    match answer:
        case Malformed():
            return Score(len(case.functions), 0, case.size.sites, 0, 0)
        case Sites(by_label):
            pairs = [(by_label[f.label], f.expected) for f in case.functions]
            return Score(
                functions=len(pairs),
                exact=sum(given == expected for given, expected in pairs),
                expected=case.size.sites,
                found=sum(len(given & expected) for given, expected in pairs),
                extra=sum(len(given - expected) for given, expected in pairs),
            )


def text_floor(case: ChangeSet) -> Score:
    return grade(Sites({f.label: f.text for f in case.functions}), case)


def load(checkout: Path) -> tuple[ChangeSet, ...]:
    document = oracle.load_frozen(CASES)
    oracle._require_revision(checkout, document.workspace.revision)
    _, files = oracle.frozen_probes(document, checkout)
    return change_sets(document.probes, files)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("plan", "prompt", "grade"):
        command = commands.add_parser(name)
        command.add_argument("--checkout", type=Path, required=True, help="Clean checkout of the pinned http4k")
        if name != "plan":
            command.add_argument("--case", required=True, help="A name that plan prints")
        if name == "grade":
            command.add_argument("--answer", type=Path, required=True)
    arguments = parser.parse_args()
    cases = load(arguments.checkout.resolve())
    if arguments.command == "plan":
        print("case", "functions", "sites", "text_exact", "text_found", "text_extra", sep="\t")
        for case in cases:
            floor = text_floor(case)
            print(case.name, case.size.functions, case.size.sites, floor.exact, floor.found, floor.extra, sep="\t")
        return
    selected = {case.name: case for case in cases}
    if arguments.case not in selected:
        parser.error(f"UNKNOWN_CASE: {arguments.case}. Use one of {' '.join(selected)}")
    case = selected[arguments.case]
    if arguments.command == "prompt":
        print(prompt(case), end="")
        return
    answer = parse(arguments.answer.read_text(encoding="utf-8"), case)
    score = grade(answer, case)
    print(json.dumps({
        "case": case.name, "solved": score.solved, "functions": score.functions, "exact": score.exact,
        "expected": score.expected, "found": score.found, "extra": score.extra,
        "malformed": answer.reason if isinstance(answer, Malformed) else None,
    }))


if __name__ == "__main__":
    main()
