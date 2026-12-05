"""List the native library names that selected donor classes look up by constant.

The scan reads class files only. It records the first argument of each library lookup call
when that argument is a string constant in the same method, and counts the calls whose name
is computed at run time. It does not prove which lookups run on a platform.
"""

from __future__ import annotations

import struct
import zipfile
from collections.abc import Iterable
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path


class LookupApi(StrEnum):
    SYMBOL_LOOKUP = "java/lang/foreign/SymbolLookup.libraryLookup"
    SYSTEM = "java/lang/System.loadLibrary"
    RUNTIME = "java/lang/Runtime.loadLibrary"
    JNA_LOAD = "com/sun/jna/Native.load"
    JNA_LOAD_LIBRARY = "com/sun/jna/Native.loadLibrary"
    JNA_LIBRARY = "com/sun/jna/NativeLibrary.getInstance"


class ScanFailure(StrEnum):
    MALFORMED_CLASS = "MALFORMED_CLASS"
    MALFORMED_ARCHIVE = "MALFORMED_ARCHIVE"


@dataclass(frozen=True, slots=True)
class ScanRejected:
    failure: ScanFailure
    subject: str


@dataclass(frozen=True, slots=True)
class NativeLookup:
    name: str
    api: LookupApi
    archive: str
    owner: str


@dataclass(frozen=True, slots=True)
class NativeLookupScan:
    lookups: tuple[NativeLookup, ...]
    # Lookup calls whose library name is not a constant in the calling method.
    computed: int

    @property
    def names(self) -> frozenset[str]:
        return frozenset(lookup.name for lookup in self.lookups)


@dataclass(frozen=True, slots=True)
class _ClassLookups:
    owner: str
    constants: tuple[tuple[LookupApi, str], ...]
    computed: int


_APIS = {api.value: api for api in LookupApi}
# Cheap byte filter: a class that names none of these cannot call a lookup method.
_MARKERS = (b"loadLibrary", b"libraryLookup", b"com/sun/jna/Native")
_STRING_ARGUMENT = "Ljava/lang/String;"
# Fixed (popped, pushed) operand slots; long and double values take two slots.
_EFFECTS: dict[int, tuple[int, int]] = {
    0: (0, 0),
    1: (0, 1),
    **dict.fromkeys(range(2, 9), (0, 1)),
    9: (0, 2),
    10: (0, 2),
    **dict.fromkeys(range(11, 14), (0, 1)),
    14: (0, 2),
    15: (0, 2),
    16: (0, 1),
    17: (0, 1),
    20: (0, 2),
    21: (0, 1),
    22: (0, 2),
    23: (0, 1),
    24: (0, 2),
    25: (0, 1),
    **dict.fromkeys(range(26, 30), (0, 1)),
    **dict.fromkeys(range(30, 34), (0, 2)),
    **dict.fromkeys(range(34, 38), (0, 1)),
    **dict.fromkeys(range(38, 42), (0, 2)),
    **dict.fromkeys(range(42, 46), (0, 1)),
    46: (2, 1),
    47: (2, 2),
    48: (2, 1),
    49: (2, 2),
    **dict.fromkeys(range(50, 54), (2, 1)),
    54: (1, 0),
    55: (2, 0),
    56: (1, 0),
    57: (2, 0),
    58: (1, 0),
    **dict.fromkeys(range(59, 63), (1, 0)),
    **dict.fromkeys(range(63, 67), (2, 0)),
    **dict.fromkeys(range(67, 71), (1, 0)),
    **dict.fromkeys(range(71, 75), (2, 0)),
    **dict.fromkeys(range(75, 79), (1, 0)),
    79: (3, 0),
    80: (4, 0),
    81: (3, 0),
    82: (4, 0),
    **dict.fromkeys(range(83, 87), (3, 0)),
    87: (1, 0),
    88: (2, 0),
    **{opcode: (4, 2) if opcode % 2 else (2, 1) for opcode in range(96, 116)},
    116: (1, 1),
    117: (2, 2),
    118: (1, 1),
    119: (2, 2),
    120: (2, 1),
    121: (3, 2),
    122: (2, 1),
    123: (3, 2),
    124: (2, 1),
    125: (3, 2),
    126: (2, 1),
    127: (4, 2),
    128: (2, 1),
    129: (4, 2),
    130: (2, 1),
    131: (4, 2),
    132: (0, 0),
    133: (1, 2),
    134: (1, 1),
    135: (1, 2),
    136: (2, 1),
    137: (2, 1),
    138: (2, 2),
    139: (1, 1),
    140: (1, 2),
    141: (1, 2),
    142: (2, 1),
    143: (2, 2),
    144: (2, 1),
    **dict.fromkeys(range(145, 148), (1, 1)),
    148: (4, 1),
    149: (2, 1),
    150: (2, 1),
    151: (4, 1),
    152: (4, 1),
    **dict.fromkeys(range(153, 159), (1, 0)),
    **dict.fromkeys(range(159, 167), (2, 0)),
    167: (0, 0),
    168: (0, 1),
    169: (0, 0),
    170: (1, 0),
    171: (1, 0),
    172: (1, 0),
    173: (2, 0),
    174: (1, 0),
    175: (2, 0),
    176: (1, 0),
    177: (0, 0),
    187: (0, 1),
    188: (1, 1),
    189: (1, 1),
    190: (1, 1),
    191: (1, 0),
    193: (1, 1),
    194: (1, 0),
    195: (1, 0),
    198: (1, 0),
    199: (1, 0),
    200: (0, 0),
    201: (0, 1),
}
_LENGTHS = {
    **dict.fromkeys((16, 18, 21, 22, 23, 24, 25, 54, 55, 56, 57, 58, 169, 188), 2),
    **dict.fromkeys((17, 19, 20, 132, *range(153, 169), 178, 179, 180, 181), 3),
    **dict.fromkeys((182, 183, 184, 187, 189, 192, 193, 198, 199), 3),
    **dict.fromkeys((185, 186, 200, 201), 5),
    197: 4,
}
# Local variable instructions that `wide` may prefix.
_WIDENED = frozenset({*range(21, 26), *range(54, 59), 132, 169})
# After these the next instruction is reached only by a branch.
_TERMINAL = frozenset({167, 169, 170, 171, *range(172, 178), 191, 200})


