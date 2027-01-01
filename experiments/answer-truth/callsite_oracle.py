"""Compute the exact call sites of Kotlin declarations from compiled bytecode.

The oracle reads `javap -c -l -p -s` output and source lines. A caller may also supply each class's
Kotlin source map, read from the class file, to place calls in inlined ranges. It never asks Kast,
so its call sites are independent evidence for checking Kast `references` and agent answers.

Usage:
  python callsite_oracle.py sites CHECKOUT CLASSES SOURCE_ROOT MODULE DECLARATIONS.json

CLASSES and SOURCE_ROOT are relative to CHECKOUT. MODULE is the Kotlin module name that suffixes
`internal` members, such as `ktfmt` for E6 or `main` for a plain `kotlinc` build.
DECLARATIONS.json is a list of objects with
`name`, `file`, `first` and `last`; `file` is relative to CHECKOUT. The command prints each
declaration with its JVM methods and its sorted `path:line` call sites.
"""

from __future__ import annotations

import json
import re
import subprocess
import sys
from collections.abc import Callable, Iterable, Mapping, Sequence
from dataclasses import dataclass, field
from pathlib import Path
from typing import cast

# javap omits the owner for a method of the class being printed: `// Method name:desc`.
_INVOKE = re.compile(
    # `invokeinterface #21,  2` carries an argument count after the constant-pool index.
    r"^\s*(\d+): invoke\w+\s+#\d+(?:,\s*\d+)?\s+"
    r"// (?:Interface)?Method (?:(\S+)\.)?([^.:\s]+):(\S+)"
)
_LINE = re.compile(r"^\s*line (\d+): (\d+)")
_DESCRIPTOR = re.compile(r"^\s*descriptor: (\S+)")
_METHOD = re.compile(r"^  \S.*\(.*\).*;$|^  \S.*\);$")
_METHOD_NAME = re.compile(r"([\w$<>-]+)\(")
_VOID_METHOD_NAME = re.compile(r"\bvoid (.+)\([^()]*\)(?: throws [^;]+)?;$")
# A type header: its text after the keyword is split by `_header_words`, because type parameters hold spaces.
_CLASS = re.compile(r"^(?:[a-z-]+ )*(?:class|interface|enum|record) (.+?) ?\{$")
# Any other column-0 block opener is a header this reader does not know: its methods have no known owner.
_UNKNOWN_HEADER = re.compile(r"^\S.*\{$")


_CLAUSES = ("extends", "implements", "permits")


def _header_words(text: str) -> list[str]:
    """Words of a type header split at spaces and commas outside `<...>`: name, then its clauses.

    A comma before the first clause is part of the name, as in a lambda of ``fun `one, two`()``.
    """
    words, word, depth = [], "", 0
    for character in text:
        depth += {"<": 1, ">": -1}.get(character, 0)
        if depth == 0 and (character == " " or (character == "," and any(w in _CLAUSES for w in words))):
            if word:
                words.append(word)
            word = ""
            continue
        word += character
    if word:
        words.append(word)
    return words


def _class_header(raw: str) -> tuple[str, list[str]] | None:
    """The owner and the direct supertypes of a javap type header, or None when the line is not one."""
    header = _CLASS.match(raw)
    if header is None:
        return None
    words = _header_words(header.group(1))
    # A class named after a backticked function, such as a test's local object, has spaces in its name.
    keywords = [index for index, word in enumerate(words) if word in _CLAUSES]
    split = keywords[0] if keywords else len(words)
    name, clauses = " ".join(words[:split]), words[split:]
    parents, clause = [], None
    for word in clauses:
        if word in _CLAUSES:
            clause = word
        elif clause in ("extends", "implements"):
            parents.append(_class_name(word))
    return _class_name(name), parents


@dataclass(frozen=True, order=True)
class MethodId:
    owner: str
    name: str
    descriptor: str


@dataclass(frozen=True, order=True)
class Site:
    path: str
    line: int

    def __str__(self) -> str:
        return f"{self.path}:{self.line}"


@dataclass(frozen=True)
class JvmMethod:
    """A method with code, its source file, its source lines, and the methods it invokes by line.

    `inlined` holds invokes whose line lies past the end of `path` and that the class's Kotlin source
    map places in a source file of the program, such as a lambda passed to an inline function, as
    `(target, path, line)`.
    """

    identity: MethodId
    path: str
    lines: tuple[int, ...]
    calls: tuple[tuple[MethodId, int], ...]
    inlined: tuple[tuple[MethodId, str, int], ...] = ()
    # Every type above the owner that the program declares; for `X$DefaultImpls`, those above `X`.
    supertypes: frozenset[str] = frozenset()


