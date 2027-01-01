"""Grade Kast's complete lists by the Kotlin compiler's probes and by the class files.

`compiler_oracle.py` grades `kast uses`. This program grades the other lists that Kast can call complete, on
the same checkout: callers, callees, implementations, supers, dispatch, absent names and module boundaries.
No expected value comes from Kast:

- CALLERS: the call sites are the frozen compiler probes. The calling declaration of each site is the source
  declaration that owns the JVM method that holds the call.
- CALLEES: the same calls, read from the caller's side, for the functions of the inventory.
- IMPLEMENTATIONS and SUPERS: the type hierarchy and the method table of the class files.
- DISPATCH: the call sites of the function, of each function above it and of each function that overrides it.
- ABSENCE: whole-word text search over every Kotlin and Java source of the checkout.
- BOUNDARY: the types that the class files of one module name in another module, and its import lines.

A complete answer that differs from the expected list is WRONG. An answer that Kast does not call complete is
NOT_COMPLETE: it is counted, and its rows must still be a subset of the expected list. A complete `callers` or
`callees` answer can leave out a call in a lambda that nothing runs, and it counts that call in
`excluded_callback_calls`. Such an answer is EXCLUDES_CALLS, with the sites that it leaves out, for a reader to check.

Usage:
  python closure_oracle.py ask --inventory INVENTORY.json --frozen cases/compiler-http4k-core.json \\
      --checkout DIR --relation RELATION [--relation ...] [--jobs N] [--timeout SECONDS] --out ANSWERS.jsonl
  python closure_oracle.py report --inventory INVENTORY.json --frozen cases/compiler-http4k-core.json \\
      --checkout DIR --answers ANSWERS.jsonl [--out ROWS.json]

The checkout holds the class files of the inventory's build. Do not change it between `ask` and `report`.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import signal
import struct
import subprocess
import sys
import time
from collections import Counter, defaultdict
from collections.abc import Callable, Iterable, Mapping, Sequence
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path
from typing import Any, assert_never

import answer_truth as truth
import compiler_oracle as compiler
from callsite_oracle import JvmMethod
from compiler_oracle import tsv
from evidence import require_planned

Record = dict[str, Any]
MODULE = "core/core"
_SOURCE_FILE = re.compile(r"\.(?:kt|java)$")
# One parameter of a JVM method descriptor.
PARAMETER = re.compile(r"\[*(?:[BCDFIJSZ]|L[^;]+;)")
_WORD = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")


class Relation(Enum):
    CALLERS = "callers"
    CALLEES = "callees"
    IMPLEMENTATIONS = "implementations"
    SUPERS = "supers"
    DISPATCH = "dispatch"
    ABSENCE = "absence"
    BOUNDARY = "boundary"


class Grade(Enum):
    EXACT = "EXACT"
    EXCLUDES_CALLS = "EXCLUDES_CALLS"
    WRONG = "WRONG"
    NOT_COMPLETE = "NOT_COMPLETE"
    # An answer that is not complete, and that holds a row the expected list does not hold.
    WRONG_ROW = "WRONG_ROW"
    # A name that `find` looked for and that has a declaration, so the answer is not a claim of absence.
    DECLARED = "DECLARED"


# The class files.

ACC_FINAL, ACC_BRIDGE, ACC_STATIC, ACC_PRIVATE, ACC_SYNTHETIC, ACC_ABSTRACT = 0x0010, 0x0040, 0x0008, 0x0002, 0x1000, 0x0400


@dataclass(frozen=True)
class ClassMethod:
    name: str
    descriptor: str
    flags: int
    first_line: int | None
    returns_type_parameter: bool = False  # The descriptor then names the bound of the parameter.


@dataclass(frozen=True)
class ClassType:
    """One class file: its place in the hierarchy, its methods and the other types that it names."""

    name: str
    flags: int
    parents: tuple[str, ...]
    source: str | None  # The file name, without a directory.
    methods: tuple[ClassMethod, ...]
    named_types: frozenset[str]
    calls: Mapping[str, tuple[str, ...]]  # `name descriptor` of each method, with `owner.name descriptor` of each method it invokes.
    unnamed: bool  # A local class, an anonymous object, or a class inside one.
    handles: frozenset[str] = frozenset()  # `owner.name descriptor` of each method that a lambda or a callable reference holds.


# The size of each instruction with a fixed size, by operation code: chapter 6.5 of the JVM specification.
INSTRUCTION_SIZES = {code: size for size, spans in {
    1: ((0, 15), (26, 53), (59, 131), (133, 152), (172, 177), (190, 191), (194, 195)),
    2: ((16, 16), (18, 18), (21, 25), (54, 58), (169, 169), (188, 188)),
    3: ((17, 17), (19, 20), (132, 132), (153, 168), (178, 184), (187, 187), (189, 189), (192, 193), (198, 199)),
    4: ((197, 197),),
    5: ((185, 186), (200, 201)),
}.items() for first, last in spans for code in range(first, last + 1)}
TABLESWITCH, LOOKUPSWITCH, WIDE, IINC = 170, 171, 196, 132
INVOCATIONS = range(182, 187)  # invokevirtual, invokespecial, invokestatic, invokeinterface and invokedynamic.


def invocations(code: bytes) -> list[int]:
    """The constant pool index of each method that the instructions invoke, in order."""
    found, at = [], 0
    while at < len(code):
        operation = code[at]
        if operation in (TABLESWITCH, LOOKUPSWITCH):
            operands = at + 4 - at % 4
            low, high = struct.unpack_from(">ii", code, operands + 4)
            at = operands + (12 + 4 * (high - low + 1) if operation == TABLESWITCH else 8 + 8 * low)
        elif operation == WIDE:
            at += 6 if code[at + 1] == IINC else 4
        else:
            if operation in INVOCATIONS:
                found.append(struct.unpack_from(">H", code, at + 1)[0])
            at += INSTRUCTION_SIZES[operation]
    return found


def read_class(data: bytes) -> ClassType:
    """Read one class file with the format of the JVM specification, chapter 4."""
    at = 8

    def u1() -> int:
        nonlocal at
        at += 1
        return data[at - 1]

    def u2() -> int:
        nonlocal at
        at += 2
        return struct.unpack_from(">H", data, at - 2)[0]

    def u4() -> int:
        nonlocal at
        at += 4
        return struct.unpack_from(">I", data, at - 4)[0]

    pool: dict[int, tuple[int, Any]] = {}
    count, index = u2(), 1
    while index < count:
        tag = u1()
        if tag == 1:
            size = u2()
            # Java writes some characters in its own form of UTF-8. No type or member name here has one.
            pool[index] = (tag, data[at:at + size].decode("utf-8", "replace"))
            at += size
        elif tag in (7, 8, 16, 19, 20):
            pool[index] = (tag, u2())
        elif tag in (3, 4):
            u4()
        elif tag in (5, 6):
            at += 8
            index += 1
        elif tag in (9, 10, 11, 12, 17, 18):
            pool[index] = (tag, (u2(), u2()))
        elif tag == 15:
            pool[index] = (tag, (u1(), u2()))
        else:
            raise ValueError(f"Unknown constant pool tag {tag}")
        index += 1

    def text(position: int) -> str:
        return pool[position][1]

    def class_name(position: int) -> str:
        return text(pool[position][1])

    flags, name, parent = u2(), class_name(u2()), u2()
    parents = ([class_name(parent)] if parent else []) + [class_name(u2()) for _ in range(u2())]
    source: str | None = None
    unnamed = False

    def attributes(read: Callable[[str, int], None]) -> None:
        nonlocal at
        for _ in range(u2()):
            label, size = text(u2()), u4()
            end = at + size
            read(label, end)
            at = end

    methods: list[ClassMethod] = []
    invoked_at: dict[str, list[int]] = {}
    for is_method in (False, True):
        for _ in range(u2()):
            member_flags, member, descriptor = u2(), text(u2()), text(u2())
            lines: list[int] = []
            invoked_here: list[int] = []
            signatures: list[str] = []

            def code(label: str, _end: int, invoked_here: list[int] = invoked_here, signatures: list[str] = signatures) -> None:
                nonlocal at
                if label == "Code":
                    u4()
                    size = u4()
                    invoked_here.extend(invocations(data[at:at + size]))
                    at += size
                    handlers = u2()
                    at += 8 * handlers
                    attributes(line_table)
                elif label == "Signature":
                    signatures.append(text(u2()))

            def line_table(label: str, _end: int, lines: list[int] = lines) -> None:
                if label == "LineNumberTable":
                    for _ in range(u2()):
                        u2()
                        lines.append(u2())

            attributes(code)
            if is_method:
                methods.append(ClassMethod(member, descriptor, member_flags, lines[0] if lines else None,
                                           any(")T" in signature for signature in signatures)))
                invoked_at[f"{member} {descriptor}"] = invoked_here

    bootstraps: list[list[int]] = []

    def class_attribute(label: str, _end: int) -> None:
        nonlocal source, unnamed
        if label == "SourceFile":
            source = text(u2())
        elif label == "EnclosingMethod":
            unnamed = True
        elif label == "BootstrapMethods":
            for _ in range(u2()):
                u2()
                bootstraps.append([u2() for _ in range(u2())])

    attributes(class_attribute)
    named = {class_name(i) for i, (tag, _) in pool.items() if tag == 7}
    named |= {t for tag, value in pool.values() if tag == 1 for t in re.findall(r"L([\w/$]+);", value)}

    def method_name(position: int) -> str:
        owner, member = pool[position][1]
        name_at, descriptor_at = pool[member][1]
        return f"{class_name(owner)}.{text(name_at)} {text(descriptor_at)}"

    def invoked_methods(position: int) -> list[str]:
        """The method of a direct call, or the methods that a dynamic call (a lambda or a reference) holds."""
        tag, value = pool[position]
        if tag != 18:
            return [method_name(position)]
        # The pool leaves out numbers, and a number can be an argument, such as the flags of a serializable lambda.
        handles = [pool[argument][1][1] for argument in bootstraps[value[0]] if argument in pool and pool[argument][0] == 15]
        return [method_name(handle) for handle in handles if pool[handle][0] in (10, 11)]

    calls = {method: tuple(name for position in positions for name in invoked_methods(position))
             for method, positions in invoked_at.items()}
    handles = frozenset(method_name(value[1]) for tag, value in pool.values() if tag == 15 and pool[value[1]][0] in (10, 11))
    return ClassType(name, flags, tuple(parents), source, tuple(methods), frozenset(named), calls, unnamed, handles)

def method_calls(data: bytes) -> Mapping[str, tuple[str, ...]]:
    return read_class(data).calls


@dataclass(frozen=True)
class Program:
    """The class files of the checkout, by class name, with the module and source file of each class."""

    types: Mapping[str, ClassType]
    module: Mapping[str, str]
    main: frozenset[str]
    paths: Mapping[str, str]

    def above(self, name: str) -> frozenset[str]:
        found: set[str] = set()
        pending = [name]
        while pending:
            known = self.types.get(pending.pop())
            for parent in known.parents if known else ():
                if parent not in found:
                    found.add(parent)
                    pending.append(parent)
        return frozenset(found)


def read_program(checkout: Path) -> Program:
    types: dict[str, ClassType] = {}
    module: dict[str, str] = {}
    main: set[str] = set()
    sources: dict[tuple[str, str], list[str]] = defaultdict(list)
    tracked = subprocess.run(["git", "ls-files"], cwd=checkout, capture_output=True, text=True, check=True).stdout
    for path in tracked.splitlines():
        if _SOURCE_FILE.search(path) and "/src/" in path:
            sources[path.split("/src/")[0], path.rsplit("/", 1)[1]].append(path)
    paths: dict[str, str] = {}
    for file in sorted(checkout.glob("**/build/classes/*/*/**/*.class")):
        parts = file.relative_to(checkout).parts
        build = parts.index("build")
        owner, source_set = "/".join(parts[:build]), parts[build + 3]
        if not owner or owner.startswith("."):
            continue
        read = read_class(file.read_bytes())
        types[read.name], module[read.name] = read, owner
        if source_set == "main":
            main.add(read.name)
        if read.source:
            package = read.name.rsplit("/", 1)[0]
            found = [p for p in sources[owner, read.source] if f"/src/{source_set}/" in p]
            exact = [p for p in found if p.rsplit("/", 1)[0].endswith(package)]
            if len(exact or found) == 1:
                paths[read.name] = (exact or found)[0]
    return Program(types, module, frozenset(main), paths)


def source_owner(owner: str) -> str:
    """The qualified source name of a JVM class: a file facade gives its package."""
    package, _, simple = owner.rpartition("/")
    if re.fullmatch(r"[^$]+Kt", simple):
        return package.replace("/", ".")
    return f"{package.replace('/', '.')}.{simple.replace('$', '.')}"


INITIALIZER = "<init>"  # The suffix of a name that stands for any initializer or property of a type.


def source_names(method: JvmMethod, jvm_names: Mapping[str, str], in_local_type: bool) -> frozenset[str]:
    """The source declarations that a JVM method can belong to.

    `foo$lambda$0` and the class `Owner$foo$1` belong to `foo`. A member of a local type is also known by its bare
    name, because Kast gives it no qualified name. Code that initializes a type can belong to each of its properties:
    `Owner.<init>` stands for them. `jvm_names` holds the `@JvmName` names of the file. `in_local_type` comes from the
    class file, because the name `Outer$foo$Local` alone does not tell a local class from a nested one.
    """
    owner, name = method.identity.owner, method.identity.name
    base = name.split("$", 1)[0]
    base = jvm_names.get(base, base)
    names = {base, re.sub(r"-\w+$", "", base)}
    accessor = re.fullmatch(r"(?:get|set|is)([A-Z].*)", base)
    if accessor:
        names.add(accessor[1][0].lower() + accessor[1][1:])
    owned = source_owner(owner)
    initializes = base in ("<init>", "<clinit>") or name.startswith(("_init_", "lambda$")) or base == ""
    found = {f"{owned}.{INITIALIZER}"} if initializes else {f"{owned}.{n}" for n in names}
    found |= set(name.split("$")[1:])  # A local function `f` in `foo` compiles to `foo$f`.
    if in_local_type:
        found |= names
    path = owner.split("$")
    unnamed = next((n for n, part in enumerate(path) if part[:1].isdigit()), 0)
    if unnamed:
        # `Outer$Companion$foo$1`: the class of an anonymous object does not say which part is the function.
        if initializes or name in ("invoke", "invokeSuspend"):
            # The function runs a lambda in place and constructs its objects. A named member runs later, for its caller.
            found |= {f"{source_owner('$'.join(path[:n]))}.{jvm_names.get(path[n], path[n])}" for n in range(1, unnamed)}
    return frozenset(found)


def jvm_names(text: str) -> dict[str, str]:
    """The `@JvmName` names of one file, each with the source name of its function."""
    return dict(re.findall(r'@JvmName\("(\w+)"\)\s*(?:@\w+(?:\([^)]*\))?\s*|\w+\s+)*?fun\b[^=(]*?[\s.](\w+)\s*\(', text))


def names_caller(caller: str, names: frozenset[str]) -> bool:
    if caller in names:
        return True
    owner = caller.rpartition(".")[0]
    if not owner:
        return INITIALIZER in names  # A property of a local type.
    return any(f"{o}.{INITIALIZER}" in names for o in (owner, caller, owner.removesuffix(".Companion")))


# The expected lists.


@dataclass(frozen=True)
class Target:
    """One declaration of the inventory."""

    id: str
    name: str
    file: str
    line: int
    owner: str
    sites: frozenset[str]

    @property
    def qualified(self) -> str:
        return f"{source_owner(self.owner)}.{self.name}"


@dataclass(frozen=True)
class Expected:
    """The facts of the checkout that the relations need."""

    targets: Mapping[str, Target]
    probes: Mapping[str, compiler.Probe]
    program: Program
    names_at: Mapping[str, frozenset[str]]  # A call site -> the source declarations whose JVM methods hold it.
    words: frozenset[str]
    files: Mapping[str, str] = field(repr=False, default_factory=dict)

    def compiler_sites(self, target: Target) -> frozenset[str] | None:
        """The compiler's call sites in the module, or None when the declaration has no compiled probe."""
        probe = self.probes.get(target.id)
        if not isinstance(probe, compiler.Compiled):
            return None
        return compiler.expected_sites(probe.uses, lambda site: site.startswith(f"{MODULE}/src/"))

    def references(self, target: Target) -> frozenset[str]:
        """The compiler's callable references and imports, which are not calls."""
        probe = self.probes.get(target.id)
        uses = probe.uses if isinstance(probe, compiler.Compiled) else frozenset()
        return frozenset(use.site for use in uses if use.kind is not compiler.UseKind.USE)


