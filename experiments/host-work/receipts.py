"""Read the Host's `kast_semantic_read` receipts and add them up into counted work.

The Host writes one receipt for each admitted read. docs/hosted-read-configuration.md describes the fields.
"""

from __future__ import annotations

from collections import Counter
from collections.abc import Iterable, Mapping
from dataclasses import dataclass

from decoding import ContractError, as_list, as_object, decode, field, natural, text

RECEIPT_MARKER = "kast_semantic_read "
RECEIPT_VERSION = 17


@dataclass(frozen=True, slots=True)
class OperationCount:
    """How often one native operation ran, and the time in it without the operations that it called."""

    entered: int
    own_nanos: int


@dataclass(frozen=True, slots=True)
class NativeCall:
    call: str
    # The operation that made this call; an empty tuple when the read itself made it.
    parent: tuple[()] | tuple[str]
    entered: int
    duration_nanos: int


@dataclass(frozen=True, slots=True)
class Receipt:
    pid: int
    read_id: str
    duration_nanos: int
    # Every operation that this Host build counts. An operation outside it is unmeasured, and never zero.
    vocabulary: frozenset[str]
    calls: tuple[NativeCall, ...]
    counters: Mapping[str, int]


@dataclass(frozen=True, slots=True)
class Work:
    reads: int
    read_nanos: int
    vocabulary: frozenset[str]
    operations: Mapping[str, OperationCount]
    counters: Mapping[str, int]


def _native_call(value: object, location: str) -> NativeCall:
    row = as_object(value, location)
    call = text(row, "call", location)
    qualification = text(row, "qualification", location)
    if qualification != "EXACT":
        raise ContractError(f"{location}: the count of {call} is {qualification}; a measurement needs EXACT counts")
    parent = as_object(field(row, "parent", location), f"{location}.parent")
    kind = text(parent, "type", f"{location}.parent")
    owner: tuple[()] | tuple[str] = () if kind == "root" else (text(parent, "call", f"{location}.parent"),)
    return NativeCall(call, owner, natural(row, "entered", location), natural(row, "durationNanos", location))


def parse_receipt(line: str) -> Receipt:
    body = line[line.index(RECEIPT_MARKER) + len(RECEIPT_MARKER):]
    root = as_object(decode(body, "receipt"), "receipt")
    version = natural(root, "schemaVersion", "receipt")
    if version != RECEIPT_VERSION:
        raise ContractError(f"receipt.schemaVersion: {version} was found and {RECEIPT_VERSION} is supported; update receipts.py")
    counters: Counter[str] = Counter()
    for index, value in enumerate(as_list(field(root, "counters", "receipt"), "receipt.counters")):
        location = f"receipt.counters[{index}]"
        row = as_object(value, location)
        counters[text(row, "counter", location)] += natural(row, "count", location)
    names = as_list(field(root, "nativeCallVocabulary", "receipt"), "receipt.nativeCallVocabulary")
    return Receipt(
        pid=natural(root, "pid", "receipt"),
        read_id=text(root, "readId", "receipt"),
        duration_nanos=natural(root, "durationNanos", "receipt"),
        vocabulary=frozenset(str(name) for name in names),
        calls=tuple(
            _native_call(row, f"receipt.nativeCalls[{index}]")
            for index, row in enumerate(as_list(field(root, "nativeCalls", "receipt"), "receipt.nativeCalls"))
        ),
        counters=dict(counters),
    )


def receipt_lines(lines: Iterable[str]) -> Iterable[str]:
    return (line for line in lines if RECEIPT_MARKER in line)


def total_work(receipts: Iterable[Receipt]) -> Work:
    """Add receipts of one Host build. The order of the reads has no effect."""
    rows = tuple(receipts)
    if not rows:
        raise ContractError("receipts: the command left no receipt, so its work is unknown")
    vocabulary = rows[0].vocabulary
    if any(row.vocabulary != vocabulary for row in rows):
        raise ContractError("receipts: two Host builds wrote them")
    entered: Counter[str] = Counter()
    own: Counter[str] = Counter()
    counters: Counter[str] = Counter()
    for receipt in rows:
        counters.update(receipt.counters)
        for call in receipt.calls:
            entered[call.call] += call.entered
            own[call.call] += call.duration_nanos
            for parent in call.parent:
                own[parent] -= call.duration_nanos
    return Work(
        reads=len(rows),
        read_nanos=sum(row.duration_nanos for row in rows),
        vocabulary=vocabulary,
        # Parallel children can take more time together than the operation that waits for them.
        operations={call: OperationCount(entered[call], max(0, own[call])) for call in sorted(entered) if entered[call]},
        counters={name: count for name, count in sorted(counters.items()) if count},
    )