@dataclass(frozen=True)
class SourceMap:
    """The Kotlin stratum of a class's JSR-45 source map (`SourceDebugExtension`).

    `files` maps a file id to its file name and the internal name of a class compiled from it.
    `ranges` holds `(first input line, file id, repeat, first output line, increment)`: input line
    `first + k` covers the `increment` output lines from `output + k * increment`.
    """

    files: Mapping[int, tuple[str, str]]
    ranges: tuple[tuple[int, int, int, int, int], ...]

    def resolve(self, line: int) -> tuple[str, str, int] | None:
        """The file name, class internal name and input line of one output line, if the map holds it."""
        for input_first, file_id, repeat, output_first, increment in self.ranges:
            if output_first <= line < output_first + repeat * increment and file_id in self.files:
                name, owner = self.files[file_id]
                return name, owner, input_first + (line - output_first) // increment
        return None


_SMAP_RANGE = re.compile(r"^(\d+)(?:#(\d+))?(?:,(\d+))?:(\d+)(?:,(\d+))?$")


def parse_source_map(text: str) -> SourceMap | None:
    """Read the `Kotlin` stratum of an SMAP. None when the text holds no such stratum.

    A line-section entry is `input[#file][,repeat]:output[,increment]`. An omitted file id repeats
    the previous one. Each of the `repeat` input lines covers `increment` output lines.
    """
    lines = [line.strip() for line in text.splitlines()]
    try:
        start = lines.index("*S Kotlin")
    except ValueError:
        return None
    files: dict[int, tuple[str, str]] = {}
    ranges: list[tuple[int, int, int, int, int]] = []
    section, file_id, pending = "", 0, None
    for line in lines[start + 1 :]:
        if line.startswith("*S") or line == "*E":
            break
        if line.startswith("*"):
            section = line
            continue
        if section == "*F":
            if line.startswith("+ "):
                number, name = line[2:].split(" ", 1)
                pending = (int(number), name)
            elif pending is not None:
                files[pending[0]] = (pending[1], line)
                pending = None
        elif section == "*L" and (entry := _SMAP_RANGE.match(line)):
            file_id = int(entry.group(2)) if entry.group(2) else file_id
            ranges.append(
                (int(entry.group(1)), file_id, int(entry.group(3) or 1), int(entry.group(4)), int(entry.group(5) or 1))
            )
    return SourceMap(files, tuple(ranges))


# Constant-pool entry sizes after the tag byte (JVMS 4.4). Long and Double also take two slots.
_POOL_SIZES = {3: 4, 4: 4, 5: 8, 6: 8, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4, 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}


def source_debug_extension(data: bytes) -> str | None:
    """The class file's `SourceDebugExtension` attribute (JVMS 4.7.11), or None when it has none.

    This reads the class file directly, because one `javap -v` process for each class with an
    inlined range costs minutes on a module.
    """
    if data[:4] != b"\xca\xfe\xba\xbe":
        raise ValueError("Not a class file")
    position, utf8 = 10, {}
    count, index = int.from_bytes(data[8:10]), 1
    while index < count:
        tag = data[position]
        if tag == 1:
            length = int.from_bytes(data[position + 1 : position + 3])
            utf8[index] = data[position + 3 : position + 3 + length]
            position += 3 + length
        elif tag in _POOL_SIZES:
            position += 1 + _POOL_SIZES[tag]
            index += 1 if tag in (5, 6) else 0
        else:
            raise ValueError(f"Unknown constant-pool tag {tag}")
        index += 1
    position += 6  # access flags, this class, super class
    position += 2 + 2 * int.from_bytes(data[position : position + 2])  # interfaces

    def skip_members(at: int) -> int:
        members, at = int.from_bytes(data[at : at + 2]), at + 2
        for _ in range(members):
            attributes, at = int.from_bytes(data[at + 6 : at + 8]), at + 8
            for _ in range(attributes):
                at += 6 + int.from_bytes(data[at + 2 : at + 6])
        return at

    position = skip_members(skip_members(position))  # fields, then methods
    attributes, position = int.from_bytes(data[position : position + 2]), position + 2
    for _ in range(attributes):
        name, length = int.from_bytes(data[position : position + 2]), int.from_bytes(data[position + 2 : position + 6])
        if utf8.get(name) == b"SourceDebugExtension":
            return data[position + 6 : position + 6 + length].decode("utf-8", errors="replace")
        position += 6 + length
    return None


