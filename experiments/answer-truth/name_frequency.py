"""Caller questions of equal size whose function names are rare, medium or common in the text, with a stated confidence.

Text search returns each line that contains a name, and an agent must then reject the lines that call something else.
These cases hold the size of the correct answer constant and change only the number of those lines. They ask
whether the saving from Kast increases with that number. Each answer also states, for each function, whether its list is
`complete` or `not-proven`, so a wrong list that the agent calls complete can be counted.

A frequency case has five functions with different names. The common cases come first, from the scarce common names.
Each rare or medium case then takes, for each function of a common case, the unused function whose number of calls is
nearest. The wide change sets are asked in the same form, but only the confidence measure uses them.

The expected lines come from the frozen compiler oracle. No case, size or expected line comes from Kast.

Two modules have cases. The cases of http4k follow from its frozen oracle, so nothing else records them. The oracle of
Konsist covers every function in the module and is too large to keep. `freeze` selects its cases once, and then keeps the
functions of each case and only their probes.

Usage:
  python name_frequency.py plan --workspace http4k --checkout DIR
  python name_frequency.py prompt --workspace http4k --checkout DIR --case NAME
  python name_frequency.py grade --workspace http4k --checkout DIR --case NAME --answer ANSWER.txt
  python name_frequency.py freeze --workspace konsist --checkout DIR --batch BATCH.json
  python name_frequency.py report --ledger LEDGER.tsv
  python name_frequency.py productivity --ledger LEDGER.tsv
  python name_frequency.py stability --ledger LEDGER.tsv

An answer holds one line for each label: the label, `complete` or `not-proven`, then `path:line` items, or `-` for no call.
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import random
import re
import statistics
from collections.abc import Callable, Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

import batch_oracle
import change_sets
import compiler_oracle as oracle
import navigation
from review_placement import exact_mcnemar

SEED = 20261222
CASES_PER_BAND = 6
FUNCTIONS_PER_CASE = 5
WIDE_CASES = 6
ROOT = Path(__file__).resolve().parent / "cases"


class Band(Enum):
    """How many lines of the module contain the name of each function, as [first, end)."""

    RARE = (1, 20)
    MEDIUM = (20, 100)
    COMMON = (100, 1_000_000)

    def holds(self, lines: int) -> bool:
        first, end = self.value
        return first <= lines < end


@dataclass(frozen=True)
class Target:
    """One function in a question, with its calls and the lines that contain its name."""

    file: str
    name: str
    line: int
    expected: frozenset[str]
    text: frozenset[str]

    @property
    def id(self) -> str:
        return f"{self.file}:{self.line}:{self.name}"


@dataclass(frozen=True)
class Case:
    name: str
    targets: tuple[Target, ...]

    @property
    def labelled(self) -> tuple[tuple[str, Target], ...]:
        return tuple((f"F{number:02d}", target) for number, target in enumerate(self.targets, 1))

    @property
    def calls(self) -> int:
        return sum(len(target.expected) for target in self.targets)

    @property
    def text_lines(self) -> int:
        """The lines that a search for each name returns, added over the functions."""
        return sum(len(target.text) for target in self.targets)


class TooFewFunctions(Exception):
    """The oracle holds too few unused functions to fill every case."""


def _order(target: Target) -> str:
    """A fixed pseudo-random order that does not depend on the Python version."""
    return hashlib.sha256(f"{SEED}:{target.id}".encode()).hexdigest()


def eligible(targets: Iterable[Target], most_calls: int) -> tuple[Target, ...]:
    """Functions with a call, where each call is on a line that contains the name, so the text lines are the search work."""
    return tuple(t for t in targets if 0 < len(t.expected) <= most_calls and t.expected <= t.text)


def common_cases(pool: Sequence[Target]) -> list[list[Target]]:
    """Give each function, most calls first, to the open case with the fewest calls that does not have its name."""
    cases: list[list[Target]] = [[] for _ in range(CASES_PER_BAND)]
    for target in sorted(pool, key=lambda t: (-len(t.expected), _order(t))):
        is_open = [c for c in cases if len(c) < FUNCTIONS_PER_CASE and target.name not in {t.name for t in c}]
        if is_open:
            min(is_open, key=lambda c: (sum(len(t.expected) for t in c), len(c))).append(target)
    if any(len(case) < FUNCTIONS_PER_CASE for case in cases):
        raise TooFewFunctions(Band.COMMON.name)
    return cases


def matched_cases(band: Band, pool: Sequence[Target], models: Sequence[Sequence[Target]]) -> list[list[Target]]:
    """For each function of each model case, most calls first, the unused function whose number of calls is nearest."""
    cases: list[list[Target]] = [[] for _ in models]
    unused = set(pool)
    slots = sorted(((len(t.expected), index) for index, model in enumerate(models) for t in model), reverse=True)
    for calls, index in slots:
        names = {t.name for t in cases[index]}
        candidates = [t for t in unused if t.name not in names]
        if not candidates:
            raise TooFewFunctions(band.name)
        nearest = min(candidates, key=lambda t: (abs(len(t.expected) - calls), _order(t)))
        unused.remove(nearest)
        cases[index].append(nearest)
    return cases


def frequency_cases(targets: Iterable[Target], most_calls: int) -> tuple[Case, ...]:
    pools = {band: [t for t in eligible(targets, most_calls) if band.holds(len(t.text))] for band in Band}
    common = common_cases(pools[Band.COMMON])
    by_band = {
        Band.RARE: matched_cases(Band.RARE, pools[Band.RARE], common),
        Band.MEDIUM: matched_cases(Band.MEDIUM, pools[Band.MEDIUM], common),
        Band.COMMON: common,
    }
    return tuple(
        Case(f"{band.name.lower()}-{number}", tuple(sorted(case, key=lambda t: t.id)))
        for band, cases in by_band.items()
        for number, case in enumerate(cases, 1)
    )


def wide_case(change: change_sets.ChangeSet) -> Case:
    return Case(
        f"wide-{change.name.rsplit('/', 1)[-1]}",
        tuple(Target(change.file, f.name, f.line, f.expected, f.text) for f in change.functions),
    )


def module_targets(
    probes: Sequence[oracle.Probe], files: Mapping[str, Sequence[str]], module_path: str
) -> tuple[Target, ...]:
    """Every production function that the oracle covers and that is no override."""
    module = {path: lines for path, lines in files.items() if path.startswith(f"{module_path}/src/")}
    words = _lines_by_word(module)
    result = []
    for probe in probes:
        file, number, name = probe.id.rsplit(":", 2)
        line = int(number)
        if not isinstance(probe, oracle.Compiled) or not file.startswith(f"{module_path}/src/main/"):
            continue
        if change_sets.OVERRIDE.search(files[file][line - 1]):
            continue
        expected = oracle.expected_sites(probe.uses, lambda site: site.rsplit(":", 1)[0] in module)
        result.append(Target(file, name, line, expected, words.get(name, frozenset()) - {f"{file}:{line}"}))
    return tuple(result)


def _lines_by_word(files: Mapping[str, Sequence[str]]) -> dict[str, frozenset[str]]:
    """The lines that hold each whole word, less imports, as `compiler_oracle.text_sites` finds them for one name."""
    found: dict[str, set[str]] = {}
    for path, lines in files.items():
        for number, text in enumerate(lines, 1):
            if not oracle._IMPORT.match(text):
                for word in set(re.findall(r"\w+", text)):
                    found.setdefault(word, set()).add(f"{path}:{number}")
    return {word: frozenset(sites) for word, sites in found.items()}


def unused_targets(
    probes: Sequence[oracle.Probe], files: Mapping[str, Sequence[str]], changes: Sequence[change_sets.ChangeSet]
) -> tuple[Target, ...]:
    """The http4k functions that no wide change set holds."""
    used = {(change.file, f.line) for change in changes for f in change.functions}
    return tuple(t for t in module_targets(probes, files, navigation.MODULE) if (t.file, t.line) not in used)


def wide_cases(targets: Iterable[Target]) -> tuple[Case, ...]:
    """Whole files in the range of sizes of the http4k wide change sets, the first six in a fixed pseudo-random order."""
    by_file: dict[str, list[Target]] = {}
    for target in targets:
        by_file.setdefault(target.file, []).append(target)
    cases = [
        Case(f"wide-{Path(file).stem}", tuple(sorted(group, key=lambda t: t.line))) for file, group in by_file.items()
    ]
    fitting = [case for case in cases if 5 <= len(case.targets) <= 26 and 57 <= case.calls <= 246]
    if len(fitting) < WIDE_CASES:
        raise TooFewFunctions("WIDE")
    return tuple(sorted(fitting, key=lambda case: _order(case.targets[0]))[:WIDE_CASES])


@dataclass(frozen=True)
class Http4k:
    """The cases follow from the frozen oracle that marked one function in each compile."""

    path: str = navigation.MODULE
    source_sets: tuple[str, ...] = ("main", "test", "testFixtures")
    # Rare names have no function with more calls than this, so a larger one has no equal.
    most_calls: int = 40

    def load(self, checkout: Path) -> tuple[Case, ...]:
        document = oracle.load_frozen(change_sets.CASES)
        changes = change_sets.load(checkout)
        _, files = oracle.frozen_probes(document, checkout)
        targets = unused_targets(document.probes, files, changes)
        return (*frequency_cases(targets, self.most_calls), *map(wide_case, changes))


@dataclass(frozen=True)
class Konsist:
    """The cases are frozen, because the oracle of the whole module is too large to keep."""

    path: str = "lib"
    source_sets: tuple[str, ...] = ("main", "test", "apiTest", "integrationTest", "konsistTest", "testsnippet")
    # A rare name is on at most 19 lines, so no rare function can match one with more calls.
    most_calls: int = 19
    repository: str = "https://github.com/LemonAppDev/konsist"
    revision: str = "d292a43d7bc25b6558a692bd4bf8a8b2e4042cda"
    tasks: tuple[str, ...] = (
        ":lib:compileKotlin", ":lib:compileTestKotlin", ":lib:compileApiTestKotlin",
        ":lib:compileIntegrationTestKotlin", ":lib:compileKonsistTestKotlin", ":lib:compileTestsnippetKotlin",
    )
    oracle_file: Path = ROOT / "compiler-konsist-lib.json"
    cases_file: Path = ROOT / "name-frequency-konsist-lib.tsv"

    @property
    def scope(self) -> tuple[str, ...]:
        return tuple(sorted(f"{self.path}/src/{name}/kotlin" for name in self.source_sets))

    def select(self, probes: Sequence[oracle.Probe], files: Mapping[str, Sequence[str]]) -> tuple[Case, ...]:
        targets = module_targets(probes, files, self.path)
        wide = wide_cases(targets)
        used = {target.id for case in wide for target in case.targets}
        return (*frequency_cases([t for t in targets if t.id not in used], self.most_calls), *wide)

    def freeze(self, checkout: Path, probes: Sequence[oracle.Probe]) -> tuple[Case, ...]:
        oracle._require_revision(checkout, self.revision)
        files = oracle.scope_files(checkout, self.scope)
        cases = self.select(probes, files)
        kept = {target.id for case in cases for target in case.targets}
        workspace = oracle.Workspace(self.repository, self.revision, self.path, "lib", self.source_sets)
        document = oracle.FrozenOracle(
            workspace, self.tasks, self.scope, oracle.sources_digest(files), tuple(p for p in probes if p.id in kept)
        )
        self.oracle_file.write_text(json.dumps(document.encode()) + "\n", encoding="utf-8")
        rows = [f"{case.name}\t{target.id}\n" for case in cases for target in case.targets]
        self.cases_file.write_text("case\tfunction\n" + "".join(rows), encoding="utf-8")
        return cases

    def load(self, checkout: Path) -> tuple[Case, ...]:
        document = oracle.load_frozen(self.oracle_file)
        oracle._require_revision(checkout, document.workspace.revision)
        _, files = oracle.frozen_probes(document, checkout)
        targets = {target.id: target for target in module_targets(document.probes, files, self.path)}
        members: dict[str, list[Target]] = {}
        with self.cases_file.open(encoding="utf-8", newline="") as source:
            for row in csv.DictReader(source, delimiter="\t"):
                members.setdefault(row["case"], []).append(targets[row["function"]])
        return tuple(Case(name, tuple(group)) for name, group in members.items())


HTTP4K = Http4k()
KONSIST = Konsist()
Workspace = Http4k | Konsist
WORKSPACES: Mapping[str, Workspace] = {"http4k": HTTP4K, "konsist": KONSIST}


def _listed(names: Sequence[str]) -> str:
    return f"{', '.join(names[:-1])} and {names[-1]}"


def prompt(case: Case, workspace: Workspace) -> str:
    """The task that every arm receives. An arm adds only its own tool guidance."""
    rows = "\n".join(f"{label} {target.name} at {target.file}:{target.line}" for label, target in case.labelled)
    return (
        "We will change the behavior of each function listed below. The change compiles without an edit at any call, "
        "so no build or test reports a call that you miss.\n"
        f"Find every line under {workspace.path}/src that calls each function, in {_listed(workspace.source_sets)}. "
        "Include implicit and operator calls, and calls inside the same file. Exclude imports, callable references, "
        "documentation, declarations and calls to another function with the same name. "
        "Count a call only for the function that the compiler selects there. If the compiler selects an override, the call "
        "is not a call to the function that it overrides, also when the overriding class calls its own function. "
        "Count only lines in .kt and .java files. Files with another extension, such as .ktdoc, are documentation.\n"
        "Write one line for each label: the label, then complete or not-proven, then path:line items separated by spaces, "
        f"or - for no call. Start each path with {workspace.path}/src/. Write complete only if you established that the list has every "
        "call and no other line. Otherwise write not-proven. We check a not-proven list by hand and use a complete list "
        "without a check. Write each location once for a label. Write no other text.\n"
        f"Functions\n{rows}\n"
    )


class Confidence(Enum):
    COMPLETE = "complete"
    NOT_PROVEN = "not-proven"


@dataclass(frozen=True)
class Claim:
    confidence: Confidence
    sites: frozenset[str]


@dataclass(frozen=True)
class Unreadable:
    """No line for this label follows the format. It is not exact, and it makes no claim to be complete."""


class Verdict(Enum):
    """What one list is worth to a person who checks each list that is not called complete."""

    TRUSTED = "exact, and called complete"
    CAUTIOUS = "exact, but not called complete"
    WARNED = "wrong, and not called complete"
    MISLEADING = "wrong, but called complete"


_CONFIDENCES = frozenset(confidence.value for confidence in Confidence)


def parse(text: str, case: Case, workspace: Workspace) -> dict[str, Claim | Unreadable]:
    """The claim for each label. A claim is a line with the label, the function name or not, and then the confidence.

    Other text is ignored. A label with no claim, or with two, is unreadable.
    """
    names = {label: target.name for label, target in case.labelled}
    lines: dict[str, list[list[str]]] = {label: [] for label in names}
    for raw in text.splitlines():
        label, *rest = raw.strip().strip("`").split() or [""]
        if label not in lines:
            continue
        claim = rest[1:] if rest[:1] == [names[label]] else rest
        if claim and claim[0] in _CONFIDENCES:
            lines[label].append(claim)
    return {label: _claim(found, workspace) for label, found in lines.items()}


def _is_site(text: str, workspace: Workspace) -> bool:
    """Whether the text is a line in a source set. A file of the wrong kind is readable, and it makes the list wrong."""
    sets = "|".join(workspace.source_sets)
    pattern = rf"{re.escape(workspace.path)}/src/(?:{sets})/(?:kotlin|java)/[^:\n]+\.\w+:[1-9][0-9]*"
    return re.fullmatch(pattern, text) is not None and not {"", ".", ".."} & set(text.split("/"))


def _claim(found: Sequence[Sequence[str]], workspace: Workspace) -> Claim | Unreadable:
    if len(found) != 1 or len(found[0]) < 2:
        return Unreadable()
    word, *items = found[0]
    sites = [] if items == ["-"] else items
    if not all(_is_site(site, workspace) for site in sites):
        return Unreadable()
    return Claim(Confidence(word), frozenset(sites))


def verdict(claim: Claim | Unreadable, expected: frozenset[str]) -> Verdict:
    match claim:
        case Unreadable():
            return Verdict.WARNED
        case Claim(Confidence.COMPLETE, sites):
            return Verdict.TRUSTED if sites == expected else Verdict.MISLEADING
        case Claim(Confidence.NOT_PROVEN, sites):
            return Verdict.CAUTIOUS if sites == expected else Verdict.WARNED


def grade(claims: Mapping[str, Claim | Unreadable], case: Case) -> dict[str, Verdict]:
    return {label: verdict(claims[label], target.expected) for label, target in case.labelled}


class Arm(Enum):
    SOURCE = "source"
    KAST = "kast"


@dataclass(frozen=True)
class Episode:
    """One session of one model: what its lists were worth, and what they cost."""

    model: str
    case: str
    arm: Arm
    text_lines: int
    verdicts: Mapping[Verdict, int]
    usd: float
    run: int
    tokens: int
    calls: int

    @property
    def functions(self) -> int:
        return sum(self.verdicts.values())

    @property
    def complete(self) -> bool:
        return self.verdicts[Verdict.TRUSTED] == self.functions

    @property
    def in_frequency_set(self) -> bool:
        return not self.case.startswith("wide-")


def read_ledger(path: Path) -> tuple[Episode, ...]:
    episodes = []
    with path.open(encoding="utf-8", newline="") as source:
        for row in csv.DictReader(source, delimiter="\t"):
            episode = Episode(
                row["model"], row["case"], Arm(row["arm"]), int(row["text_lines"]),
                {verdict: int(row[verdict.name.lower()]) for verdict in Verdict}, float(row["usd"]),
                int(row["run"]), int(row["tokens"]), int(row["calls"]),
            )
            if episode.functions != int(row["functions"]) or not 0 <= int(row["unreadable"]) <= episode.verdicts[Verdict.WARNED]:
                raise ValueError(f"Invalid verdict counts for {episode.case}")
            if episode.arm is Arm.SOURCE and int(row["kast_commands"]) != 0:
                raise ValueError(f"Source session used Kast on {episode.case}")
            episodes.append(episode)
    return tuple(episodes)


def productivity(episodes: Sequence[Episode]) -> dict[str, dict[str, int | float | None]]:
    """Descriptive cost per fully verified batch. Every attempt contributes its entire session cost."""
    if len({e.model for e in episodes}) != 1:
        raise ValueError("Choose one model and one study")
    pairs: dict[tuple[str, int], dict[Arm, Episode]] = {}
    for e in episodes:
        if (min(e.functions, e.run, e.tokens, e.calls) <= 0 or min(e.verdicts.values()) < 0
                or not math.isfinite(e.usd) or e.usd <= 0):
            raise ValueError(f"Invalid session for {e.case}")
        pair = pairs.setdefault((e.case, e.run), {})
        if e.arm in pair:
            raise ValueError(f"Duplicate session for {e.case}")
        pair[e.arm] = e
    for (case, _), pair in pairs.items():
        if set(pair) != set(Arm) or len({(e.functions, e.calls, e.text_lines) for e in pair.values()}) != 1:
            raise ValueError(f"Missing or unequal comparison for {case}")
    matched = [pair for pair in pairs.values() if all(e.complete for e in pair.values())]
    result = {}
    for arm in Arm:
        sessions = [pair[arm] for pair in pairs.values()]
        complete = sum(e.complete for e in sessions)
        usd = math.fsum(e.usd for e in sessions)
        result[arm.value] = {
            "sessions": len(sessions),
            "exact": sum(e.verdicts[Verdict.TRUSTED] + e.verdicts[Verdict.CAUTIOUS] == e.functions for e in sessions),
            "complete": complete,
            "misleading_lists": sum(e.verdicts[Verdict.MISLEADING] for e in sessions),
            "tokens": sum(e.tokens for e in sessions),
            "usd": round(usd, 6),
            "usd_per_complete": round(usd / complete, 6) if complete else None,
            "both_complete": len(matched),
            "usd_when_both_complete": round(math.fsum(pair[arm].usd for pair in matched), 6),
        }
    return result


def cost_stability(episodes: Sequence[Episode], rounds: int = 20_000) -> dict[str, object]:
    """Vary the case mix within each stratum, always resampling both arms and every repeat together."""
    productivity(episodes)  # Validate every pair before collapsing repeats.
    cases = sorted({e.case for e in episodes})
    strata: dict[str, list[str]] = {}
    totals = {}
    for case in cases:
        strata.setdefault(case.split("-", 1)[0], []).append(case)
        for arm in Arm:
            rows = [e for e in episodes if e.case == case and e.arm is arm]
            totals[case, arm] = math.fsum(e.usd for e in rows), sum(e.complete for e in rows)

    def saving(sample: list[str]) -> float | None:
        prices = {}
        for arm in Arm:
            selected = [totals[case, arm] for case in sample]
            complete = sum(count for _, count in selected)
            if not complete:
                return None
            prices[arm] = math.fsum(usd for usd, _ in selected) / complete
        return 1 - prices[Arm.KAST] / prices[Arm.SOURCE]

    leave_out = [saving(cases[:i] + cases[i+1:]) for i in range(len(cases))]
    generator = random.Random(SEED)
    draws = []
    for _ in range(rounds):
        mix = [case for group in strata.values() for case in generator.choices(group, k=len(group))]
        result = saving(mix)
        if result is not None:
            draws.append(result)
    draws.sort()
    tail = rounds // 40
    return {
        "cases": len(cases), "saving": saving(cases), "rounds": rounds, "undefined": rounds - len(draws),
        "lower_spend": sum(totals[c, Arm.KAST][0] < totals[c, Arm.SOURCE][0] for c in cases),
        "leave_one_out": [min(leave_out), max(leave_out)] if None not in leave_out else None,
        "middle_95": [draws[tail], draws[-tail-1]] if rounds > 0 and len(draws) == rounds else None,
    }


def _ranks(values: Sequence[float]) -> list[float]:
    ordered = sorted(values)
    return [ordered.index(value) + (ordered.count(value) + 1) / 2 for value in values]


def spearman(xs: Sequence[float], ys: Sequence[float]) -> float:
    return statistics.correlation(_ranks(xs), _ranks(ys))


def permutation_p(xs: Sequence[float], ys: Sequence[float], rounds: int = 20_000) -> float:
    """Two-sided p of the rank correlation, against seeded random pairings of the same values."""
    observed, shuffled, generator = abs(spearman(xs, ys)), list(ys), random.Random(SEED)
    extreme = 0
    for _ in range(rounds):
        generator.shuffle(shuffled)
        extreme += abs(spearman(xs, shuffled)) >= observed - 1e-12
    return (extreme + 1) / (rounds + 1)


def _mean(episodes: Iterable[Episode], arm: Arm, value: Callable[[Episode], float]) -> float:
    return statistics.fmean(value(e) for e in episodes if e.arm is arm)


def _paired(by_case: Mapping[str, Sequence[Episode]], value: Callable[[Episode], float]) -> dict[str, object]:
    """Cases where Kast is lower, and where source is lower, with an exact two-sided sign test. Ties are left out."""
    differences = [_mean(es, Arm.KAST, value) - _mean(es, Arm.SOURCE, value) for es in by_case.values()]
    lower, higher = sum(d < 0 for d in differences), sum(d > 0 for d in differences)
    return {"kast_lower": lower, "source_lower": higher, "sign_p": exact_mcnemar(lower, higher)}


def report(episodes: Sequence[Episode]) -> dict[str, object]:
    """The registered measures for one model. name-frequency.md states which of them are primary for each workspace."""
    by_case: dict[str, list[Episode]] = {}
    for episode in episodes:
        by_case.setdefault(episode.case, []).append(episode)
    frequency = {case: es for case, es in by_case.items() if es[0].in_frequency_set}
    ratio = {
        case: _mean(es, Arm.KAST, lambda e: e.usd) / _mean(es, Arm.SOURCE, lambda e: e.usd) for case, es in by_case.items()
    }
    lines = [es[0].text_lines for es in frequency.values()]
    logs = [math.log(ratio[case]) for case in frequency]
    groups: dict[str, list[float]] = {}
    for case, value in ratio.items():
        groups.setdefault(case.split("-")[0], []).append(value)
    return {
        "cases": len(by_case),
        "episodes": len(episodes),
        "cost_pattern": {"spearman": round(spearman(lines, logs), 3), "p": round(permutation_p(lines, logs), 5)},
        "misleading_lists": _paired(by_case, lambda e: e.verdicts[Verdict.MISLEADING]),
        "lists_not_trusted": _paired(by_case, lambda e: sum(e.verdicts.values()) - e.verdicts[Verdict.TRUSTED]),
        "cost_all_cases": _paired(by_case, lambda e: e.usd),
        "cost_ratio_by_group": {group: round(statistics.geometric_mean(values), 3) for group, values in groups.items()},
        "totals": {
            arm.value: {
                **{v.name.lower(): sum(e.verdicts[v] for e in episodes if e.arm is arm) for v in Verdict},
                "usd": round(sum(e.usd for e in episodes if e.arm is arm), 4),
            }
            for arm in Arm
        },
        "cost_ratio": {case: round(value, 3) for case, value in ratio.items()},
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("plan", "prompt", "grade"):
        command = commands.add_parser(name)
        command.add_argument("--workspace", choices=sorted(WORKSPACES), required=True)
        command.add_argument("--checkout", type=Path, required=True, help="Clean checkout of the pinned revision")
        if name != "plan":
            command.add_argument("--case", required=True, help="A name that plan prints")
        if name == "grade":
            command.add_argument("--answer", type=Path, required=True)
    freeze = commands.add_parser("freeze")
    freeze.add_argument("--workspace", choices=["konsist"], required=True)
    freeze.add_argument("--checkout", type=Path, required=True)
    freeze.add_argument("--batch", type=Path, required=True)
    reports = {"report": report, "productivity": productivity, "stability": cost_stability}
    for name in reports:
        commands.add_parser(name).add_argument("--ledger", type=Path, required=True)
    arguments = parser.parse_args()
    if arguments.command in reports:
        episodes = read_ledger(arguments.ledger)
        models = sorted({episode.model for episode in episodes})
        summarize = reports[arguments.command]
        print(json.dumps({model: summarize([e for e in episodes if e.model == model]) for model in models}, indent=1))
        return
    checkout = arguments.checkout.resolve()
    if arguments.command == "freeze":
        frozen = KONSIST.freeze(checkout, batch_oracle.read_batch(arguments.batch))
        print(json.dumps({"cases": len(frozen), "functions": sum(len(case.targets) for case in frozen)}))
        return
    workspace = WORKSPACES[arguments.workspace]
    cases = workspace.load(checkout)
    if arguments.command == "plan":
        print("case", "functions", "calls", "text_lines", "names", sep="\t")
        for case in cases:
            print(case.name, len(case.targets), case.calls, case.text_lines, " ".join(t.name for t in case.targets), sep="\t")
        return
    selected = {case.name: case for case in cases}
    if arguments.case not in selected:
        parser.error(f"UNKNOWN_CASE: {arguments.case}. Use one of {' '.join(selected)}")
    case = selected[arguments.case]
    if arguments.command == "prompt":
        print(prompt(case, workspace), end="")
        return
    verdicts = grade(parse(arguments.answer.read_text(encoding="utf-8"), case, workspace), case)
    print(json.dumps({"case": case.name, "verdicts": {label: found.name for label, found in verdicts.items()}}))


if __name__ == "__main__":
    main()
