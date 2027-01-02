#!/usr/bin/env python3
"""Compute each published number from the newest record of its experiment, and refuse a page that differs.

    evidence.py report                    print each measure and each claim
    evidence.py check                     fail on a changed input, a claim that no longer holds, or a page that differs
    evidence.py write                     put the computed values into the pages
    evidence.py accept ID --observations FILE --date DATE --kast VERSION --commit SHA --harness SHA --plan SHA|none
                                          replace the record of one experiment, and print what changed

A record is `ID/experiment.json` and `ID/observations.tsv`. One row holds one unit, so paired results share a row.
`claims.json` holds each sentence that the site states, with the measures that must support it. A page marks a value as
`<span data-evidence="ID.MEASURE.FIELD">value</span>`. No file here stores a computed number.
"""

from __future__ import annotations

import argparse
import csv
import datetime
import hashlib
import io
import json
import math
import re
import shutil
import sys
import tempfile
from collections.abc import Callable, Collection, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum, unique
from fractions import Fraction
from pathlib import Path
from typing import assert_never

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "host-work"))  # The strict JSON readers have one copy.

from decoding import ContractError, as_list, as_object, closed_object, decode, field, text  # noqa: E402

import exact  # noqa: E402
from exact import Interval, Tail, TooFew  # noqa: E402
from rank_test import Finding, Group, RatioRange, TooFewPairs, judge_claim, ratio_range  # noqa: E402

REPOSITORY = HERE.parents[1]
SOURCES = frozenset({"evidence.py", "exact.py", "test_evidence.py", "test_exact.py", "rank_test.py", "test_rank_test.py", "claims.json"})
RECORD_FILES = frozenset({"experiment.json", "observations.tsv"})
SIGNIFICANT = 0.05
# The programs beside the records. A new directory needs a claim that it supports.
HARNESSES = frozenset({"answer-truth", "first-answer", "host-work"})
Row = Mapping[str, str]


# Observations


@dataclass(frozen=True, slots=True)
class Condition:
    """The rows whose columns hold one of the named values."""

    columns: Mapping[str, frozenset[str]]

    def holds(self, row: Row) -> bool:
        return all(row[column] in values for column, values in self.columns.items())


@dataclass(frozen=True, slots=True)
class Planned:
    """The hypothesis and its test were committed before the run."""

    tail: Tail


@dataclass(frozen=True, slots=True)
class Described:
    """The measure has a range and no test, because no plan named it before the run."""


Role = Planned | Described


@dataclass(frozen=True, slots=True)
class Share:
    hit: Condition
    among: Condition


@dataclass(frozen=True, slots=True)
class PairedShare:
    treatment: Condition
    baseline: Condition
    among: Condition
    role: Role


@unique
class Unit(Enum):
    USD = "usd"
    SECONDS = "seconds"


@dataclass(frozen=True, slots=True)
class PairedRatio:
    treatment: str
    baseline: str
    unit: Unit


@dataclass(frozen=True, slots=True)
class Arm:
    rows: Condition
    seconds: str


@dataclass(frozen=True, slots=True)
class PlannedTimes:
    """Trials that share no unit, each on its own machine. Only times with equal `stratum` and `machine` are compared.

    The plan gives the limit of p, so Holm does not adjust it again.
    """

    treatment: Arm
    baseline: Arm
    among: Condition
    stratum: str
    machine: str
    limit: Fraction


Measure = Share | PairedShare | PairedRatio | PlannedTimes

# Results


@dataclass(frozen=True, slots=True)
class ShareResult:
    hits: int
    units: int
    interval: Interval


@dataclass(frozen=True, slots=True)
class Tested:
    p: float


@dataclass(frozen=True, slots=True)
class NotTested:
    pass


@dataclass(frozen=True, slots=True)
class PairedShareResult:
    pairs: int
    treatment: int
    baseline: int
    gained: int
    lost: int
    interval: Interval
    test: Tested | NotTested


@dataclass(frozen=True, slots=True)
class PairedRatioResult:
    pairs: int
    treatment: float
    baseline: float
    below: int
    above: int
    median: float
    interval: Interval
    unit: Unit