def load_expected(arguments: argparse.Namespace) -> Expected:
    checkout = Path(arguments.checkout).resolve()
    inventory = truth._load(Path(arguments.inventory))
    frozen = compiler.load_frozen(Path(arguments.frozen))
    compiler._require_revision(checkout, frozen.workspace.revision)
    probes, _ = compiler.frozen_probes(frozen, checkout)
    targets = {str(row["id"]): Target(row["id"], row["name"], row["file"], row["line"], row["owner"],
                                      frozenset(row["sites"])) for row in inventory["candidates"]}  # type: ignore[index]
    tracked = subprocess.run(["git", "ls-files"], cwd=checkout, capture_output=True, text=True, check=True).stdout
    files = {p: (checkout / p).read_text(encoding="utf-8", errors="replace")
             for p in tracked.splitlines() if _SOURCE_FILE.search(p) and (checkout / p).is_file()}
    program = read_program(checkout)
    methods, _ = truth.module_methods(checkout, MODULE, frozen.workspace.source_sets, True)
    names_at: dict[str, set[str]] = defaultdict(set)
    renamed = {path: jvm_names(text) for path, text in files.items() if "@JvmName(" in text}
    for method in methods:
        owner = program.types.get(method.identity.owner)
        names = source_names(method, renamed.get(method.path, {}), owner is not None and owner.unnamed)
        for line in method.lines:
            names_at[f"{method.path}:{line}"] |= names
        for _, path, line in method.inlined:
            names_at[f"{path}:{line}"] |= names
    words = frozenset(word for text in files.values() for word in _WORD.findall(text))
    return Expected(targets, probes, program, {k: frozenset(v) for k, v in names_at.items()},
                    words, files)