class _Malformed(Exception):
    pass


def _slots(descriptor: str) -> tuple[list[int], int]:
    """Return each parameter's slot width and the return value's width."""
    if not descriptor.startswith("("):
        raise _Malformed
    widths: list[int] = []
    index = 1
    while descriptor[index] != ")":
        start = index
        while descriptor[index] == "[":
            index += 1
        if descriptor[index] == "L":
            index = descriptor.index(";", index)
        widths.append(2 if descriptor[start] in "JD" else 1)
        index += 1
    result = descriptor[index + 1 :]
    return widths, 0 if result == "V" else 2 if result in ("J", "D") else 1


def _field_width(descriptor: str) -> int:
    return 2 if descriptor in ("J", "D") else 1


class _ClassFile:
    def __init__(self, data: bytes) -> None:
        self.data = data
        self.position = 0
        self.utf8: dict[int, bytes] = {}
        self.strings: dict[int, int] = {}
        self.classes: dict[int, int] = {}
        self.wide: set[int] = set()
        self.references: dict[int, tuple[int, int]] = {}
        self.name_types: dict[int, tuple[int, int]] = {}
        self.dynamic: dict[int, int] = {}

    def u1(self) -> int:
        value = self.data[self.position]
        self.position += 1
        return value

    def u2(self) -> int:
        (value,) = struct.unpack_from(">H", self.data, self.position)
        self.position += 2
        return value

    def u4(self) -> int:
        (value,) = struct.unpack_from(">I", self.data, self.position)
        self.position += 4
        return value

    def text(self, index: int) -> str:
        value = self.utf8.get(index)
        if value is None:
            raise _Malformed
        # Class files use modified UTF-8: NUL is C0 80 and supplementary characters are
        # surrogate pairs.
        return value.replace(b"\xc0\x80", b"\x00").decode("utf-8", "surrogatepass")

    def constants(self) -> None:
        if self.u4() != 0xCAFEBABE:
            raise _Malformed
        self.position += 4
        count = self.u2()
        index = 1
        while index < count:
            tag = self.u1()
            if tag == 1:
                length = self.u2()
                self.utf8[index] = self.data[self.position : self.position + length]
                self.position += length
            elif tag in (3, 4):
                self.position += 4
            elif tag in (5, 6):
                self.position += 8
                self.wide.add(index)
                index += 1
            elif tag == 7:
                self.classes[index] = self.u2()
            elif tag == 8:
                self.strings[index] = self.u2()
            elif tag in (9, 10, 11):
                self.references[index] = (self.u2(), self.u2())
            elif tag == 12:
                self.name_types[index] = (self.u2(), self.u2())
            elif tag in (16, 19, 20):
                self.position += 2
            elif tag == 15:
                self.position += 3
            elif tag in (17, 18):
                self.position += 2
                self.dynamic[index] = self.u2()
            else:
                raise _Malformed
            index += 1

    def member(self, index: int) -> tuple[str, str, str]:
        owner, name_type = self.references[index]
        name, descriptor = self.name_types[name_type]
        return self.text(self.classes[owner]), self.text(name), self.text(descriptor)

    def skip_members(self) -> None:
        for _ in range(self.u2()):
            self.position += 6
            for _ in range(self.u2()):
                self.position += 2
                length = self.u4()
                self.position += length

    def lookups(self) -> _ClassLookups:
        self.constants()
        self.position += 2
        owner = self.text(self.classes[self.u2()])
        self.position += 2
        interfaces = self.u2()
        self.position += 2 * interfaces
        self.skip_members()
        constants: list[tuple[LookupApi, str]] = []
        computed = 0
        for _ in range(self.u2()):
            self.position += 6
            for _ in range(self.u2()):
                name = self.text(self.u2())
                length = self.u4()
                end = self.position + length
                if end > len(self.data):
                    raise _Malformed
                if name == "Code":
                    found, unknown = self.code(end)
                    constants.extend(found)
                    computed += unknown
                self.position = end
        return _ClassLookups(owner, tuple(constants), computed)

    def code(self, end: int) -> tuple[list[tuple[LookupApi, str]], int]:
        self.position += 4
        length = self.u4()
        start = self.position
        stop = start + length
        self.position = stop
        handlers: set[int] = set()
        for _ in range(self.u2()):
            self.position += 4
            handlers.add(self.u2())
            self.position += 2
        if self.position > end:
            raise _Malformed
        return self.instructions(start, stop, handlers)

    def instructions(
        self, start: int, stop: int, handlers: set[int]
    ) -> tuple[list[tuple[LookupApi, str]], int]:
        data = self.data
        stack: list[str | None] = []
        found: list[tuple[LookupApi, str]] = []
        computed = 0
        pc = start
        while pc < stop:
            offset = pc - start
            if offset in handlers:
                stack = [None]
            opcode = data[pc]
            width = _LENGTHS.get(opcode, 1)
            if opcode in (18, 19, 20):
                index = data[pc + 1] if opcode == 18 else struct.unpack_from(">H", data, pc + 1)[0]
                if index in self.strings:
                    stack.append(self.text(self.strings[index]))
                elif opcode == 20 or index in self.wide:
                    stack.extend((None, None))
                elif index in self.dynamic:
                    _, descriptor = self.name_types[self.dynamic[index]]
                    stack.extend([None] * _field_width(self.text(descriptor)))
                else:
                    stack.append(None)
            elif 89 <= opcode <= 95:
                stack = _shuffle(opcode, stack)
            elif opcode in (178, 179, 180, 181):
                _, _, descriptor = self.member(struct.unpack_from(">H", data, pc + 1)[0])
                field = _field_width(descriptor)
                popped, pushed = {
                    178: (0, field),
                    179: (field, 0),
                    180: (1, field),
                    181: (1 + field, 0),
                }[opcode]
                stack = _apply(stack, popped, pushed)
            elif 182 <= opcode <= 186:
                index = struct.unpack_from(">H", data, pc + 1)[0]
                if opcode == 186:
                    _, descriptor = self.name_types[self.dynamic[index]]
                    owner, name = "", ""
                    descriptor_text = self.text(descriptor)
                else:
                    owner, name, descriptor_text = self.member(index)
                parameters, result = _slots(descriptor_text)
                popped = sum(parameters) + (0 if opcode in (184, 186) else 1)
                api = _APIS.get(_unrelocated(owner) + "." + name)
                if api is not None and descriptor_text.startswith("(" + _STRING_ARGUMENT):
                    depth = sum(parameters)
                    value = stack[-depth] if depth <= len(stack) else None
                    if value is None:
                        computed += 1
                    else:
                        found.append((api, value))
                stack = _apply(stack, popped, result)
            elif opcode == 192:
                pass
            elif opcode == 196:
                inner = data[pc + 1]
                width = 6 if inner == 132 else 4
                if inner not in _WIDENED:
                    raise _Malformed
                popped, pushed = _EFFECTS[inner]
                stack = _apply(stack, popped, pushed)
            elif opcode == 197:
                stack = _apply(stack, data[pc + 3], 1)
            elif opcode in (170, 171):
                padding = (4 - (offset + 1) % 4) % 4
                base = pc + 1 + padding
                if opcode == 170:
                    low, high = struct.unpack_from(">ii", data, base + 4)
                    width = 1 + padding + 12 + 4 * (high - low + 1)
                else:
                    (pairs,) = struct.unpack_from(">i", data, base + 4)
                    width = 1 + padding + 8 + 8 * pairs
                stack = _apply(stack, 1, 0)
            elif opcode in _EFFECTS:
                popped, pushed = _EFFECTS[opcode]
                stack = _apply(stack, popped, pushed)
            else:
                raise _Malformed
            if opcode in _TERMINAL:
                stack = []
            pc += width
        if pc != stop:
            raise _Malformed
        return found, computed