@dataclass(frozen=True, slots=True)
class PlannedTimesResult:
    trials: int
    finding: Finding
    ratio: RatioRange


Result = ShareResult | PairedShareResult | PairedRatioResult | PlannedTimesResult


@unique
class Expectation(Enum):
    """What a measure must show before a claim may rest on it."""

    NO_UNIT = "NO_UNIT"  # No unit had the counted outcome.
    PLANNED_GAIN = "PLANNED_GAIN"  # The planned test found that the treatment does better.
    PLANNED_GAIN_NOT_SHOWN = "PLANNED_GAIN_NOT_SHOWN"  # The planned test did not find that the treatment does better.
    PLANNED_FASTER = "PLANNED_FASTER"  # The treatment is faster in each stratum, and p is within the limit of the plan.
    RATIO_BELOW_ONE = "RATIO_BELOW_ONE"  # The whole range of the median ratio is below 1.
    RATIO_NOT_SETTLED = "RATIO_NOT_SETTLED"  # The range of the median ratio holds 1, so no direction is shown.


@dataclass(frozen=True, slots=True)
class Support:
    measure: str
    expects: Expectation


@dataclass(frozen=True, slots=True)
class Claim:
    id: str
    statement: str
    supports: tuple[Support, ...]


@dataclass(frozen=True, slots=True)
class Run:
    date: str
    kast: str
    commit: str
    harness: str


@dataclass(frozen=True, slots=True)
class Experiment:
    id: str
    run: Run
    inputs: Mapping[str, str]
    measures: Mapping[str, Measure]
    rows: tuple[Row, ...]


class EvidenceError(Exception):
    """The records and the pages do not agree. The message starts with a closed name of the fault."""


# Decoding


def _condition(value: object, columns: frozenset[str], location: str) -> Condition:
    found: dict[str, frozenset[str]] = {}
    for column, values in as_object(value, location).items():
        if column not in columns:
            raise ContractError(f"{location}.{column}: observations.tsv has no such column")
        found[column] = frozenset(str(item) for item in as_list(values, f"{location}.{column}"))
    return Condition(found)


def _role(value: object, plan: str, location: str) -> Role:
    if value == "described":
        return Described()
    if plan == "none":
        raise ContractError(f"{location}: a tested measure needs a plan that was committed before the run")
    return Planned(Tail(value))


def _column(value: Mapping[str, object], key: str, columns: frozenset[str], location: str) -> str:
    found = text(value, key, location)
    if found not in columns:
        raise ContractError(f"{location}.{key}: observations.tsv has no column {found}")
    return found


def _arm(value: object, columns: frozenset[str], location: str) -> Arm:
    row = closed_object(value, frozenset({"rows", "seconds"}), location)
    return Arm(_condition(row["rows"], columns, f"{location}.rows"), _column(row, "seconds", columns, location))


def _limit(value: Mapping[str, object], location: str) -> Fraction:
    found = text(value, "limit", location)
    parts = re.fullmatch(r"1/([1-9]\d*)", found)
    if parts is None or int(parts[1]) < 20:
        raise ContractError(f"{location}.limit: 1/N with N of 20 or more is required, and it is {found}")
    return Fraction(1, int(parts[1]))