def class_source_map(class_file: Path) -> SourceMap | None:
    """The Kotlin source map of one class file, or None when it has none."""
    text = source_debug_extension(class_file.read_bytes())
    return parse_source_map(text) if text is not None else None


@dataclass(frozen=True)
class Declaration:
    """A source declaration. `owner` is the JVM internal name of its class (`a/b/C$D`).

    `owner` is needed only to tell apart bodiless declarations, such as abstract or interface
    members, that share a file and a name: they have no source lines to place them.
    """

    name: str
    file: str
    first: int
    last: int
    owner: str | None = None
    # "property" maps the declaration to its JVM accessors (`getName`, `setName`, `isName`).
    kind: str | None = None


def _jvm_names(declaration: Declaration) -> list[str]:
    """The JVM method names a declaration compiles to, before suffixes."""
    if declaration.kind != "property":
        return [declaration.name]
    if declaration.name.startswith("is") and declaration.name[2:3].isupper():
        return [declaration.name, "set" + declaration.name[2:]]
    capital = declaration.name[:1].upper() + declaration.name[1:]
    return ["get" + capital, "set" + capital]


# How the oracle located a declaration. Anything but LOCATED has no call-site answer: an empty
# site list must never stand in for "the oracle could not find the declaration".
LOCATED = "LOCATED"
NOT_LOCATED = "NOT_LOCATED"
AMBIGUOUS = "AMBIGUOUS"


@dataclass
class _Draft:
    owner: str
    name: str
    source: str | None
    descriptor: str | None = None
    invokes: list[tuple[int, MethodId]] = field(default_factory=lambda: [])
    table: list[tuple[int, int]] = field(default_factory=lambda: [])


def _class_name(text: str) -> str:
    return text.strip().split("<")[0].replace(".", "/")


def _simple_name(owner: str) -> str:
    """`a/b/C$D` -> `D`: the source name of a class, as a constructor declaration carries it."""
    return owner.rsplit("/", 1)[-1].rsplit("$", 1)[-1]


def _read(output: str) -> tuple[list[_Draft], dict[str, list[str]]]:
    drafts: list[_Draft] = []
    parents: dict[str, list[str]] = {}
    source: str | None = None
    pending_source: str | None = None
    owner: str | None = None
    current: _Draft | None = None
    for raw in output.splitlines():
        if raw.startswith("Compiled from"):
            pending_source = raw.split('"')[1]
            continue
        if header := _class_header(raw):
            # A class without its own "Compiled from" line has no known source: never the previous class's.
            owner, parents[header[0]] = header
            source, pending_source = pending_source, None
            current = None
            continue
        if _UNKNOWN_HEADER.match(raw):
            owner, source, pending_source, current = None, None, None, None
            continue
        if owner is not None and raw.strip() == "static {};":
            # A static initializer runs field initializers, and its invokes are call sites too.
            current = _Draft(owner, "<clinit>", source)
            drafts.append(current)
            continue
        if owner is not None and _METHOD.match(raw):
            # Kotlin backtick-named JUnit methods may contain spaces and punctuation.
            name = _VOID_METHOD_NAME.search(raw) or _METHOD_NAME.search(raw)
            text = name.group(1) if name else "?"
            # javap prints a constructor as `public a.b.C(int);`; invokes name it `<init>`.
            if f" {owner.replace('/', '.')}(" in raw:
                text = "<init>"
            current = _Draft(owner, text, source)
            drafts.append(current)
            continue
        if current is None:
            continue
        if (descriptor := _DESCRIPTOR.match(raw)) and current.descriptor is None:
            current.descriptor = descriptor.group(1)
        elif invoke := _INVOKE.match(raw):
            target = MethodId(
                invoke.group(2) or current.owner, invoke.group(3).strip('"'), invoke.group(4)
            )
            current.invokes.append((int(invoke.group(1)), target))
        elif line := _LINE.match(raw):
            current.table.append((int(line.group(2)), int(line.group(1))))
    return drafts, parents