def _unrelocated(owner: str) -> str:
    """Shaded JNA copies keep the package below a prefix, such as Gradle's impldep."""
    _, separator, package = owner.partition("/com/sun/jna/")
    return "com/sun/jna/" + package if separator else owner


def _apply(stack: list[str | None], popped: int, pushed: int) -> list[str | None]:
    kept = stack[: max(0, len(stack) - popped)]
    kept.extend([None] * pushed)
    return kept


def _shuffle(opcode: int, stack: list[str | None]) -> list[str | None]:
    """dup and swap forms move whole slots, so a constant keeps its identity."""
    depth = {89: 1, 90: 2, 91: 3, 92: 2, 93: 3, 94: 4, 95: 2}[opcode]
    padded = [None] * max(0, depth - len(stack)) + stack
    head, top = padded[: len(padded) - depth], padded[len(padded) - depth :]
    match opcode:
        case 89:
            moved = top + top
        case 90:
            moved = [top[1], top[0], top[1]]
        case 91:
            moved = [top[2], top[0], top[1], top[2]]
        case 92:
            moved = top + top
        case 93:
            moved = [top[1], top[2], top[0], top[1], top[2]]
        case 94:
            moved = [top[2], top[3], top[0], top[1], top[2], top[3]]
        case _:
            moved = [top[1], top[0]]
    return head + moved