def _measure(value: object, columns: frozenset[str], plan: str, location: str) -> Measure:
    kind = text(as_object(value, location), "kind", location)
    if kind == "share":
        row = closed_object(value, frozenset({"kind", "hit", "among"}), location)
        return Share(_condition(row["hit"], columns, f"{location}.hit"), _condition(row["among"], columns, f"{location}.among"))
    if kind == "paired-share":
        row = closed_object(value, frozenset({"kind", "treatment", "baseline", "among", "test"}), location)
        return PairedShare(
            _condition(row["treatment"], columns, f"{location}.treatment"),
            _condition(row["baseline"], columns, f"{location}.baseline"),
            _condition(row["among"], columns, f"{location}.among"),
            _role(row["test"], plan, f"{location}.test"),
        )
    if kind == "paired-ratio":
        row = closed_object(value, frozenset({"kind", "treatment", "baseline", "unit"}), location)
        return PairedRatio(
            _column(row, "treatment", columns, location), _column(row, "baseline", columns, location), Unit(row["unit"])
        )
    if kind == "planned-times":
        row = closed_object(value, frozenset({"kind", "treatment", "baseline", "among", "stratum", "machine", "limit"}), location)
        if plan == "none":
            raise ContractError(f"{location}: planned times need a plan that was committed before the run")
        return PlannedTimes(
            _arm(row["treatment"], columns, f"{location}.treatment"), _arm(row["baseline"], columns, f"{location}.baseline"),
            _condition(row["among"], columns, f"{location}.among"),
            _column(row, "stratum", columns, location), _column(row, "machine", columns, location), _limit(row, location),
        )
    raise ContractError(f"{location}.kind: {kind} is not a measure")


def _commit(value: Mapping[str, object], key: str, location: str) -> str:
    found = text(value, key, location)
    if not re.fullmatch(r"[0-9a-f]{40}", found):
        raise ContractError(f"{location}.{key}: a full commit is required")
    return found


def read_rows(path: Path) -> tuple[Row, ...]:
    lines = path.read_text(encoding="utf-8").splitlines()
    if len(lines) < 2:
        raise ContractError(f"{path.name}: a header and at least one unit are required")
    header = lines[0].split("\t")
    rows = [line.split("\t") for line in lines[1:]]
    if "id" not in header or len(set(header)) != len(header):
        raise ContractError(f"{path.name}: an `id` column and distinct names are required")
    if any(len(row) != len(header) for row in rows):
        raise ContractError(f"{path.name}: each row needs {len(header)} fields")
    found = tuple(dict(zip(header, row, strict=True)) for row in rows)
    if len({row["id"] for row in found}) != len(found):
        raise ContractError(f"{path.name}: two units have the same id")
    return found


def _units(row: Row) -> int:
    """A record that kept only totals has the number of units of each row in `count`."""
    return int(row["count"]) if "count" in row else 1


def read_experiment(directory: Path) -> Experiment:
    names = frozenset(path.name for path in directory.iterdir())
    if names != RECORD_FILES:
        raise EvidenceError(f"NOT_ONE_RECORD: {directory.name} must hold exactly {sorted(RECORD_FILES)}, and holds {sorted(names)}")
    rows = read_rows(directory / "observations.tsv")
    location = f"{directory.name}/experiment.json"
    root = closed_object(
        decode((directory / "experiment.json").read_text(encoding="utf-8"), location),
        frozenset({"question", "method", "limits", "run", "plan", "subjects", "inputs", "measures"}), location,
    )
    text(root, "question", location)
    text(root, "method", location)
    as_list(root["limits"], f"{location}.limits")
    for number, subject in enumerate(as_list(root["subjects"], f"{location}.subjects")):
        place = f"{location}.subjects[{number}]"
        _commit(closed_object(subject, frozenset({"repository", "revision"}), place), "revision", place)
    run = closed_object(root["run"], frozenset({"date", "kast", "commit", "harness"}), f"{location}.run")
    plan = text(root, "plan", location)
    if plan != "none":
        _commit(root, "plan", location)
    columns = frozenset(rows[0])
    inputs = as_object(root["inputs"], f"{location}.inputs")
    measures = as_object(root["measures"], f"{location}.measures")
    return Experiment(
        directory.name,
        Run(
            datetime.date.fromisoformat(text(run, "date", f"{location}.run")).isoformat(), text(run, "kast", f"{location}.run"),
            _commit(run, "commit", f"{location}.run"), _commit(run, "harness", f"{location}.run"),
        ),
        {path: text(inputs, path, f"{location}.inputs") for path in inputs},
        {name: _measure(value, columns, plan, f"{location}.measures.{name}") for name, value in measures.items()},
        rows,
    )