def _resolver(
    declared: set[MethodId], parents: Mapping[str, Sequence[str]]
) -> Callable[[MethodId], MethodId]:
    def resolve(target: MethodId) -> MethodId:
        """JVM method resolution: the nearest type at or above the owner that declares it."""
        pending, seen = [target.owner], set[str]()
        while pending:
            owner = pending.pop(0)
            if owner in seen:
                continue
            seen.add(owner)
            candidate = MethodId(owner, target.name, target.descriptor)
            if candidate in declared:
                return candidate
            pending.extend(parents.get(owner, []))
        return target

    return resolve


def parse_javap(output: str, source_root: str, line_count: Callable[[str], int]) -> list[JvmMethod]:
    """Parse javap output into methods whose invokes are mapped to source lines.

    `line_count` returns the number of lines of a source path, or 0 when it is absent.
    A mapped line past the end of its file is an SMAP range of an inlined body, not a call site.
    """
    return parse_javap_sets([(output, source_root)], line_count)


def parse_javap_sets(
    outputs: Sequence[tuple[str, str]],
    line_count: Callable[[str], int],
    find_source: Callable[[str, str, str], str | None] | None = None,
    source_map: Callable[[str], SourceMap | None] | None = None,
) -> list[JvmMethod]:
    """Parse the javap output of several source sets, each with its own source root, as one program.

    A call from one set to a member that another set declares, or inherits there, resolves across
    the sets, as a test calling production code does. A class's source is `root/package/file`.
    When no such file exists, `find_source(package, file, root)` may name the one source file that
    holds it, because Kotlin does not require a file's directory to match its package.

    Several line-table entries can share one offset. The compiler writes them in the order it
    visits the source, so the last one in table order holds the instruction at that offset.
    A line past the end of its file is an inlined range. With `source_map(owner)`, an invoke there
    whose mapped line lies inside a source file of the program, such as a lambda passed to an inline
    function, is kept in `JvmMethod.inlined`. Any other such invoke is not a call site.
    """
    rooted: list[tuple[_Draft, str]] = []
    parents: dict[str, list[str]] = {}
    for output, source_root in outputs:
        drafts, found = _read(output)
        rooted.extend((draft, source_root) for draft in drafts)
        parents.update(found)
    declared = {
        MethodId(draft.owner, draft.name, draft.descriptor)
        for draft, _ in rooted
        if draft.descriptor is not None
    }
    resolve = _resolver(declared, parents)
    above: dict[str, frozenset[str]] = {}

    def supertypes(owner: str) -> frozenset[str]:
        base = owner.removesuffix("$DefaultImpls")
        if base not in above:
            found, pending = set[str](), list(parents.get(base, []))
            while pending:
                parent = pending.pop()
                if parent not in found:
                    found.add(parent)
                    pending.extend(parents.get(parent, []))
            above[base] = frozenset(found)
        return above[base]

    counts: dict[str, int] = {}
    methods: list[JvmMethod] = []
    for draft, source_root in rooted:
        if draft.name == "?" or draft.descriptor is None or draft.source is None:
            continue
        package = draft.owner.rsplit("/", 1)[0] if "/" in draft.owner else ""
        path = "/".join(part for part in (source_root, package, draft.source) if part)
        if path not in counts:
            counts[path] = line_count(path)
        if counts[path] == 0 and find_source is not None:
            found_path = find_source(package, draft.source, source_root)
            if found_path is not None:
                path = found_path
                if path not in counts:
                    counts[path] = line_count(path)
        # A stable sort on the offset alone keeps table order among entries that share an offset.
        table = sorted(draft.table, key=lambda entry: entry[0])
        calls: list[tuple[MethodId, int]] = []
        inlined: list[tuple[MethodId, str, int]] = []
        for offset, target in draft.invokes:
            mapped = [line for code, line in table if code <= offset]
            if not mapped:
                continue
            if mapped[-1] <= counts[path]:
                calls.append((resolve(target), mapped[-1]))
            elif source_map is not None and (
                site := _inlined_site(source_map(draft.owner), mapped[-1], source_root, line_count, find_source)
            ):
                inlined.append((resolve(target), *site))
        methods.append(
            JvmMethod(
                MethodId(draft.owner, draft.name, draft.descriptor),
                path,
                tuple(line for _, line in table),
                tuple(calls),
                tuple(inlined),
                supertypes(draft.owner),
            )
        )
    return methods