def overridable(expected: Expected, target: Target) -> list[ClassMethod]:
    known = expected.program.types.get(target.owner)
    if known is None:
        return []
    same = [m for m in known.methods if m.name.split("-", 1)[0] == target.name
            and not m.flags & (ACC_STATIC | ACC_PRIVATE | ACC_BRIDGE | ACC_SYNTHETIC)]
    lines = expected.files[target.file].split("\n")
    here = [m for m in same if m.first_line and truth.find_header(lines, target.name, m.first_line) == target.line]
    return here or [m for m in same if m.first_line is None]


def types_below(expected: Expected, name: str) -> list[ClassType]:
    """Every source type of the module that is below `name`, at any depth."""
    program = expected.program
    return [t for t in program.types.values() if program.module[t.name] == MODULE and not t.flags & ACC_SYNTHETIC
            and not t.name.endswith(("$DefaultImpls", "$WhenMappings")) and name in program.above(t.name)]


def source_line(expected: Expected, owner: ClassType, method: ClassMethod) -> int | None:
    """The line of the member's name in the source of the type."""
    path = expected.program.paths.get(owner.name)
    if path is None or method.first_line is None:
        return None
    return truth.find_header(expected.files[path].split("\n"), method.name.split("-", 1)[0], method.first_line)


def declares_in_source(expected: Expected, owner: ClassType, method: ClassMethod) -> bool:
    """Whether the type's source declares the member. A bridge, a delegate (`by`) and a default method that the
    compiler copies from an interface have no declaration there, and their code carries the line of the type."""
    if owner.name not in expected.program.paths or method.flags & (ACC_BRIDGE | ACC_SYNTHETIC):
        return False
    if method.first_line is None:
        return bool(method.flags & ACC_ABSTRACT)
    start = min((m.first_line for m in owner.methods if m.name == "<init>" and m.first_line), default=1)
    header = source_line(expected, owner, method)
    return header is not None and header >= start


