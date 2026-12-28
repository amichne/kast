"""Rulers, records of measurements, and the comparison of two records.

A record keeps the counts themselves. Steps come from scale.json when a record is read, so a new scale prices the old
records again and the series stays comparable.
"""

from __future__ import annotations

import hashlib
import json
from collections.abc import Mapping
from dataclasses import dataclass
from enum import Enum, unique
from pathlib import Path
from typing import assert_never

from decoding import ContractError, as_list, as_object, closed_object, decode, field, natural, positive, text
from receipts import OperationCount, Work
from scale import Scale, read_work

RECORD_VERSION = 1
# Two runs of one build gave counts that differ by less than this, except where parallel reads race.
RESOLUTION_PERCENT = 1


@dataclass(frozen=True, slots=True)
class Ruler:
    """One fixed piece of work: a commit, an edit on top of it, and a command."""

    id: str
    commit: str
    history: int
    patch: str
    arguments: tuple[str, ...]
    purpose: str

    @property
    def digest(self) -> str:
        body = json.dumps([self.commit, self.patch, list(self.arguments)])
        return "sha256:" + hashlib.sha256(body.encode()).hexdigest()

    @property
    def workspace_name(self) -> str:
        return f"{self.commit[:12]}-{hashlib.sha256(self.patch.encode()).hexdigest()[:8]}"


@unique
class SourceState(Enum):
    PUBLISHED = "PUBLISHED"
    CHECKOUT = "CHECKOUT"
    UNCOMMITTED = "UNCOMMITTED"


@dataclass(frozen=True, slots=True)
class Source:
    """The code that ran in the Host. The two trees stay equal through a rebase or a squash that keeps the code."""

    state: SourceState
    commit: str
    kotlin_tree: str
    gradle_tree: str
    installed_version: str

    @property
    def trees(self) -> tuple[str, str]:
        return (self.kotlin_tree, self.gradle_tree)


@dataclass(frozen=True, slots=True)
class Machine:
    system: str
    architecture: str
    processor: str
    cores: int


@dataclass(frozen=True, slots=True)
class Pass:
    """One run of the ruler."""

    wall_millis: int
    work: Work


@unique
class Phase(Enum):
    """A Host keeps results between commands, so the first and the second command do different work."""

    FIRST = "first"
    REPEAT = "repeat"


@dataclass(frozen=True, slots=True)
class Record:
    ruler: str
    ruler_digest: str
    measured_at: str
    source: Source
    machine: Machine
    answer_digest: str
    # The first command after a Host start, and the same command again on that Host.
    first: Pass
    repeat: Pass

    @property
    def vocabulary(self) -> frozenset[str]:
        return self.first.work.vocabulary

    def run_of(self, phase: Phase) -> Pass:
        match phase:
            case Phase.FIRST:
                return self.first
            case Phase.REPEAT:
                return self.repeat
            case _:
                assert_never(phase)

    @property
    def file_name(self) -> str:
        return f"{self.measured_at[:19].replace(':', '')}Z-{self.source.commit[:12]}.json"


def load_rulers(path: Path) -> Mapping[str, Ruler]:
    root = closed_object(decode(path.read_text(), path.name), frozenset({"schemaVersion", "rulers"}), path.name)
    rulers: dict[str, Ruler] = {}
    keys = frozenset({"id", "commit", "history", "patch", "arguments", "purpose"})
    for index, value in enumerate(as_list(field(root, "rulers", path.name), path.name)):
        location = f"{path.name}.rulers[{index}]"
        row = closed_object(value, keys, location)
        ruler = Ruler(
            id=text(row, "id", location),
            commit=text(row, "commit", location),
            history=positive(row, "history", location),
            patch=(path.parent / text(row, "patch", location)).read_text(),
            arguments=tuple(str(item) for item in as_list(field(row, "arguments", location), location)),
            purpose=text(row, "purpose", location),
        )
        if ruler.id in rulers:
            raise ContractError(f"{location}: the ruler {ruler.id} is declared two times")
        rulers[ruler.id] = ruler
    return rulers


