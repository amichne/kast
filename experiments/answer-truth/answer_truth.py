"""List the functions of one compiled module with the calls that the bytecode holds, and read an answer of Kast.

The call sites come from compiled bytecode through `callsite_oracle.py`, never from Kast. `compiler_oracle.py` and
`closure_oracle.py` select their declarations from this inventory and read each Kast answer with `read_answer`.

Usage:
  python answer_truth.py inventory --checkout DIR --module-dir core/core --kotlin-module NAME \\
      [--source-set SET ...] --repository URL --revision SHA --out INVENTORY.json

Each source set's classes are read from MODULE_DIR/build/classes/kotlin/SET and, when present,
MODULE_DIR/build/classes/java/SET; their sources from MODULE_DIR/src/SET/kotlin or MODULE_DIR/src/SET/java.
Build them before `inventory`. `inventory` also reads the main classes of every other built module of the
checkout, which the same build produces for the module's dependencies, and records their directories.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter
from collections.abc import Callable, Iterable, Mapping, Sequence
from dataclasses import asdict, dataclass
from enum import Enum
from pathlib import Path
from typing import cast

from callsite_oracle import (
    LOCATED,
    Declaration,
    JvmMethod,
    SourceMap,
    class_source_map,
    javap,
    line_reader,
    parse_javap_sets,
    report_row,
)

RECIPE = Path(__file__).resolve().parents[2] / "agent-tools/skills/kast/scripts/kast-recipe"
SOURCE_SETS = ("main", "test", "testFixtures")


class Stratum(Enum):
    """The case strata. A name shared by three or more declarations outranks the site count."""

    ZERO = "zero"
    FEW = "few"
    MANY = "many"
    SHARED = "shared"


def stratum_of(site_count: int, sharing: int) -> Stratum:
    if sharing >= 3:
        return Stratum.SHARED
    if site_count == 0:
        return Stratum.ZERO
    if site_count <= 5:
        return Stratum.FEW
    return Stratum.MANY


class Exclusion(Enum):
    """Why a compiled method is not a case. Each is a limit of the bytecode oracle, not of Kast."""

    SYNTHETIC = "SYNTHETIC"  # constructors, bridges, lambdas, accessors, local functions, backticked names
    LOCAL_CLASS = "LOCAL_CLASS"  # a member of an anonymous or local class
    DEFAULT_IMPLS = "DEFAULT_IMPLS"  # an interface body compiled into $DefaultImpls; calls target the interface
    NO_SOURCE = "NO_SOURCE"  # the class's source file was not found
    NO_HEADER = "NO_HEADER"  # no `fun NAME(` header in source: accessors, generated members, @JvmName
    BRIDGE = "BRIDGE"  # one line that does not name the method: a compiler bridge on a class header
    # An overridable function with a $default bridge: a call that the compiler resolves to one override
    # compiles to the bridge of the declaration that holds the defaults, so bytecode cannot tell them apart.
    DEFAULT_DISPATCH = "DEFAULT_DISPATCH"
    INLINE = "INLINE"  # calls to an inline function leave no invoke instruction
    TAILREC = "TAILREC"  # a tail-recursive self-call is compiled to a loop
    NOT_LOCATED = "NOT_LOCATED"  # the oracle could not place the declaration's JVM methods
    AMBIGUOUS_BODILESS = "AMBIGUOUS_BODILESS"  # several bodiless members share the file and name


_PLAIN_NAME = re.compile(r"[A-Za-z_][A-Za-z0-9_]*(?:-[A-Za-z0-9_]+)?")
_MODIFIER_LINE = re.compile(
    r"^\s*(?:@\S+(?:\(.*\))?\s*|(?:public|private|internal|protected|inline|override|suspend|operator"
    r"|infix|tailrec|open|final|abstract|actual|external)\s+)+$"
)
_HEADER_SEARCH_LINES = 60


def header_pattern(name: str) -> re.Pattern[str]:
    """A Kotlin function header that declares `name`, with optional type parameters and receiver."""
    return re.compile(rf"\bfun\b[^=(]*?[\s.]`?{re.escape(name)}`?\s*\(")


def find_header(lines: Sequence[str], name: str, first_code_line: int) -> int | None:
    """The nearest line at or above the first line of code that declares `name`, 1-based."""
    pattern = header_pattern(name)
    for line in range(first_code_line, max(0, first_code_line - _HEADER_SEARCH_LINES), -1):
        if 0 < line <= len(lines) and pattern.search(lines[line - 1]):
            return line
    return None


def modifiers(lines: Sequence[str], header: int) -> set[str]:
    """Modifier words on the header line before `fun`, and on modifier-only lines directly above it."""
    text = lines[header - 1].split("fun", 1)[0]
    line = header - 1
    while line >= 1 and _MODIFIER_LINE.match(lines[line - 1]):
        text += " " + lines[line - 1]
        line -= 1
    return set(re.findall(r"\b[a-z]+\b", re.sub(r"@\S+(?:\(.*?\))?", " ", text)))


@dataclass(frozen=True)
class Candidate:
    """One located source function with its oracle call sites."""

    name: str
    file: str
    line: int
    last: int
    owner: str
    bodiless: bool
    sites: tuple[str, ...]

    @property
    def id(self) -> str:
        return f"{self.file}:{self.line}:{self.name}"


def _source_index(checkout: Path, roots: Iterable[str]) -> Callable[[str, str, str], str | None]:
    """Find a class's source by file name when its directory does not match its package.

    Only the sources of the module that owns the class's source root are searched: a class of one
    module is never compiled from another module's file.
    """
    by_name: dict[str, list[str]] = {}
    for root in roots:
        for path in sorted((checkout / root).rglob("*")):
            if path.suffix in (".kt", ".java"):
                by_name.setdefault(path.name, []).append(str(path.relative_to(checkout)))

    def find(package: str, file: str, root: str) -> str | None:
        module = root.split("/src/", 1)[0] + "/src/"
        matches = [match for match in by_name.get(file, []) if match.startswith(module)]
        if len(matches) == 1:
            return matches[0]
        declared = f"package {package.replace('/', '.')}"
        holding = [
            match
            for match in matches
            if declared in (checkout / match).read_text(encoding="utf-8").splitlines()
        ]
        return holding[0] if len(holding) == 1 else None

    return find


def inventory(
    methods: Sequence[JvmMethod],
    source: Callable[[str], Sequence[str]],
    module: str,
    line_text: Callable[[str, int], str],
    module_dir: str | None = None,
) -> tuple[list[Candidate], Counter[str], Counter[str]]:
    """Every source function the oracle can answer, the exclusion counts, and the declarations per name.

    With `module_dir`, methods of other modules complete the program but are never candidates,
    and only call sites inside `module_dir` count.
    """
    excluded: Counter[str] = Counter()
    inside = (lambda path: path.startswith(f"{module_dir}/")) if module_dir else (lambda path: True)
    defaults = {
        method.identity.name.split("$", 1)[0]
        for method in methods
        if method.identity.name.endswith("$default") and inside(method.path)
    }
    drafts: dict[tuple[str, int, str], Declaration] = {}
    bodiless_seen: dict[tuple[str, str], list[JvmMethod]] = {}
    for method in methods:
        if not inside(method.path):
            continue
        name, owner = method.identity.name, method.identity.owner
        if not _PLAIN_NAME.fullmatch(name):
            excluded[Exclusion.SYNTHETIC.value] += 1
            continue
        if re.search(r"\$\d", owner):
            excluded[Exclusion.LOCAL_CLASS.value] += 1
            continue
        if owner.endswith("$DefaultImpls"):
            excluded[Exclusion.DEFAULT_IMPLS.value] += 1
            continue
        lines = source(method.path)
        if not lines:
            excluded[Exclusion.NO_SOURCE.value] += 1
            continue
        base = name.split("-", 1)[0]
        if not method.lines:
            bodiless_seen.setdefault((method.path, base), []).append(method)
            continue
        own_lines = {line for line in method.lines if line <= len(lines)}
        if len(own_lines) == 1 and not re.search(rf"(?<![\w$]){re.escape(base)}(?![\w$])", lines[min(own_lines) - 1]):
            excluded[Exclusion.BRIDGE.value] += 1
            continue
        header = find_header(lines, base, min(method.lines))
        if header is None:
            excluded[Exclusion.NO_HEADER.value] += 1
            continue
        words = modifiers(lines, header)
        if base in defaults and words & {"override", "open", "abstract"}:
            excluded[Exclusion.DEFAULT_DISPATCH.value] += 1
            continue
        if "inline" in words:
            excluded[Exclusion.INLINE.value] += 1
            continue
        if "tailrec" in words:
            excluded[Exclusion.TAILREC.value] += 1
            continue
        key = (method.path, header, base)
        previous = drafts.get(key)
        # Lines past the end of the file are SMAP ranges of inlined library code, not this body.
        own = [line for line in method.lines if line <= len(lines)]
        last = max(own) if previous is None else max(previous.last, max(own))
        drafts[key] = Declaration(base, method.path, header, last, owner)
    bodiless: dict[tuple[str, int, str], Declaration] = {}
    for (path, base), found in bodiless_seen.items():
        lines = source(path)
        pattern = header_pattern(base)
        headers = [number for number, text in enumerate(lines, 1) if pattern.search(text)]
        owners = {method.identity.owner for method in found}
        placed = [header for header in headers if (path, header, base) not in drafts]
        if not placed:
            # Generated members, such as a data class's `copy`, have neither a line table nor a header.
            excluded[Exclusion.NO_HEADER.value] += len(found)
            continue
        if len(found) != 1 or len(owners) != 1 or len(placed) != 1:
            excluded[Exclusion.AMBIGUOUS_BODILESS.value] += len(found)
            continue
        if base in defaults:
            excluded[Exclusion.DEFAULT_DISPATCH.value] += len(found)
            continue
        bodiless[(path, placed[0], base)] = Declaration(base, path, placed[0], placed[0], owners.pop())
    sharing = Counter(base for _, _, base in [*drafts, *bodiless])
    candidates: list[Candidate] = []
    for key, declaration in sorted({**drafts, **bodiless}.items()):
        row = report_row(declaration, methods, module, line_text)
        if row["status"] != LOCATED:
            excluded[Exclusion.NOT_LOCATED.value] += 1
            continue
        sites = tuple(site for site in cast(list[str], row["callSites"]) if inside(site))
        candidates.append(
            Candidate(
                declaration.name,
                declaration.file,
                declaration.first,
                declaration.last,
                declaration.owner or "",
                key in bodiless,
                sites,
            )
        )
    return candidates, excluded, sharing


@dataclass(frozen=True)
class Answer:
    """Kast's answer to one case, read from the recipe's stdout and exit status."""

    complete: bool
    sites: frozenset[str] | None
    rejection: str | None


_COMPLETE_SUMMARY = {"state": "COMPLETE", "failures": 0, "omissions": 0, "gaps": []}


def proves_complete(completeness: object) -> bool:
    if not isinstance(completeness, dict):
        return False
    fields = cast(dict[str, object], completeness)
    return all(fields.get(key) == value for key, value in _COMPLETE_SUMMARY.items())


def rejection_reason(document: Mapping[str, object]) -> str:
    """The reason a recipe or Kast document gives for refusing, as one token."""
    if document.get("type") == "RECIPE_REJECTED":
        return f"recipe:{document.get('failure')}"
    inner = document.get("document")
    if isinstance(inner, dict):
        rejection = cast(dict[str, object], inner).get("rejection")
        if isinstance(rejection, dict):
            fields = cast(dict[str, object], rejection)
            reason = fields.get("reason")
            return f"kast:{fields.get('type')}" + (f":{reason}" if reason else "")
        fields = cast(dict[str, object], inner)
        if fields.get("status") == "REJECTED" and fields.get("reason"):
            return f"kast:{fields.get('operation')}:{fields.get('reason')}"
    return f"unrecognized:{document.get('type')}"


def read_answer(exit_code: int, stdout: str) -> Answer:
    try:
        document = json.loads(stdout.strip().splitlines()[-1]) if stdout.strip() else None
    except json.JSONDecodeError:
        document = None
    if not isinstance(document, dict):
        return Answer(False, None, f"unparseable:exit-{exit_code}")
    fields = cast(dict[str, object], document)
    if exit_code != 0 or "uses" not in fields:
        return Answer(False, None, rejection_reason(fields))
    sites = cast(list[dict[str, object]], fields["uses"])
    return Answer(
        proves_complete(fields.get("completeness")),
        frozenset(f"{site['file']}:{site['line']}" for site in sites),
        None,
    )


def _load(path: Path) -> dict[str, object]:
    return cast(dict[str, object], json.loads(path.read_text(encoding="utf-8")))


def _write(path: Path, value: object) -> None:
    path.write_text(json.dumps(value, indent=1) + "\n", encoding="utf-8")


def _recipe_command(recipe: Path, *arguments: str) -> list[str]:
    return ["sh", str(recipe), *arguments, "--json"]


def dependency_classes(checkout: Path, module_dir: str) -> list[tuple[Path, str]]:
    """The main class directories of the checkout's other built modules, each with its source root.

    A class in another module can inherit a declaration of this module, and the compiler can give
    it a forwarder for that declaration. These classes complete the type hierarchy; none of them
    is a candidate and none of their calls is a call site of this module.
    """
    found: list[tuple[Path, str]] = []
    for classes in sorted(checkout.glob("**/build/classes/*/main")):
        parts = classes.relative_to(checkout).parts
        owner = "/".join(parts[: len(parts) - 4])
        if owner and owner != module_dir and "build" not in parts[: len(parts) - 4] and not owner.startswith("."):
            found.append((classes, f"{owner}/src/main/{parts[-2]}"))
    return found


def module_methods(
    checkout: Path, module_dir: str, source_sets: Sequence[str], whole_program: bool = False
) -> tuple[list[JvmMethod], Callable[[str], list[str]]]:
    """The compiled methods of a module's source sets, and a reader of its source lines.

    With `whole_program`, the result also holds the methods of the checkout's other built modules,
    so that calls through their classes resolve, and each invoke in an inlined range is placed
    through its class's Kotlin source map. Callers keep only this module's candidates and sites.
    """
    roots: list[str] = []
    outputs: list[tuple[str, str]] = []
    directories: list[Path] = []
    for source_set in source_sets:
        classes = checkout / module_dir / "build/classes/kotlin" / source_set
        if not classes.is_dir():
            raise SystemExit(f"MISSING_CLASSES: build {classes} before the inventory")
        root = f"{module_dir}/src/{source_set}/kotlin"
        roots.extend([root, f"{module_dir}/src/{source_set}/java"])
        outputs.append((javap(classes), root))
        directories.append(classes)
        # Java sources compile separately; their calls into Kotlin are call sites too.
        java_classes = checkout / module_dir / "build/classes/java" / source_set
        if java_classes.is_dir() and any(java_classes.rglob("*.class")):
            outputs.append((javap(java_classes), f"{module_dir}/src/{source_set}/java"))
    if whole_program:
        for classes, root in dependency_classes(checkout, module_dir):
            if any(classes.rglob("*.class")):
                outputs.append((javap(classes), root))
                roots.append(root)
                directories.append(classes)
    files: dict[str, list[str]] = {}

    def source(path: str) -> list[str]:
        if path not in files:
            file = checkout / path
            files[path] = file.read_text(encoding="utf-8").splitlines() if file.is_file() else []
        return files[path]

    maps: dict[str, SourceMap | None] = {}

    def source_map(owner: str) -> SourceMap | None:
        if owner not in maps:
            files_found = [directory / f"{owner}.class" for directory in directories]
            present = [file for file in files_found if file.is_file()]
            # A class name present in two directories has no single map; place nothing through it.
            maps[owner] = class_source_map(present[0]) if len(present) == 1 else None
        return maps[owner]

    methods = parse_javap_sets(
        outputs,
        lambda path: len(source(path)),
        _source_index(checkout, roots),
        source_map if whole_program else None,
    )
    return methods, source


def command_inventory(arguments: argparse.Namespace) -> None:
    checkout = Path(arguments.checkout).resolve()
    module_dir = arguments.module_dir.strip("/")
    methods, source = module_methods(checkout, module_dir, arguments.source_set or SOURCE_SETS, whole_program=True)
    candidates, excluded, sharing = inventory(
        methods, source, arguments.kotlin_module, line_reader(checkout), module_dir
    )
    rows = [
        {
            **asdict(candidate),
            "id": candidate.id,
            "sharing": sharing[candidate.name],
            "stratum": stratum_of(len(candidate.sites), sharing[candidate.name]).value,
        }
        for candidate in candidates
    ]
    _write(
        Path(arguments.out),
        {
            "schema": 1,
            "workspace": {
                "repository": arguments.repository,
                "revision": arguments.revision,
                "module_dir": module_dir,
                "kotlin_module": arguments.kotlin_module,
                "source_sets": list(arguments.source_set or SOURCE_SETS),
            },
            # Other modules' classes that completed the type hierarchy; they add no candidates or sites.
            "dependency_classes": [
                str(classes.relative_to(checkout))
                for classes, _ in dependency_classes(checkout, module_dir)
                if any(classes.rglob("*.class"))
            ],
            "excluded": dict(sorted(excluded.items())),
            "strata": dict(sorted(Counter(str(row["stratum"]) for row in rows).items())),
            "candidates": rows,
        },
    )


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    build = parser.add_subparsers(dest="command", required=True).add_parser("inventory")
    build.add_argument("--checkout", required=True)
    build.add_argument("--module-dir", required=True)
    build.add_argument("--kotlin-module", required=True)
    build.add_argument("--source-set", action="append")
    build.add_argument("--repository", required=True)
    build.add_argument("--revision", required=True)
    build.add_argument("--out", required=True)
    command_inventory(parser.parse_args(argv))


if __name__ == "__main__":
    main(sys.argv[1:])