def _inlined_site(
    source_map: SourceMap | None,
    line: int,
    source_root: str,
    line_count: Callable[[str], int],
    find_source: Callable[[str, str, str], str | None] | None,
) -> tuple[str, int] | None:
    """The program source file and line that a source map gives an output line, or None."""
    resolved = source_map.resolve(line) if source_map is not None else None
    if resolved is None:
        return None
    name, owner, input_line = resolved
    package = owner.rsplit("/", 1)[0] if "/" in owner else ""
    path = "/".join(part for part in (source_root, package, name) if part)
    if line_count(path) == 0 and find_source is not None:
        path = find_source(package, name, source_root) or path
    return (path, input_line) if 0 < input_line <= line_count(path) else None


def jvm_methods(
    declaration: Declaration, methods: Iterable[JvmMethod], module: str
) -> list[JvmMethod]:
    """Methods compiled from the declaration: same file and name, first line inside its range.

    The name may carry the `$default` bridge, the `$module` suffix of an `internal` member, or a
    `-hash` suffix of a mangled signature. `outer$local` is another function, so a `$` suffix
    other than the module's does not match.
    """
    return locate(declaration, methods, module)[1]


_DEFAULT_MARKER = "Lkotlin/jvm/internal/DefaultConstructorMarker;"


def locate(
    declaration: Declaration, methods: Iterable[JvmMethod], module: str
) -> tuple[str, list[JvmMethod]]:
    """Find the JVM methods compiled from a declaration, and say how certain that is.

    A method with code is placed by its first source line inside the declaration's range. A
    constructor is `<init>` of the class that carries the declaration's name. A bodiless method
    (abstract, or an interface member) has no lines, so it is placed by file, name and, when
    several share both, the declaration's `owner`. Finding nothing is NOT_LOCATED and finding
    several bodiless candidates without an owner is AMBIGUOUS; neither has a call-site answer.
    """
    methods = list(methods)
    suffixes = rf"\$default|\${re.escape(module)}|-[A-Za-z0-9_]+"
    names = "|".join(re.escape(name) for name in _jvm_names(declaration))
    pattern = re.compile(rf"^(?:{names})(?:{suffixes})?$")
    in_file = [method for method in methods if method.path == declaration.file]
    placed = [
        method
        for method in in_file
        if method.lines
        and declaration.first <= min(method.lines) <= declaration.last
        and (
            (pattern.match(method.identity.name) and "$lambda" not in method.identity.name)
            or (
                method.identity.name == "<init>"
                and _simple_name(method.identity.owner) == declaration.name
            )
        )
    ]
    if placed:
        # A `@JvmStatic` member of an object or companion also compiles to a static method of the same
        # name and descriptor on the outer class, which Java calls.
        wrappers = [
            method
            for method in in_file
            for target in placed
            if "$" in target.identity.owner
            and method.identity.owner == target.identity.owner.rsplit("$", 1)[0]
            and method.identity.name == target.identity.name
            and method.identity.descriptor == target.identity.descriptor
        ]
        return LOCATED, placed + [method for method in wrappers if method not in placed]
    bodiless = [
        method
        for method in in_file
        if not method.lines
        and method.identity.name in _jvm_names(declaration)
        and (declaration.owner is None or method.identity.owner == declaration.owner)
    ]
    # Two bodiless overloads, or same-named members of two classes, cannot be told apart.
    if len({method.identity for method in bodiless}) > 1:
        return AMBIGUOUS, []
    return (LOCATED, bodiless) if bodiless else (NOT_LOCATED, [])


_CALLERS: list[tuple[Sequence[JvmMethod], dict[MethodId, list[tuple[JvmMethod, int]]]]] = []


def _callers(methods: Sequence[JvmMethod]) -> Mapping[MethodId, list[tuple[JvmMethod, int]]]:
    """Each invoked method's callers with the call line, built once for the latest method list."""
    if not _CALLERS or _CALLERS[0][0] is not methods:
        index: dict[MethodId, list[tuple[JvmMethod, int]]] = {}
        for method in methods:
            for target, line in method.calls:
                index.setdefault(target, []).append((method, line))
        _CALLERS[:] = [(methods, index)]
    return _CALLERS[0][1]


def _delegates(caller: JvmMethod, target: MethodId) -> bool:
    """Whether a call passes on to the caller's own class or a type above it, as a forwarder's does.

    A bridge calls its own class, a specialized override or `DefaultImpls` forwarder calls a
    supertype or its `DefaultImpls`, and a `@JvmStatic` wrapper calls its nested object.
    """
    owner = caller.identity.owner.removesuffix("$DefaultImpls")
    callee = target.owner.removesuffix("$DefaultImpls")
    return callee == owner or callee in caller.supertypes or callee.startswith(owner + "$")