def _encode_pass(run: Pass) -> dict[str, object]:
    return {
        "wallMillis": run.wall_millis,
        "reads": run.work.reads,
        "readNanos": run.work.read_nanos,
        "operations": [
            {"operation": name, "entered": count.entered, "ownNanos": count.own_nanos}
            for name, count in sorted(run.work.operations.items())
        ],
        "counters": dict(sorted(run.work.counters.items())),
    }


def encode_record(record: Record) -> str:
    document = {
        "schemaVersion": RECORD_VERSION,
        "ruler": record.ruler,
        "rulerDigest": record.ruler_digest,
        "measuredAt": record.measured_at,
        "source": {
            "state": record.source.state.value,
            "commit": record.source.commit,
            "kotlinTree": record.source.kotlin_tree,
            "gradleTree": record.source.gradle_tree,
            "installedVersion": record.source.installed_version,
        },
        "machine": {
            "system": record.machine.system,
            "architecture": record.machine.architecture,
            "processor": record.machine.processor,
            "cores": record.machine.cores,
        },
        "answerDigest": record.answer_digest,
        "vocabulary": sorted(record.vocabulary),
        "first": _encode_pass(record.first),
        "repeat": _encode_pass(record.repeat),
    }
    return json.dumps(document, indent=1) + "\n"


def _decode_pass(value: object, vocabulary: frozenset[str], location: str) -> Pass:
    row = closed_object(value, frozenset({"wallMillis", "reads", "readNanos", "operations", "counters"}), location)
    operations: dict[str, OperationCount] = {}
    for index, item in enumerate(as_list(row["operations"], f"{location}.operations")):
        at = f"{location}.operations[{index}]"
        count = closed_object(item, frozenset({"operation", "entered", "ownNanos"}), at)
        name = text(count, "operation", at)
        if name not in vocabulary:
            raise ContractError(f"{at}: {name} is not in the vocabulary of the record")
        operations[name] = OperationCount(positive(count, "entered", at), natural(count, "ownNanos", at))
    counters = as_object(row["counters"], f"{location}.counters")
    return Pass(
        wall_millis=positive(row, "wallMillis", location),
        work=Work(
            reads=positive(row, "reads", location),
            read_nanos=positive(row, "readNanos", location),
            vocabulary=vocabulary,
            operations=operations,
            counters={name: natural(counters, name, f"{location}.counters") for name in counters},
        ),
    )


def decode_record(body: str, location: str) -> Record:
    keys = frozenset(
        {"schemaVersion", "ruler", "rulerDigest", "measuredAt", "source", "machine", "answerDigest", "vocabulary", "first", "repeat"}
    )
    root = closed_object(decode(body, location), keys, location)
    if natural(root, "schemaVersion", location) != RECORD_VERSION:
        raise ContractError(f"{location}.schemaVersion: {RECORD_VERSION} is supported")
    source_keys = frozenset({"state", "commit", "kotlinTree", "gradleTree", "installedVersion"})
    source = closed_object(root["source"], source_keys, f"{location}.source")
    machine = closed_object(root["machine"], frozenset({"system", "architecture", "processor", "cores"}), f"{location}.machine")
    state = text(source, "state", f"{location}.source")
    if state not in SourceState.__members__:
        raise ContractError(f"{location}.source.state: {state} is not one of {sorted(SourceState.__members__)}")
    vocabulary = frozenset(str(name) for name in as_list(root["vocabulary"], f"{location}.vocabulary"))
    return Record(
        ruler=text(root, "ruler", location),
        ruler_digest=text(root, "rulerDigest", location),
        measured_at=text(root, "measuredAt", location),
        source=Source(
            state=SourceState[state],
            commit=text(source, "commit", location),
            kotlin_tree=text(source, "kotlinTree", location),
            gradle_tree=text(source, "gradleTree", location),
            installed_version=text(source, "installedVersion", location),
        ),
        machine=Machine(
            system=text(machine, "system", location),
            architecture=text(machine, "architecture", location),
            processor=text(machine, "processor", location),
            cores=positive(machine, "cores", location),
        ),
        answer_digest=text(root, "answerDigest", location),
        first=_decode_pass(root["first"], vocabulary, f"{location}.first"),
        repeat=_decode_pass(root["repeat"], vocabulary, f"{location}.repeat"),
    )