def read_experiments(root: Path) -> dict[str, Experiment]:
    present = [path for path in sorted(root.iterdir()) if path.name != "__pycache__"]
    unknown = [path.name for path in present if path.is_file() and path.name not in SOURCES]
    if unknown:
        raise EvidenceError(f"UNKNOWN_FILE: {', '.join(unknown)}; a record is a directory with {sorted(RECORD_FILES)}")
    found = {path.name: read_experiment(path) for path in present if path.is_dir()}
    if not found:
        raise EvidenceError("NO_RECORDS: this check read no experiment")
    return found


def read_claims(root: Path) -> tuple[Claim, ...]:
    claims: list[Claim] = []
    for id_, value in as_object(decode((root / "claims.json").read_text(encoding="utf-8"), "claims.json"), "claims.json").items():
        place = f"claims.json.{id_}"
        row = closed_object(value, frozenset({"statement", "supports"}), place)
        supports = as_object(row["supports"], f"{place}.supports")
        if not supports:
            raise ContractError(f"{place}.supports: at least one measure is required")
        claims.append(Claim(id_, text(row, "statement", place), tuple(Support(name, Expectation(want)) for name, want in supports.items())))
    if not claims:
        raise EvidenceError("NO_CLAIMS: claims.json holds no claim")
    return tuple(claims)


# Computing


def _count(rows: Sequence[Row], condition: Callable[[Row], bool]) -> int:
    return sum(_units(row) for row in rows if condition(row))


def _sample(experiment: Experiment, name: str, among: Condition) -> int:
    """The size of a sample that holds at least one unit. An empty sample has no share and no interval."""
    units = _count(experiment.rows, among.holds)
    if units == 0:
        raise EvidenceError(f"EMPTY_SAMPLE: no row of {experiment.id} is in the sample of {name}")
    return units


def _paired_share(rows: Sequence[Row], measure: PairedShare) -> PairedShareResult:
    chosen = [row for row in rows if measure.among.holds(row)]
    treatment, baseline = measure.treatment.holds, measure.baseline.holds
    gained = _count(chosen, lambda row: treatment(row) and not baseline(row))
    lost = _count(chosen, lambda row: baseline(row) and not treatment(row))
    pairs = _count(chosen, lambda _: True)
    match measure.role:
        case Planned(tail):
            test: Tested | NotTested = Tested(exact.mcnemar(gained, lost, tail))
        case Described():
            test = NotTested()
        case _:
            assert_never(measure.role)
    return PairedShareResult(
        pairs, _count(chosen, treatment), _count(chosen, baseline), gained, lost, exact.paired_difference(gained, lost, pairs), test
    )


def _paired_ratio(rows: Sequence[Row], measure: PairedRatio) -> PairedRatioResult:
    values = [(float(row[measure.treatment]), float(row[measure.baseline])) for row in rows]
    if not all(math.isfinite(value) and value > 0 for pair in values for value in pair):
        raise EvidenceError(f"NOT_A_RATIO: {measure.treatment} and {measure.baseline} must be more than zero in each row")
    ratios = [mine / base for mine, base in values]
    interval = exact.median_interval(ratios)
    match interval:
        case TooFew(count):
            raise EvidenceError(f"TOO_FEW_PAIRS: {count} pairs give no exact range of a median")
        case Interval():
            return PairedRatioResult(
                len(values), math.fsum(mine for mine, _ in values), math.fsum(base for _, base in values),
                sum(ratio < 1 for ratio in ratios), sum(ratio > 1 for ratio in ratios), exact.median(ratios), interval, measure.unit,
            )
        case _:
            assert_never(interval)


def _seconds(row: Row, column: str) -> float:
    value = float(row[column])
    if not math.isfinite(value) or value <= 0:
        raise EvidenceError(f"NOT_A_TIME: {column} of {row['id']} must be more than zero")
    return value