def _base_name(name: str) -> str:
    """`pad$default`, `audit$main` and `wrap-x1` -> the source name the JVM name was made from."""
    return name.split("$", 1)[0].split("-", 1)[0]


def oracle_sites(
    declaration: Declaration,
    methods: Sequence[JvmMethod],
    module: str,
    line_text: Callable[[str, int], str] | None = None,
) -> set[Site]:
    """Call sites of the declaration's JVM methods.

    Calls from its own `$default` bridge, its synthetic default-argument constructor, or its
    `@JvmStatic` wrapper forward the call already counted at the caller. A synthetic `access$` accessor that invokes the
    declaration stands for it: the source call is the invoke of the accessor, at the caller's line.

    With `line_text`, which returns one source line, compiler forwarders are not credited either:
    a method with the declaration's own name that is not the declaration, such as a generic bridge
    or a `@JvmStatic` wrapper, whose one-line body carries a line inside the declaration or a line that does
    not name it, such as a class header; a one-line `@JvmOverloads` overload of the declaration
    that calls another of its methods; and a line that names the declaration only as a callable
    reference, `::name`, which is a value rather than a call. A forwarder in another class or with
    another signature also stands for the declaration, as an accessor does: the compiler adds one
    to a class that inherits the declaration, and a call through that class's type invokes it.

    An invoke in `JvmMethod.inlined` is a call site at the file and line its source map gives.
    """
    targets = jvm_methods(declaration, methods, module)
    identities = {method.identity for method in targets}
    bridges = {
        method.identity
        for method in targets
        if method.identity.name.endswith("$default")
        or (method.identity.name == "<init>" and _DEFAULT_MARKER in method.identity.descriptor)
        # A `@JvmStatic` wrapper forwards to the object's own method.
        or any(
            other.identity.owner.startswith(method.identity.owner + "$")
            and (other.identity.name, other.identity.descriptor) == (method.identity.name, method.identity.descriptor)
            for other in targets
        )
    }
    accessors = {
        method.identity
        for method in methods
        if method.identity.name.startswith("access$")
        and any(target in identities for target, _ in method.calls)
    }
    names = set(_jvm_names(declaration))
    word = re.compile(rf"(?<![\w$])(?:{'|'.join(re.escape(name) for name in names)})(?![\w$])")

    reference = re.compile(rf"::\s*(?:{'|'.join(re.escape(name) for name in names)})(?![\w$])")

    def forwards(caller: JvmMethod, target: MethodId, line: int) -> bool:
        if line_text is None:
            return False
        text = line_text(caller.path, line)
        # A callable reference such as `Type::name` compiles to an invoke but names the function as a value.
        if reference.search(text) and not word.search(reference.sub("", text)):
            return True
        if _base_name(caller.identity.name) not in names:
            return False
        if caller.identity in identities:
            # A `@JvmOverloads` overload sits on the declaration's line and calls the full method;
            # a recursive call comes from the method it calls, or from a body of several lines.
            return caller.identity != target and len(set(caller.lines)) == 1
        # A bridge or wrapper body carries one line, and a `DefaultImpls` forwarder carries the interface's lines.
        # A source overload with a longer body is a caller, even where it calls an implicit `invoke` and so never
        # names the declaration.
        if len(set(caller.lines)) > 1 and not caller.identity.owner.endswith("$DefaultImpls"):
            return False
        # A one-line source function, such as an `invoke` whose body calls another object's `invoke`
        # implicitly, can also skip the name; it calls an unrelated class.
        if not _delegates(caller, target):
            return False
        inside = caller.path == declaration.file and declaration.first <= line <= declaration.last
        return inside or not word.search(text)

    def forwarder(caller: JvmMethod, target: MethodId, line: int) -> bool:
        """A compiler-made method of another class or signature that only passes the call on."""
        return (
            line_text is not None
            and caller.identity not in identities
            and not reference.search(line_text(caller.path, line))
            and forwards(caller, target, line)
        )

    # A forwarder that the compiler adds to a class that inherits the declaration, such as a
    # specialized or generic bridge, stands for it: JVM resolution of a call through that class's
    # type stops at the forwarder, while the source call resolves to the declaration.
    stand_ins: set[MethodId] = set()
    callers = _callers(methods)
    pending = list(identities | accessors) if line_text is not None else []
    while pending:
        target = pending.pop()
        for caller, line in callers.get(target, ()):
            if (
                caller.identity not in stand_ins
                and not caller.identity.name.startswith("access$")
                and forwarder(caller, target, line)
            ):
                stand_ins.add(caller.identity)
                pending.append(caller.identity)
    reached = identities | accessors | stand_ins
    inlined = {
        Site(path, line)
        for method in methods
        if method.identity not in bridges and method.identity not in stand_ins
        for target, path, line in method.inlined
        # A callable reference is a value, not a call, wherever its line comes from.
        if target in reached and not (line_text is not None and reference.search(line_text(path, line)))
    }
    return inlined | {
        Site(method.path, line)
        for method in methods
        if method.identity not in bridges
        and method.identity not in stand_ins
        and not method.identity.name.startswith("access$")
        for target, line in method.calls
        if target in reached and not forwards(method, target, line)
    }