def class_lookups(data: bytes) -> _ClassLookups | None:
    """Return the class's lookups, or None when its bytes are not a valid class file."""
    try:
        return _ClassFile(data).lookups()
    except (_Malformed, IndexError, KeyError, ValueError, struct.error):
        return None


def archive_lookups(archive: zipfile.ZipFile, name: str) -> NativeLookupScan | ScanRejected:
    lookups: list[NativeLookup] = []
    computed = 0
    for entry in archive.infolist():
        if not entry.filename.endswith(".class") or entry.is_dir():
            continue
        data = archive.read(entry)
        if not any(marker in data for marker in _MARKERS):
            continue
        found = class_lookups(data)
        if found is None:
            return ScanRejected(ScanFailure.MALFORMED_CLASS, name + "!" + entry.filename)
        lookups.extend(
            NativeLookup(value, api, name, found.owner) for api, value in found.constants
        )
        computed += found.computed
    return NativeLookupScan(tuple(lookups), computed)


def scan(home: Path, archives: Iterable[str]) -> NativeLookupScan | ScanRejected:
    """Scan each named archive under home; names are home-relative paths ending in .jar."""
    lookups: list[NativeLookup] = []
    computed = 0
    for name in sorted(archives):
        try:
            with zipfile.ZipFile(home / name) as archive:
                found = archive_lookups(archive, name)
        except (zipfile.BadZipFile, OSError):
            return ScanRejected(ScanFailure.MALFORMED_ARCHIVE, name)
        if isinstance(found, ScanRejected):
            return found
        lookups.extend(found.lookups)
        computed += found.computed
    return NativeLookupScan(tuple(lookups), computed)