def _planned_times(experiment: Experiment, name: str, measure: PlannedTimes) -> PlannedTimesResult:
    _sample(experiment, name, measure.among)
    chosen = [row for row in experiment.rows if measure.among.holds(row)]
    both = [row["id"] for row in chosen if measure.treatment.rows.holds(row) and measure.baseline.rows.holds(row)]
    if both:
        raise EvidenceError(f"IN_BOTH_ARMS: {name} of {experiment.id} holds {both[0]} two times")

    def times(arm: Arm, stratum: str, machine: str) -> list[float]:
        return [
            _seconds(row, arm.seconds) for row in chosen
            if arm.rows.holds(row) and row[measure.stratum] == stratum and row[measure.machine] == machine
        ]

    machines = sorted({row[measure.machine] for row in chosen})
    groups = {
        stratum: [Group(times(measure.treatment, stratum, machine), times(measure.baseline, stratum, machine)) for machine in machines]
        for stratum in sorted({row[measure.stratum] for row in chosen})
    }
    sizes = {(sum(len(group.candidate) for group in found), sum(len(group.control) for group in found)) for found in groups.values()}
    if len(sizes) != 1 or 0 in next(iter(sizes)):
        raise EvidenceError(f"UNEQUAL_TRIALS: {name} of {experiment.id} needs the same number of trials in each {measure.stratum}")
    ratio = ratio_range([group for found in groups.values() for group in found])
    match ratio:
        case TooFewPairs(pairs):
            raise EvidenceError(f"TOO_FEW_PAIRS: {pairs} pairs on equal machines give no exact range of a ratio")
        case RatioRange():
            return PlannedTimesResult(next(iter(sizes))[0], judge_claim(groups, measure.limit), ratio)
        case _:
            assert_never(ratio)


def compute(experiment: Experiment) -> dict[str, Result]:
    """Every measure of one experiment. Its planned tests are one family, so Holm adjusts their p-values together."""
    found: dict[str, Result] = {}
    for name, measure in experiment.measures.items():
        match measure:
            case Share(hit, among):
                units = _sample(experiment, name, among)
                hits = _count(experiment.rows, lambda row, hit=hit, among=among: among.holds(row) and hit.holds(row))
                found[name] = ShareResult(hits, units, exact.clopper_pearson(hits, units))
            case PairedShare():
                _sample(experiment, name, measure.among)
                found[name] = _paired_share(experiment.rows, measure)
            case PairedRatio():
                found[name] = _paired_ratio(experiment.rows, measure)
            case PlannedTimes():
                found[name] = _planned_times(experiment, name, measure)
            case _:
                assert_never(measure)
    adjusted = exact.holm({
        name: result.test.p for name, result in found.items() if isinstance(result, PairedShareResult) and isinstance(result.test, Tested)
    })
    return {
        name: PairedShareResult(
            result.pairs, result.treatment, result.baseline, result.gained, result.lost, result.interval, Tested(adjusted[name])
        ) if isinstance(result, PairedShareResult) and name in adjusted else result
        for name, result in found.items()
    }


def _shows_gain(p: float, result: PairedShareResult) -> bool:
    return p < SIGNIFICANT and result.gained > result.lost and result.interval.low > 0


def holds(expected: Expectation, result: Result) -> bool:
    match expected, result:
        case Expectation.NO_UNIT, ShareResult():
            return result.hits == 0
        case Expectation.PLANNED_GAIN, PairedShareResult(test=Tested(p)):
            return _shows_gain(p, result)
        case Expectation.PLANNED_GAIN_NOT_SHOWN, PairedShareResult(test=Tested(p)):
            return not _shows_gain(p, result)
        case Expectation.PLANNED_FASTER, PlannedTimesResult():
            return not result.finding.objections and result.ratio.high < 1
        case Expectation.RATIO_BELOW_ONE, PairedRatioResult():
            return result.interval.high < 1
        case Expectation.RATIO_NOT_SETTLED, PairedRatioResult():
            return result.interval.low <= 1 <= result.interval.high
        case (
            Expectation.NO_UNIT
            | Expectation.PLANNED_GAIN
            | Expectation.PLANNED_GAIN_NOT_SHOWN
            | Expectation.PLANNED_FASTER
            | Expectation.RATIO_BELOW_ONE
            | Expectation.RATIO_NOT_SETTLED
        ), (
            ShareResult() | PairedShareResult() | PairedRatioResult() | PlannedTimesResult()
        ):
            raise EvidenceError(f"WRONG_SUPPORT: {expected.value} cannot rest on a {type(result).__name__} of this record")