def javap(classes: Path) -> str:
    """Disassemble every class file under `classes`, in sorted path order."""
    files = sorted(str(path) for path in classes.rglob("*.class"))
    chunks = [
        subprocess.run(
            ["javap", "-c", "-l", "-p", "-s", *files[start : start + 200]],
            capture_output=True,
            text=True,
            check=True,
        ).stdout
        for start in range(0, len(files), 200)
    ]
    return "".join(chunks)


def _line_counter(checkout: Path) -> Callable[[str], int]:
    def count(path: str) -> int:
        source = checkout / path
        return len(source.read_text(encoding="utf-8").splitlines()) if source.is_file() else 0

    return count


def line_reader(checkout: Path) -> Callable[[str, int], str]:
    """One source line by checkout-relative path and 1-based number; empty when either is absent."""
    files: dict[str, list[str]] = {}

    def read(path: str, line: int) -> str:
        if path not in files:
            source = checkout / path
            files[path] = source.read_text(encoding="utf-8").splitlines() if source.is_file() else []
        lines = files[path]
        return lines[line - 1] if 0 < line <= len(lines) else ""

    return read


def _declarations(path: Path) -> list[Declaration]:
    rows: object = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(rows, list):
        raise SystemExit("DECLARATIONS.json must be a list")
    declarations: list[Declaration] = []
    for row in cast(list[object], rows):
        match row:
            case {"name": str(name), "file": str(file), "first": int(first), "last": int(last)}:
                fields = cast(dict[str, object], row)
                owner, kind = fields.get("owner"), fields.get("kind")
                if owner is not None and not isinstance(owner, str):
                    raise SystemExit(f"A declaration owner must be a JVM class name: {row!r}")
                if kind is not None and not isinstance(kind, str):
                    raise SystemExit(f"A declaration kind must be a string: {row!r}")
                declarations.append(Declaration(name, file, first, last, owner, kind))
            case _:
                raise SystemExit(f"Each declaration needs name, file, first and last: {row!r}")
    return declarations


def main(arguments: Sequence[str]) -> None:
    if len(arguments) != 6 or arguments[0] != "sites":
        raise SystemExit(__doc__)
    checkout, module = Path(arguments[1]), arguments[4]
    methods = parse_javap(javap(checkout / arguments[2]), arguments[3], _line_counter(checkout))
    report = [
        report_row(declaration, methods, module, line_reader(checkout))
        for declaration in _declarations(Path(arguments[5]))
    ]
    print(json.dumps(report, indent=2))
    # Exit 2 when any declaration has no call-site answer, so no caller reads it as "no callers".
    if any(row["status"] != LOCATED for row in report):
        raise SystemExit(2)


def report_row(
    declaration: Declaration,
    methods: Sequence[JvmMethod],
    module: str,
    line_text: Callable[[str, int], str] | None = None,
) -> dict[str, object]:
    """One declaration's oracle answer. `callSites` is null unless the declaration was LOCATED."""
    status, targets = locate(declaration, methods, module)
    return {
        "name": declaration.name,
        "file": declaration.file,
        "first": declaration.first,
        "status": status,
        "jvmMethods": [
            vars(identity) for identity in sorted({method.identity for method in targets})
        ],
        "callSites": (
            [str(site) for site in sorted(oracle_sites(declaration, methods, module, line_text))]
            if status == LOCATED
            else None
        ),
    }


if __name__ == "__main__":
    main(sys.argv[1:])