def bridges_to(owner: ClassType, bridge: ClassMethod, method: ClassMethod) -> bool:
    """Whether the compiler made `bridge` to give `method` the signature of a member that it overrides."""
    return bool(bridge.flags & ACC_BRIDGE) and f"{owner.name}.{method.name} {method.descriptor}" in owner.calls.get(
        f"{bridge.name} {bridge.descriptor}", ())


@dataclass(frozen=True)
class Member:
    """One declared member. `overload` tells it from the others with its name: by its line, or for an abstract member,
    which has no line in the class file, by its number of parameters."""

    key: str
    overload: str


def overload_at(line: int) -> str:
    return f"line {line}"


def overload_with(parameters: int) -> str:
    return f"{parameters} parameters"


def declared_member(expected: Expected, owner: ClassType, name: str, method: ClassMethod) -> Member:
    line = source_line(expected, owner, method)
    types = re.findall(PARAMETER, method.descriptor.split(")")[0])
    passed = [t for t in types if t != "Lkotlin/coroutines/Continuation;"]
    return Member(member_key(expected, owner, name), overload_at(line) if line else overload_with(len(passed)))


def overrides_in(expected: Expected, owner: ClassType, name: str, signatures: set[tuple[str, str]]) -> set[Member]:
    """The members `name` that the type declares with one of the JVM signatures, itself or through a generic bridge."""
    direct = [m for m in owner.methods if (m.name, m.descriptor) in signatures]
    own = [m for m in owner.methods if not m.flags & ACC_BRIDGE and m.name.split("-", 1)[0] == name
           and (m in direct or any(bridges_to(owner, bridge, m) for bridge in direct))]
    return {declared_member(expected, owner, name, m) for m in own
            if declares_in_source(expected, owner, m) and not m.flags & (ACC_PRIVATE | ACC_STATIC)}