# Text. A bound is rounded away from the estimate, so a printed range is never narrower than the computed one.


def _down(value: float) -> str:
    return f"{math.floor(value * 1000 + 1e-9) / 10:g}%"


def _up(value: float) -> str:
    return f"{math.ceil(value * 1000 - 1e-9) / 10:g}%"


def _whole_down(value: float) -> str:
    return str(math.floor(value * 100 + 1e-9))


def _whole_up(value: float) -> str:
    return str(math.ceil(value * 100 - 1e-9))


def _p(value: float) -> str:
    return "less than 0.001" if value < 0.001 else f"{math.ceil(value * 1000 - 1e-9) / 1000:.3f}"


def _amount(value: float, unit: Unit) -> str:
    match unit:
        case Unit.USD:
            return f"${value:.2f}"
        case Unit.SECONDS:
            return f"{value / 60:.0f}"
        case _:
            assert_never(unit)


def fields(result: Result) -> dict[str, str]:
    match result:
        case ShareResult():
            return {
                "hits": f"{result.hits:,}", "misses": f"{result.units - result.hits:,}", "units": f"{result.units:,}",
                "low": _down(result.interval.low), "high": _up(result.interval.high),
            }
        case PairedShareResult():
            shared = {
                "pairs": f"{result.pairs:,}", "treatment": f"{result.treatment:,}", "baseline": f"{result.baseline:,}",
                "gained": f"{result.gained:,}", "lost": f"{result.lost:,}",
                "difference": f"{100 * (result.treatment - result.baseline) / result.pairs:.0f}",
                "low": _whole_down(result.interval.low), "high": _whole_up(result.interval.high),
            }
            match result.test:
                case Tested(p):
                    return {**shared, "p": _p(p)}
                case NotTested():
                    return shared
                case _:
                    assert_never(result.test)
        case PairedRatioResult():
            return {
                "pairs": f"{result.pairs:,}", "treatment": _amount(result.treatment, result.unit), "baseline": _amount(result.baseline, result.unit),
                "below": f"{result.below:,}", "above": f"{result.above:,}", "median": f"{100 * result.median:.0f}%",
                "low": f"{_whole_down(result.interval.low)}%", "high": f"{_whole_up(result.interval.high)}%",
            }
        case PlannedTimesResult():
            medians = result.finding.medians.items()
            return {
                "trials": f"{result.trials:,}", "p": _p(float(result.finding.chance)), "ratio": f"{100 * result.ratio.middle:.0f}%",
                "low": f"{_whole_down(result.ratio.low)}%", "high": f"{_whole_up(result.ratio.high)}%",
                **{f"{stratum}.treatment": f"{low:.0f}" for stratum, (low, _) in medians},
                **{f"{stratum}.baseline": f"{high:.0f}" for stratum, (_, high) in medians},
            }
        case _:
            assert_never(result)


def values(experiments: Mapping[str, Experiment]) -> dict[str, str]:
    """Each value that a page can show, by its key."""
    found = {"method.level": f"{exact.LEVEL:.0%}"}
    for id_, experiment in experiments.items():
        day = datetime.date.fromisoformat(experiment.run.date)
        found |= {f"{id_}.run.kast": experiment.run.kast, f"{id_}.run.date": f"{day.day} {day:%B %Y}"}
        for name, result in compute(experiment).items():
            found |= {f"{id_}.{name}.{key}": value for key, value in fields(result).items()}
    return found


# Pages

_MARK = re.compile(r'(<span data-evidence="(?P<key>[^"]*)">)(?P<value>[^<]*)(</span>)')
_FRONT = re.compile(r"\A---\n.*?\n---\n", re.DOTALL)
_NOT_PROSE = re.compile(r"```.*?```|`[^`\n]*`|\]\([^)]*\)|<[^>]*>", re.DOTALL)


