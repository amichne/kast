"""Compute the exact call sites of Kotlin declarations from compiled bytecode.

The oracle reads only `javap -c -l -p -s` output and source line counts. It never asks Kast,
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
    r"^\s*(\d+): invoke\w+\s+#\d+\s+// (?:Interface)?Method (?:(\S+)\.)?([^.:\s]+):(\S+)"
)
_LINE = re.compile(r"^\s*line (\d+): (\d+)")
_DESCRIPTOR = re.compile(r"^\s*descriptor: (\S+)")
_METHOD = re.compile(r"^  \S.*\(.*\).*;$|^  \S.*\);$")
_METHOD_NAME = re.compile(r"([\w$<>-]+)\(")
_VOID_METHOD_NAME = re.compile(r"\bvoid (.+)\([^()]*\)(?: throws [^;]+)?;$")
_CLASS = re.compile(
    r"^(?:public |private |protected |final |abstract |static |synchronized |"
    r"native |strictfp |synthetic |bridge |varargs )*(?:class|interface|enum) (\S+)"
    r"(?: extends ([^{]+?))?(?: implements ([^{]+?))? ?\{"
)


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
    """A method with code, its source file, its source lines, and the methods it invokes by line."""

    identity: MethodId
    path: str
    lines: tuple[int, ...]
    calls: tuple[tuple[MethodId, int], ...]


@dataclass(frozen=True)
class Declaration:
    name: str
    file: str
    first: int
    last: int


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


def _read(output: str) -> tuple[list[_Draft], dict[str, list[str]]]:
    drafts: list[_Draft] = []
    parents: dict[str, list[str]] = {}
    source: str | None = None
    owner: str | None = None
    current: _Draft | None = None
    for raw in output.splitlines():
        if raw.startswith("Compiled from"):
            source = raw.split('"')[1]
            continue
        if header := _CLASS.match(raw):
            owner = _class_name(header.group(1))
            parents[owner] = [
                _class_name(part)
                for group in (header.group(2), header.group(3))
                if group
                for part in group.split(",")
            ]
            current = None
            continue
        if owner is not None and _METHOD.match(raw):
            # Kotlin backtick-named JUnit methods may contain spaces and punctuation.
            name = _VOID_METHOD_NAME.search(raw) or _METHOD_NAME.search(raw)
            current = _Draft(owner, name.group(1) if name else "?", source)
            drafts.append(current)
            continue
        if current is None:
            continue
        if (descriptor := _DESCRIPTOR.match(raw)) and current.descriptor is None:
            current.descriptor = descriptor.group(1)
        elif invoke := _INVOKE.match(raw):
            target = MethodId(invoke.group(2) or current.owner, invoke.group(3), invoke.group(4))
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
    drafts, parents = _read(output)
    declared = {
        MethodId(draft.owner, draft.name, draft.descriptor)
        for draft in drafts
        if draft.descriptor is not None
    }
    resolve = _resolver(declared, parents)
    counts: dict[str, int] = {}
    methods: list[JvmMethod] = []
    for draft in drafts:
        if draft.name == "?" or draft.descriptor is None or draft.source is None:
            continue
        package = draft.owner.rsplit("/", 1)[0] if "/" in draft.owner else ""
        path = "/".join(part for part in (source_root, package, draft.source) if part)
        if path not in counts:
            counts[path] = line_count(path)
        table = sorted(draft.table)
        calls: list[tuple[MethodId, int]] = []
        for offset, target in draft.invokes:
            mapped = [line for code, line in table if code <= offset]
            if mapped and mapped[-1] <= counts[path]:
                calls.append((resolve(target), mapped[-1]))
        methods.append(
            JvmMethod(
                MethodId(draft.owner, draft.name, draft.descriptor),
                path,
                tuple(line for _, line in table),
                tuple(calls),
            )
        )
    return methods


def jvm_methods(
    declaration: Declaration, methods: Iterable[JvmMethod], module: str
) -> list[JvmMethod]:
    """Methods compiled from the declaration: same file and name, first line inside its range.

    The name may carry the `$default` bridge, the `$module` suffix of an `internal` member, or a
    `-hash` suffix of a mangled signature. `outer$local` is another function, so a `$` suffix
    other than the module's does not match.
    """
    suffixes = rf"\$default|\${re.escape(module)}|-[A-Za-z0-9_]+"
    pattern = re.compile(rf"^{re.escape(declaration.name)}(?:{suffixes})?$")
    return [
        method
        for method in methods
        if method.path == declaration.file
        and method.lines
        and pattern.match(method.identity.name)
        and "$lambda" not in method.identity.name
        and declaration.first <= min(method.lines) <= declaration.last
    ]


def oracle_sites(declaration: Declaration, methods: Sequence[JvmMethod], module: str) -> set[Site]:
    """Call sites of the declaration's JVM methods.

    Calls from its own `$default` bridge forward the call already counted at the caller.
    Synthetic `access$` accessors carry the class header line, not a source call site, so a call
    that the compiler routes through one is not credited.
    """
    targets = jvm_methods(declaration, methods, module)
    identities = {method.identity for method in targets}
    bridges = {method.identity for method in targets if method.identity.name.endswith("$default")}
    return {
        Site(method.path, line)
        for method in methods
        if method.identity not in bridges and not method.identity.name.startswith("access$")
        for target, line in method.calls
        if target in identities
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


def _declarations(path: Path) -> list[Declaration]:
    rows: object = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(rows, list):
        raise SystemExit("DECLARATIONS.json must be a list")
    declarations: list[Declaration] = []
    for row in cast(list[object], rows):
        match row:
            case {"name": str(name), "file": str(file), "first": int(first), "last": int(last)}:
                declarations.append(Declaration(name, file, first, last))
            case _:
                raise SystemExit(f"Each declaration needs name, file, first and last: {row!r}")
    return declarations


def main(arguments: Sequence[str]) -> None:
    if len(arguments) != 6 or arguments[0] != "sites":
        raise SystemExit(__doc__)
    checkout, module = Path(arguments[1]), arguments[4]
    methods = parse_javap(javap(checkout / arguments[2]), arguments[3], _line_counter(checkout))
    report = [
        {
            "name": declaration.name,
            "file": declaration.file,
            "first": declaration.first,
            "jvmMethods": [
                vars(identity)
                for identity in sorted(
                    {method.identity for method in jvm_methods(declaration, methods, module)}
                )
            ],
            "callSites": [str(site) for site in sorted(oracle_sites(declaration, methods, module))],
        }
        for declaration in _declarations(Path(arguments[5]))
    ]
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main(sys.argv[1:])