def member_key(expected: Expected, owner: ClassType, name: str) -> str:
    return f"local in {expected.program.paths.get(owner.name)}" if owner.unnamed else f"{source_owner(owner.name)}.{name}"


def type_key(expected: Expected, owner: ClassType) -> str:
    return f"local in {expected.program.paths.get(owner.name)}" if owner.unnamed else source_owner(owner.name)


def overriders(expected: Expected, target: Target) -> list[Member]:
    """The members of the module that override `target`."""
    signatures = {(m.name, m.descriptor) for m in overridable(expected, target)}
    return [member for below in types_below(expected, target.owner)
            for member in overrides_in(expected, below, target.name, signatures)]


def overridden(expected: Expected, target: Target) -> list[Member]:
    """The workspace members that `target` overrides. Its class also holds the signature of each, as a bridge."""
    program = expected.program
    known = program.types.get(target.owner)
    if known is None:
        return []
    selected = overridable(expected, target)
    signatures = {(m.name, m.descriptor) for m in known.methods
                  if m in selected or any(bridges_to(known, m, method) for method in selected)}
    return [member for above in sorted(program.above(target.owner)) if above in program.types
            for member in overrides_in(expected, program.types[above], target.name, signatures)]


# The questions.


@dataclass(frozen=True)
class Question:
    relation: Relation
    id: str
    command: tuple[str, ...]


def select(target: Target) -> tuple[str, ...]:
    return "--name", target.name, "--file", target.file, "--line", str(target.line)


def type_questions(expected: Expected) -> Iterable[Question]:
    """One question for each named type of the module that another type can be below."""
    for known in expected.program.types.values():
        path = expected.program.paths.get(known.name)
        simple = known.name.rsplit("/", 1)[1].rsplit("$", 1)[-1]
        if (expected.program.module[known.name] != MODULE or known.unnamed or known.flags & (ACC_FINAL | ACC_SYNTHETIC)
                or path is None or not path.endswith(".kt")):
            continue
        header = re.compile(rf"\b(?:interface|class|object)\s+{re.escape(simple)}\b")
        lines = [n for n, text in enumerate(expected.files[path].split("\n"), 1) if header.search(text)]
        if len(lines) == 1:
            yield Question(Relation.IMPLEMENTATIONS, known.name,
                           ("implementations", "--name", simple, "--file", path, "--line", str(lines[0]),
                            "--relation-in", MODULE))