def pages(repository: Path) -> tuple[Path, ...]:
    return (repository / "README.md", *sorted((repository / "docs/public").glob("*.mdx")))


def fill(page: str, known: Mapping[str, str]) -> str:
    def value(match: re.Match[str]) -> str:
        if match["key"] not in known:
            raise EvidenceError(f"UNKNOWN_VALUE: {match['key']}")
        return f"{match[1]}{known[match['key']]}{match[4]}"

    return _MARK.sub(value, page)


def page_faults(name: str, page: str, known: Mapping[str, str]) -> list[str]:
    faults = [
        f"PAGE_DIFFERS: {name} shows {match['value']} for {match['key']}, and the record gives {known.get(match['key'], 'no such value')}"
        for match in _MARK.finditer(page) if known.get(match["key"]) != match["value"]
    ]
    marked = len(_MARK.findall(page))
    if marked != page.count("data-evidence"):
        faults.append(f"UNREAD_MARK: {name} has a data-evidence mark that this check cannot read")
    return faults


def unmarked_numbers(page: str) -> list[str]:
    """The numbers in the prose of the evidence page that no record gives."""
    prose = _NOT_PROSE.sub(" ", _MARK.sub(" ", _FRONT.sub("", page)))
    return re.findall(r"(?<![\w.])\d[\d.,]*%?", prose)


def faults(repository: Path, root: Path) -> list[str]:
    experiments, claims = read_experiments(root), read_claims(root)
    found: list[str] = []
    for experiment in experiments.values():
        for path, digest in experiment.inputs.items():
            source = repository / path
            if not source.is_file():
                found.append(f"INPUT_ABSENT: {experiment.id} used {path}")
            elif hashlib.sha256(source.read_bytes()).hexdigest() != digest:
                found.append(f"INPUT_CHANGED: {path} is not the file that {experiment.id} used; run the experiment again")
    results = {f"{id_}.{name}": result for id_, experiment in experiments.items() for name, result in compute(experiment).items()}
    used: set[str] = set()
    evidence_page = repository / "docs/public/evidence.mdx"
    evidence_text = evidence_page.read_text(encoding="utf-8")
    prose = " ".join(re.sub(r"[*_]", "", _FRONT.sub("", evidence_text)).split())
    for claim in claims:
        for support in claim.supports:
            if support.measure not in results:
                found.append(f"UNKNOWN_MEASURE: {claim.id} rests on {support.measure}")
                continue
            used.add(support.measure.split(".")[0])
            if not holds(support.expects, results[support.measure]):
                found.append(f"CLAIM_FAILS: {claim.id}: {support.measure} does not show {support.expects.value}")
        if claim.statement not in prose:
            found.append(f"CLAIM_NOT_STATED: docs/public/evidence.mdx does not hold the sentence of {claim.id}")
    found += [f"UNUSED_EXPERIMENT: no claim rests on {id_}, so delete it" for id_ in sorted(experiments.keys() - used)]
    known = values(experiments)
    for path in pages(repository):
        found += page_faults(str(path.relative_to(repository)), path.read_text(encoding="utf-8"), known)
    found += [f"UNMARKED_NUMBER: docs/public/evidence.mdx states {number} without a record" for number in unmarked_numbers(evidence_text)]
    kept = {root.name, *HARNESSES}
    found += [
        f"NOT_AN_EXPERIMENT: {path.name} writes no record; a spike belongs in the directory of its domain, see guidance/spikes.md"
        for path in sorted(root.parent.iterdir())
        if path.is_dir() and path.name not in kept and not path.name.startswith((".", "__"))
    ]
    others = [path for path in root.parent.rglob("*") if path.suffix in {".tsv", ".jsonl"} and not path.is_relative_to(root)]
    found += [f"RESULT_OUTSIDE_EVIDENCE: {path.relative_to(root.parent)}" for path in sorted(others)]
    return found


# Commands