def load_records(directory: Path) -> tuple[Record, ...]:
    """The records of one ruler, oldest first."""
    found = (decode_record(path.read_text(), path.name) for path in sorted(directory.glob("*.json")))
    return tuple(sorted(found, key=lambda record: record.measured_at))


@unique
class Direction(Enum):
    LESS = "LESS"
    SAME = "SAME"
    MORE = "MORE"


@dataclass(frozen=True, slots=True)
class OperationChange:
    operation: str
    before: int
    after: int
    # The price times the change of the count.
    steps: int


@dataclass(frozen=True, slots=True)
class Times:
    """Clock times. They exist only for two records of the same kind of machine."""

    before_wall_millis: int
    after_wall_millis: int
    before_uncounted_millis: int
    after_uncounted_millis: int


@dataclass(frozen=True, slots=True)
class PassComparison:
    phase: Phase
    direction: Direction
    before_steps: int
    after_steps: int
    changes: tuple[OperationChange, ...]
    times: tuple[()] | tuple[Times]


@dataclass(frozen=True, slots=True)
class Comparison:
    same_answer: bool
    # Priced operations that only one of the two builds can count. The step totals leave them out.
    unmeasured: tuple[str, ...]
    passes: tuple[PassComparison, ...]


@dataclass(frozen=True, slots=True)
class DifferentRulers:
    before: str
    after: str


def direction(before: int, after: int, resolution_percent: int = RESOLUTION_PERCENT) -> Direction:
    if after * 100 < before * (100 - resolution_percent):
        return Direction.LESS
    if after * 100 > before * (100 + resolution_percent):
        return Direction.MORE
    return Direction.SAME


def _entered(run: Pass, operation: str) -> int:
    return run.work.operations[operation].entered if operation in run.work.operations else 0


def _compare_pass(scale: Scale, phase: Phase, before: Record, after: Record) -> PassComparison:
    common = before.vocabulary & after.vocabulary
    old, new = before.run_of(phase), after.run_of(phase)
    old_reading, new_reading = read_work(scale, old.work, common), read_work(scale, new.work, common)
    changes = [
        OperationChange(name, _entered(old, name), _entered(new, name), price * (_entered(new, name) - _entered(old, name)))
        for name, price in scale.prices.items()
        if name in common and direction(_entered(old, name), _entered(new, name)) is not Direction.SAME
    ]
    times: tuple[()] | tuple[Times] = ()
    if before.machine == after.machine:
        million = 1_000_000
        times = (
            Times(old.wall_millis, new.wall_millis, old_reading.uncounted_nanos // million, new_reading.uncounted_nanos // million),
        )
    return PassComparison(
        phase=phase,
        direction=direction(old_reading.steps, new_reading.steps),
        before_steps=old_reading.steps,
        after_steps=new_reading.steps,
        changes=tuple(sorted(changes, key=lambda change: -abs(change.steps))),
        times=times,
    )


def compare(scale: Scale, before: Record, after: Record) -> Comparison | DifferentRulers:
    if before.ruler_digest != after.ruler_digest:
        return DifferentRulers(before.ruler, after.ruler)
    return Comparison(
        same_answer=before.answer_digest == after.answer_digest,
        unmeasured=tuple(sorted((before.vocabulary ^ after.vocabulary) & scale.prices.keys())),
        passes=tuple(_compare_pass(scale, phase, before, after) for phase in Phase),
    )