def absent_names(expected: Expected) -> list[str]:
    """Names to look for: words that the sources hold only in comments, strings or locals, and words in no source."""
    present = sorted(expected.words)
    changed = [f"{word}Zq" for word in present[:: max(1, len(present) // 150)]]
    return present[:: max(1, len(present) // 150)] + [word for word in changed if word not in expected.words]


def boundary_pairs(expected: Expected) -> list[tuple[str, str]]:
    """Each ordered pair of built modules, without the module that all the others use as the declaring side."""
    modules = sorted({expected.program.module[name] for name in expected.program.main})
    return [(declares, uses) for declares in modules for uses in modules if declares not in (uses, MODULE)]


def questions(expected: Expected, relation: Relation) -> list[Question]:
    compiled = [t for t in expected.targets.values() if expected.compiler_sites(t) is not None]
    members = [t for t in expected.targets.values() if overridable(expected, t)]
    scope = ("--relation-in", MODULE)
    if relation is Relation.CALLERS:
        return [Question(relation, t.id, ("callers", *select(t), *scope)) for t in compiled]
    if relation is Relation.CALLEES:
        return [Question(relation, t.id, ("callees", *select(t), *scope)) for t in expected.targets.values()]
    if relation is Relation.IMPLEMENTATIONS:
        final = [t for t in members if not expected.program.types[t.owner].flags & ACC_FINAL
                 and any(not m.flags & ACC_FINAL for m in overridable(expected, t))]
        return [*type_questions(expected),
                *(Question(relation, t.id, ("implementations", *select(t), *scope)) for t in final)]
    if relation is Relation.SUPERS:
        return [Question(relation, t.id, ("implementations", *select(t), "--supers")) for t in members]
    if relation is Relation.DISPATCH:
        return [Question(relation, t.id, ("uses", "--dispatch", *select(t), "--impl-in", MODULE, "--site-in", MODULE))
                for t in members if overriders(expected, t) or overridden(expected, t)]
    if relation is Relation.ABSENCE:
        return [Question(relation, name, ("find", name)) for name in absent_names(expected)]
    if relation is Relation.BOUNDARY:
        return [Question(relation, f"{declares} <- {uses}",
                         ("recipe", "collect", "--all", "--in", declares, "--source-set", "main",
                          "--relation", "references", "--relation-in", uses, "--relation-source-set", "main",
                          "--output", "occurrences")) for declares, uses in boundary_pairs(expected)]
    assert_never(relation)


def command_ask(arguments: argparse.Namespace) -> None:
    expected = load_expected(arguments)
    checkout = Path(arguments.checkout).resolve()
    out = Path(arguments.out)
    done = {(row["relation"], row["id"]) for row in read_ledger(out)} if out.exists() else set()
    asked = [q for name in arguments.relation for q in questions(expected, Relation(name))]

    def ask(question: Question) -> Record:
        started = time.monotonic()
        process = subprocess.Popen([arguments.kast, *question.command, "--json"], cwd=checkout, text=True,
                                   stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, start_new_session=True)
        row: Record = {"relation": question.relation.value, "id": question.id}
        try:
            stdout, _ = process.communicate(timeout=arguments.timeout)
        except subprocess.TimeoutExpired:
            # A child of `kast` holds the pipe, so stop the whole group.
            os.killpg(process.pid, signal.SIGKILL)
            process.communicate()
            return row | {"status": None, "answer": None, "seconds": arguments.timeout}
        return row | {"status": process.returncode, "answer": json.loads(stdout) if stdout.strip() else None,
                      "seconds": round(time.monotonic() - started, 3)}

    with ThreadPoolExecutor(arguments.jobs) as pool, out.open("a", encoding="utf-8") as ledger:
        for row in pool.map(ask, [q for q in asked if (q.relation.value, q.id) not in done]):
            ledger.write(json.dumps(row) + "\n")
            ledger.flush()


def read_ledger(path: Path) -> list[Record]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


# The grades.


@dataclass(frozen=True)
class Verdict:
    grade: Grade
    missing: tuple[str, ...] = ()
    extra: tuple[str, ...] = ()
    note: str = ""


def is_complete(row: Record) -> bool:
    answer = row["answer"] or {}
    return row["status"] == 0 and answer.get("completeness", {}).get("state") == "COMPLETE"


def compare(complete: bool, found: Iterable[str], wanted: Iterable[str], excluded_calls: int = 0) -> Verdict:
    """Grade one list as a multiset, so that two local types in one file count twice."""
    have, want = Counter(found), Counter(wanted)
    missing, extra = tuple(sorted((want - have).elements())), tuple(sorted((have - want).elements()))
    if not complete:
        return Verdict(Grade.WRONG_ROW if extra else Grade.NOT_COMPLETE, (), extra)
    if extra or (missing and not excluded_calls):
        return Verdict(Grade.WRONG, missing, extra)
    return Verdict(Grade.EXCLUDES_CALLS, missing) if missing else Verdict(Grade.EXACT)


def item_key(item: Record) -> str:
    identity = item["signature"].get("qualified_identity")
    return identity if identity else f"local in {item['file']}"


def name_line(expected: Expected, item: Record) -> int:
    """The line of the function's name. The line of Kast's row is the first one of the declaration, with its annotations."""
    lines = expected.files[item["file"]].split("\n")
    name = re.compile(rf"\bfun\b.*\b{re.escape(item['name'])}\b")
    return next((n for n in range(item["line"], len(lines) + 1) if name.search(lines[n - 1])), item["line"])


def item_member(expected: Expected, item: Record, wanted: frozenset[Member]) -> Member:
    """The member that Kast names. The line decides, unless the expected member is abstract and has none."""
    signature = item["signature"]
    receiver = signature["receiver"]["type"] != "ABSENT"
    abstract = Member(item_key(item), overload_with(len(signature["value_parameters"]) + receiver))
    return abstract if abstract in wanted else Member(item_key(item), overload_at(name_line(expected, item)))


def grade_callers(expected: Expected, row: Record) -> Verdict:
    target, answer = expected.targets[row["id"]], row["answer"] or {}
    wanted = expected.compiler_sites(target) or frozenset()
    named = [(caller["caller"], f"{use['file']}:{use['line']}", use["attribution"]["kind"])
             for caller in answer.get("callers", []) for use in caller["uses"]]
    # In `xs.forEach(::target)` the inlined body calls `target`, and the docs promise a caller for it.
    sites = {site for _, site, _ in named} - (expected.references(target) - wanted)
    verdict = compare(is_complete(row), sites, wanted, answer.get("excluded_callback_calls", 0))
    if verdict.grade in (Grade.WRONG, Grade.WRONG_ROW):
        return verdict
    # The function that Kast names must own a JVM method that holds the call. `CALLBACK_INVOKER` names another function.
    strangers = tuple(f"{site} caller {caller}" for caller, site, kind in named
                      if kind in ("LEXICAL", "CALLBACK_IN_PLACE")
                      and not names_caller(caller, expected.names_at.get(site, frozenset())))
    if strangers:
        return Verdict(Grade.WRONG if is_complete(row) else Grade.WRONG_ROW, verdict.missing, strangers, "caller")
    listed = answer.get("source_uses", {})
    if not is_complete(row) and listed.get("type") == "LISTED":
        # `callers` promises to list each source use that has no caller.
        shown = sites | {f"{use['file']}:{use['line']}" for use in listed["uses"]}
        unlisted = tuple(sorted(wanted - shown))
        if unlisted:
            return Verdict(Grade.WRONG_ROW, unlisted, (), "source use not listed")
    return verdict


def nearest(expected: Expected, item: Record) -> Target | None:
    """The inventory row of a callee. Kast gives the first line of the declaration, with its annotations."""
    if item["signature"]["type"] == "PROPERTY":
        return None  # The inventory holds functions, and a property can have the name of one.
    rows = [t for t in expected.targets.values()
            if t.file == item["file"] and t.name == item["name"] and item["line"] <= t.line <= item["line"] + 12]
    return min(rows, key=lambda t: t.line, default=None)


def grade_callees(expected: Expected, row: Record) -> Verdict:
    caller, answer = expected.targets[row["id"]], row["answer"] or {}
    # A class file does not name the `equals` that `==` calls, so this grader leaves out calls of `equals`.
    found = {t.id for item in answer.get("items", []) if (t := nearest(expected, item)) and t.name != "equals"}
    # An overload has the same source name, so the function ends at the next header with that name.
    header = truth.header_pattern(caller.name)
    end = next((n for n, line in enumerate(expected.files[caller.file].split("\n"), 1)
                if n > caller.line and header.search(line)), sys.maxsize)

    def inside(site: str) -> bool:
        path, line = site.rsplit(":", 1)
        return path == caller.file and caller.line <= int(line) < end and caller.qualified in expected.names_at.get(site, ())

    wanted = {t.id for t in expected.targets.values() if t.name != "equals" and any(map(inside, t.sites))}
    return compare(is_complete(row), found, wanted, (answer.get("completeness") or {}).get("excluded_callback_calls", 0))


def grade_hierarchy(expected: Expected, row: Record) -> Verdict:
    answer, target = row["answer"] or {}, expected.targets.get(row["id"])
    if target is None:
        return compare(is_complete(row), [item_key(item) for item in answer.get("items", [])],
                       [type_key(expected, below) for below in types_below(expected, row["id"])])
    supers = row["relation"] == Relation.SUPERS.value
    wanted = overridden(expected, target) if supers else overriders(expected, target)
    found = [item_member(expected, item, frozenset(wanted)) for item in answer.get("items", [])]
    return compare(is_complete(row), *([f"{m.key} ({m.overload})" for m in members] for members in (found, wanted)))


def grade_dispatch(expected: Expected, row: Record) -> Verdict:
    target, answer = expected.targets[row["id"]], row["answer"] or {}
    family = {target.qualified, *(m.key for m in (*overridden(expected, target), *overriders(expected, target)))}
    rows = [t for t in expected.targets.values() if t.qualified in family and
            (t.qualified != target.qualified or t.id == target.id)]
    if {t.qualified for t in rows} != family or len(rows) != len(family):
        return Verdict(Grade.NOT_COMPLETE, note="NOT_GRADED: the inventory does not hold each function of the family")
    wanted = {site for t in rows for site in t.sites}
    return compare(is_complete(row), {f"{use['file']}:{use['line']}" for use in answer.get("uses", [])}, wanted)


def declaration_of(name: str) -> Mapping[str, re.Pattern[str]]:
    """The text of a declaration of the name, by the ending of the source file."""
    kotlin = re.compile(rf"\b(?:class|interface|object|typealias|fun|va[lr])\s+(?:<[^>\n]*>\s*)?(?:[\w.<>?, *]+\.)?"
                        rf"{re.escape(name)}\b")
    # A Java member has a type before its name, and `(`, `=`, `;` or `,` after it. A local variable has the same form.
    java = re.compile(rf"\b(?:class|interface|enum|record)\s+{re.escape(name)}\b"
                      rf"|(?<!\breturn)(?<!\bnew)(?<!\bthrow)(?<!\belse)(?<=[\w>\]])\s+{re.escape(name)}\s*(?:\[\s*\]\s*)?[(=;,]")
    return {"kt": kotlin, "kts": kotlin, "java": java}


def enum_entries(text: str) -> frozenset[str]:
    """The entries of each enum in a Kotlin or Java source."""
    found: set[str] = set()
    for header in re.finditer(r"\benum\s+(?:class\s+)?\w+[^{;=]*\{", text):
        depth, at = 0, header.end()
        for token in re.finditer(r"//[^\n]*|/\*.*?\*/|\"(?:\\.|[^\"\\\n])*\"|'(?:\\.|[^'\\\n])+'|@[\w.]+|\w+|[{(\[]|[})\]]|;", text[at:], re.DOTALL):
            word = token[0]
            if word in "{([":
                depth += 1
            elif word in "})]":
                depth -= 1
                if depth < 0:
                    break
            elif word == ";" and depth == 0:
                break
            elif depth == 0 and re.fullmatch(r"\w+", word):
                found.add(word)
    return frozenset(found)


def grade_absence(expected: Expected, row: Record) -> Verdict:
    """A complete `find` with no declaration is right when no source declares the name.

    An answer that names declarations makes no claim of absence. `TOO_MANY_DECLARATIONS` names them as `candidates`.
    """
    answer = row["answer"] or {}
    if answer.get("declarations") or answer.get("candidates"):
        return Verdict(Grade.DECLARED)
    if not is_complete(row):
        return Verdict(Grade.NOT_COMPLETE)
    header = declaration_of(row["id"])
    declared = tuple(sorted(path for path, text in expected.files.items()
                            if header[path.rsplit(".", 1)[1]].search(text) or row["id"] in enum_entries(text)))
    return Verdict(Grade.WRONG if declared else Grade.EXACT, declared)


def grade_boundary(expected: Expected, row: Record) -> Verdict:
    declares, uses = row["id"].split(" <- ")
    program, answer = expected.program, row["answer"] or {}
    owned = {name for name in program.main if program.module[name] == declares}
    wanted = {program.paths[name] for name in program.main if program.module[name] == uses and name in program.paths
              and program.types[name].named_types & owned}
    found = {item["file"] for item in answer.get("items", []) if "file" in item}
    if not is_complete(row):
        return Verdict(Grade.NOT_COMPLETE)
    # An import, a constant and a type argument leave no type in the class file, so Kast can name more files.
    missing = tuple(sorted(wanted - found))
    return Verdict(Grade.WRONG, missing) if missing else Verdict(Grade.EXACT, (), tuple(sorted(found - wanted)))


GRADERS: Mapping[Relation, Callable[[Expected, Record], Verdict]] = {
    Relation.CALLERS: grade_callers, Relation.CALLEES: grade_callees, Relation.IMPLEMENTATIONS: grade_hierarchy,
    Relation.SUPERS: grade_hierarchy, Relation.DISPATCH: grade_dispatch, Relation.ABSENCE: grade_absence,
    Relation.BOUNDARY: grade_boundary,
}


def observations(rows: Sequence[Mapping[str, object]]) -> str:
    """One row for each question. An answer that leaves out calls says so, thus it is not a complete list.

    A name that has a declaration is no question about an absent name, so it has no row.
    """

    def grade(value: Grade) -> str | None:
        match value:
            case Grade.EXACT:
                return "EXACT"
            case Grade.WRONG:
                return "WRONG"
            case Grade.WRONG_ROW:
                return "NOT_COMPLETE_WRONG_ROW"
            case Grade.NOT_COMPLETE | Grade.EXCLUDES_CALLS:
                return "NOT_COMPLETE"
            case Grade.DECLARED:
                return None

    graded = [(row, grade(Grade(row["grade"]))) for row in rows]
    return tsv(["id", "list", "grade"], [
        [f"{row['relation']}:{row['id']}", row["relation"], kept] for row, kept in graded if kept is not None
    ])


def command_report(arguments: argparse.Namespace) -> None:
    expected = load_expected(arguments)
    rows = []
    for row in read_ledger(Path(arguments.answers)):
        verdict = GRADERS[Relation(row["relation"])](expected, row)
        rows.append({"relation": row["relation"], "id": row["id"], "grade": verdict.grade.value,
                     "missing": list(verdict.missing), "extra": list(verdict.extra), "note": verdict.note,
                     "seconds": row["seconds"]})
    for relation in Relation:
        counts = Counter(row["grade"] for row in rows if row["relation"] == relation.value)
        if counts:
            print(f"{relation.value:16} " + "  ".join(f"{g.value}={counts[g.value]}" for g in Grade))
    if arguments.out:
        Path(arguments.out).write_text(json.dumps(rows, indent=1) + "\n", encoding="utf-8")
    if arguments.observations:
        planned = [f"{asked.relation.value}:{asked.id}" for relation in Relation for asked in questions(expected, relation)]
        require_planned([f"{row['relation']}:{row['id']}" for row in rows], planned)
        arguments.observations.write_text(observations(rows), encoding="utf-8")


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(required=True)
    for name, run in (("ask", command_ask), ("report", command_report)):
        command = commands.add_parser(name)
        command.set_defaults(run=run)
        for flag in ("--inventory", "--frozen", "--checkout"):
            command.add_argument(flag, required=True)
        if run is command_ask:
            command.add_argument("--relation", action="append", required=True, choices=[r.value for r in Relation])
            command.add_argument("--kast", default="kast")
            command.add_argument("--jobs", type=int, default=2)
            command.add_argument("--timeout", type=float, default=300)
            command.add_argument("--out", required=True)
        else:
            command.add_argument("--answers", required=True)
            command.add_argument("--out")
            command.add_argument("--observations", type=Path, help="the rows for `mise run evidence accept lists-accuracy`")
    arguments = parser.parse_args(argv)
    arguments.run(arguments)


if __name__ == "__main__":
    main(sys.argv[1:])