def accept(root: Path, id_: str, observations: Path, run: Run, plan: str, repository: Path) -> None:
    """Replace the run and the observations of one record. Its question, measures and limits stay."""
    path = root / id_ / "experiment.json"
    if not path.is_file():
        raise EvidenceError(f"UNKNOWN_EXPERIMENT: {id_}; write its experiment.json first")
    rows = observations.read_text(encoding="utf-8")
    document = dict(as_object(decode(path.read_text(encoding="utf-8"), id_), id_))
    old = as_object(field(document, "run", id_), id_)
    if run.date < text(old, "date", id_):
        raise EvidenceError(f"OLDER_RUN: the kept record is from {text(old, 'date', id_)}")
    document["run"] = {"date": run.date, "kast": run.kast, "commit": run.commit, "harness": run.harness}
    document["plan"] = plan
    document["inputs"] = {
        name: hashlib.sha256((repository / name).read_bytes()).hexdigest() for name in as_object(field(document, "inputs", id_), id_)
    }
    was = values({id_: read_experiment(root / id_)})
    # Compute the new record in a copy. A failure of any kind then leaves the kept one as it is.
    with tempfile.TemporaryDirectory() as directory:
        staged = Path(directory) / id_
        staged.mkdir()
        (staged / path.name).write_text(json.dumps(document, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        (staged / "observations.tsv").write_text(rows, encoding="utf-8")
        now = values({id_: read_experiment(staged)})
        for name in RECORD_FILES:
            shutil.copyfile(staged / name, root / id_ / name)
    for key in sorted(was.keys() | now.keys()):
        if was.get(key) != now.get(key):
            print(f"{key}: {was.get(key, 'absent')} -> {now.get(key, 'absent')}")


def require_planned(found: Collection[str], planned: Collection[str]) -> None:
    """A record holds each planned unit and no other one. An interrupted run is another sample, so it has no record."""
    absent, extra = sorted(set(planned) - set(found)), sorted(set(found) - set(planned))
    if absent or extra:
        raise EvidenceError(f"NOT_THE_PLANNED_SAMPLE: {len(absent)} absent {absent[:3]}, {len(extra)} unplanned {extra[:3]}")


def tsv(header: Sequence[str], rows: Sequence[Sequence[object]]) -> str:
    """One observations.tsv, for the harness that made the run."""
    out = io.StringIO()
    writer = csv.writer(out, delimiter="\t", lineterminator="\n", quoting=csv.QUOTE_NONE)
    writer.writerow(header)
    writer.writerows(rows)
    return out.getvalue()


def main(arguments: Sequence[str]) -> int:
    parser = argparse.ArgumentParser(prog="mise run evidence", description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("report", "check", "write"):
        commands.add_parser(name)
    replace = commands.add_parser("accept")
    replace.add_argument("id")
    replace.add_argument("--observations", type=Path, required=True)
    for name in ("date", "kast", "commit", "harness", "plan"):
        replace.add_argument(f"--{name}", required=True)
    options = parser.parse_args(arguments)
    if options.command == "accept":
        run = Run(options.date, options.kast, options.commit, options.harness)
        accept(HERE, options.id, options.observations, run, options.plan, REPOSITORY)
        return 0
    if options.command == "report":
        experiments = read_experiments(HERE)
        for key, value in values(experiments).items():
            print(f"{key:<44}{value}")
        results = {f"{id_}.{name}": result for id_, item in experiments.items() for name, result in compute(item).items()}
        for claim in read_claims(HERE):
            held = all(holds(support.expects, results[support.measure]) for support in claim.supports)
            print(f"{'HOLDS' if held else 'FAILS'}  {claim.id}: {claim.statement}")
        return 0
    if options.command == "write":
        known = values(read_experiments(HERE))
        for path in pages(REPOSITORY):
            path.write_text(fill(path.read_text(encoding="utf-8"), known), encoding="utf-8")
    found = faults(REPOSITORY, HERE)
    print("\n".join(found) if found else f"evidence: {len(read_experiments(HERE))} experiments, {len(read_claims(HERE))} claims, no fault")
    return 1 if found else 0


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1:]))
    except (ContractError, EvidenceError) as error:
        sys.exit(str(error))
