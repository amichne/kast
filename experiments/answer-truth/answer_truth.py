"""Ask Kast fixed questions and score each answer against expected values that never came from Kast.

The expected call sites come from compiled bytecode through `callsite_oracle.py`. The case list
is drawn from the same bytecode with a fixed seed. Kast is called only by `run` and `affected`.

Usage:
  python answer_truth.py inventory --checkout DIR --module-dir core/core --kotlin-module NAME \\
      [--source-set SET ...] --repository URL --revision SHA --out INVENTORY.json
  python answer_truth.py sample --inventory INVENTORY.json --seed N --per-stratum K --out CASES.json
  python answer_truth.py run --cases CASES.json --checkout DIR [--recipe PATH] [--jobs N] --out LEDGER.jsonl
  python answer_truth.py report --cases CASES.json --ledger LEDGER.jsonl
  python answer_truth.py affected --cases CASES.json --checkout DIR [--recipe PATH] [--diffs N] \\
      [--seed N] [--timing-declarations K] --out LEDGER.jsonl
  python answer_truth.py affected-report --ledger LEDGER.jsonl

Each source set's classes are read from MODULE_DIR/build/classes/kotlin/SET and, when present,
MODULE_DIR/build/classes/java/SET; their sources from MODULE_DIR/src/SET/kotlin or MODULE_DIR/src/SET/java.
Build them before `inventory`. `inventory` also reads the main classes of every other built module of the
checkout, which the same build produces for the module's dependencies, and records their directories.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import random
import re
import subprocess
import sys
import time
from collections import Counter
from collections.abc import Callable, Iterable, Mapping, Sequence
from concurrent.futures import ThreadPoolExecutor
from dataclasses import asdict, dataclass
from enum import Enum
from pathlib import Path
from typing import cast

_ORACLE_DIRECTORY = Path(__file__).resolve().parent.parent / "natural-tasks"
sys.path.insert(0, str(_ORACLE_DIRECTORY))

from callsite_oracle import (  # noqa: E402
    LOCATED,
    Declaration,
    JvmMethod,
    SourceMap,
    javap,
    class_source_map,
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


def sample(
    candidates: Sequence[Mapping[str, object]], seed: int, per_stratum: int
) -> list[Mapping[str, object]]:
    """Up to `per_stratum` candidates from each stratum, by a seeded draw over the sorted ids."""
    chosen: list[Mapping[str, object]] = []
    generator = random.Random(seed)
    for stratum in Stratum:
        members = sorted(
            (row for row in candidates if row["stratum"] == stratum.value), key=lambda row: str(row["id"])
        )
        picked = members if len(members) <= per_stratum else generator.sample(members, per_stratum)
        chosen.extend(sorted(picked, key=lambda row: str(row["id"])))
    return chosen


class Outcome(Enum):
    EXACT_COMPLETE = "EXACT_COMPLETE"
    EXACT_QUALIFIED = "EXACT_QUALIFIED"
    WRONG_COMPLETE = "WRONG_COMPLETE"
    WRONG_QUALIFIED = "WRONG_QUALIFIED"
    REJECTED = "REJECTED"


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


# A bytecode line may sit up to this many lines from the name it calls, in a multi-line expression.
ATTRIBUTION_DISTANCE = 3


def reconcile(
    expected: frozenset[str], found: frozenset[str], name: str, line_text: Callable[[str, int], str]
) -> tuple[frozenset[str], int]:
    """Kast's sites with bytecode attribution drift undone, and the number of pairs undone.

    The compiler can credit a call in a multi-line expression to a neighbouring line. A missing
    expected line that does not name the function, paired with an unexpected Kast line in the same
    file that does, at most ATTRIBUTION_DISTANCE lines away, is one call seen from two sides.
    """
    word = re.compile(rf"(?<![\w$]){re.escape(name)}(?![\w$])")
    missing = sorted(expected - found)
    extra = set(found - expected)
    replaced: dict[str, str] = {}
    for site in missing:
        path, line = site.rsplit(":", 1)
        if word.search(line_text(path, int(line))):
            continue
        near = sorted(
            (abs(int(other.rsplit(":", 1)[1]) - int(line)), other)
            for other in extra
            if other.rsplit(":", 1)[0] == path
            and abs(int(other.rsplit(":", 1)[1]) - int(line)) <= ATTRIBUTION_DISTANCE
            and word.search(line_text(path, int(other.rsplit(":", 1)[1])))
        )
        if near:
            other = near[0][1]
            extra.discard(other)
            replaced[other] = site
    return frozenset(replaced.get(site, site) for site in found), len(replaced)


def classify(answer: Answer, expected: frozenset[str]) -> Outcome:
    if answer.sites is None:
        return Outcome.REJECTED
    exact = answer.sites == expected
    if answer.complete:
        return Outcome.EXACT_COMPLETE if exact else Outcome.WRONG_COMPLETE
    return Outcome.EXACT_QUALIFIED if exact else Outcome.WRONG_QUALIFIED


def _load(path: Path) -> dict[str, object]:
    return cast(dict[str, object], json.loads(path.read_text(encoding="utf-8")))


def _write(path: Path, value: object) -> None:
    path.write_text(json.dumps(value, indent=1) + "\n", encoding="utf-8")


def _recipe_command(recipe: Path, *arguments: str) -> list[str]:
    return ["sh", str(recipe), *arguments, "--json"]


def _run_recipe(recipe: Path, checkout: Path, arguments: Sequence[str]) -> tuple[int, str, float]:
    started = time.monotonic()
    completed = subprocess.run(
        _recipe_command(recipe, *arguments),
        cwd=checkout,
        capture_output=True,
        text=True,
        timeout=900,
        env={**os.environ, "KAST_RECIPE_KAST": os.environ.get("KAST_RECIPE_KAST", "kast")},
    )
    return completed.returncode, completed.stdout, time.monotonic() - started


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


def command_sample(arguments: argparse.Namespace) -> None:
    document = _load(Path(arguments.inventory))
    candidates = cast(list[dict[str, object]], document["candidates"])
    cases = sample(candidates, arguments.seed, arguments.per_stratum)
    digest = hashlib.sha256(json.dumps(cases, sort_keys=True).encode()).hexdigest()
    _write(
        Path(arguments.out),
        {
            "schema": 1,
            "workspace": document["workspace"],
            "seed": arguments.seed,
            "per_stratum": arguments.per_stratum,
            "inventory": {"excluded": document["excluded"], "strata": document["strata"]},
            "digest": digest,
            "cases": cases,
        },
    )


def _frozen_cases(path: Path) -> tuple[dict[str, object], list[dict[str, object]]]:
    document = _load(path)
    cases = cast(list[dict[str, object]], document["cases"])
    digest = hashlib.sha256(json.dumps(cases, sort_keys=True).encode()).hexdigest()
    if digest != document["digest"]:
        raise SystemExit(f"CASES_CHANGED: {path} no longer matches its recorded digest")
    return document, cases


def command_run(arguments: argparse.Namespace) -> None:
    document, cases = _frozen_cases(Path(arguments.cases))
    workspace = cast(dict[str, object], document["workspace"])
    checkout, recipe = Path(arguments.checkout).resolve(), Path(arguments.recipe).resolve()
    line_text = line_reader(checkout)

    def ask(case: dict[str, object]) -> dict[str, object]:
        exit_code, stdout, elapsed = _run_recipe(
            recipe,
            checkout,
            [
                "uses",
                "--name", str(case["name"]),
                "--file", str(case["file"]),
                "--line", str(case["line"]),
                "--relation-in", str(workspace["module_dir"]),
            ],
        )
        answer = read_answer(exit_code, stdout)
        expected = frozenset(cast(list[str], case["sites"]))
        reconciled = 0
        if answer.sites is not None:
            sites, reconciled = reconcile(expected, answer.sites, str(case["name"]), line_text)
            answer = Answer(answer.complete, sites, answer.rejection)
        outcome = classify(answer, expected)
        found = answer.sites or frozenset()
        return {
            "id": case["id"],
            "stratum": case["stratum"],
            "outcome": outcome.value,
            "rejection": answer.rejection,
            "missing": sorted(expected - found) if answer.sites is not None else None,
            "extra": sorted(found - expected) if answer.sites is not None else None,
            "reconciled": reconciled,
            "seconds": round(elapsed, 3),
            "bytes": len(stdout.encode()),
            # Raw output of every answer that is not exact and complete, bounded, for adjudication.
            "stdout": None if outcome is Outcome.EXACT_COMPLETE else stdout[:4096],
        }

    with ThreadPoolExecutor(arguments.jobs) as pool, Path(arguments.out).open("w", encoding="utf-8") as ledger:
        for row in pool.map(ask, cases):
            ledger.write(json.dumps(row) + "\n")
            ledger.flush()


def _percentile(values: Sequence[float], fraction: float) -> float:
    ordered = sorted(values)
    if not ordered:
        return 0.0
    return ordered[min(len(ordered) - 1, max(0, round(fraction * (len(ordered) - 1))))]


def summarize(rows: Sequence[Mapping[str, object]]) -> dict[str, object]:
    seconds = [float(cast(float, row["seconds"])) for row in rows]
    sizes = [float(cast(int, row["bytes"])) for row in rows]
    outcomes = Counter(str(row["outcome"]) for row in rows)
    by_stratum: dict[str, dict[str, int]] = {}
    for row in rows:
        stratum = by_stratum.setdefault(str(row["stratum"]), {})
        stratum[str(row["outcome"])] = stratum.get(str(row["outcome"]), 0) + 1
    return {
        "cases": len(rows),
        "outcomes": {outcome.value: outcomes.get(outcome.value, 0) for outcome in Outcome},
        "exact_complete_share": round(outcomes.get(Outcome.EXACT_COMPLETE.value, 0) / max(1, len(rows)), 4),
        "by_stratum": dict(sorted(by_stratum.items())),
        "rejections": dict(Counter(str(row["rejection"]) for row in rows if row["rejection"]).most_common()),
        "reconciled_sites": sum(int(cast(int, row.get("reconciled", 0))) for row in rows),
        "seconds": {"p50": _percentile(seconds, 0.5), "p95": _percentile(seconds, 0.95), "total": round(sum(seconds), 1)},
        "bytes": {"p50": _percentile(sizes, 0.5), "p95": _percentile(sizes, 0.95), "total": int(sum(sizes))},
        "wrong": [
            {key: row[key] for key in ("id", "outcome", "missing", "extra")}
            for row in rows
            if str(row["outcome"]).startswith("WRONG")
        ],
    }


def _ledger(path: Path) -> list[dict[str, object]]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def command_report(arguments: argparse.Namespace) -> None:
    print(json.dumps(summarize(_ledger(Path(arguments.ledger))), indent=1))


# Step 2: diffs that insert one comment line into a function body. The bytecode does not change,
# so the oracle's sites, shifted below each insertion, are the expected uses.
PROBE = "// answer-truth probe: this comment changes no bytecode"


def insertion_line(lines: Sequence[str], header: int, last: int) -> int | None:
    """The line after which a comment lands inside the body: the first line from the header that opens a block."""
    for line in range(header, min(last, len(lines)) + 1):
        if lines[line - 1].rstrip().endswith("{") and line < last:
            return line
    return None


def shifted(site: str, insertions: Mapping[str, Sequence[int]]) -> str:
    """A `path:line` site after comment lines are inserted after the given lines of its file."""
    path, line = site.rsplit(":", 1)
    number = int(line)
    return f"{path}:{number + sum(1 for after in insertions.get(path, ()) if after < number)}"


@dataclass(frozen=True)
class Probe:
    case_id: str
    name: str
    file: str
    header: int
    after: int
    sites: tuple[str, ...]


def probes_for(cases: Sequence[Mapping[str, object]], source: Callable[[str], Sequence[str]]) -> list[Probe]:
    found: list[Probe] = []
    for case in cases:
        if case.get("bodiless"):
            continue
        file, header, last = str(case["file"]), int(cast(int, case["line"])), int(cast(int, case["last"]))
        after = insertion_line(source(file), header, last)
        if after is not None:
            sites = tuple(cast(list[str], case["sites"]))
            found.append(Probe(str(case["id"]), str(case["name"]), file, header, after, sites))
    return found


def unshifted(site: str, insertions: Mapping[str, Sequence[int]]) -> str:
    """The `path:line` site before the insertions. No site is on an inserted comment."""
    path, line = site.rsplit(":", 1)
    before = range(int(line) - len(insertions.get(path, ())), int(line) + 1)
    return next(f"{path}:{number}" for number in before if shifted(f"{path}:{number}", insertions) == site)


def score_affected(
    report: Mapping[str, object], probes: Sequence[Probe], line_text: Callable[[str, int], str]
) -> dict[str, object]:
    """Compare one affected report with the probes inserted into the working tree.

    `line_text` reads the source without the insertions. The report also holds two kinds of row that the oracle leaves
    out: a callable reference such as `::name`, and, for a changed override, each member that it overrides.
    """
    insertions: dict[str, list[int]] = {}
    for probe in probes:
        insertions.setdefault(probe.file, []).append(probe.after)
    changed = cast(list[dict[str, object]], report.get("changed", []))
    problems: list[str] = []

    def text_at(site: str) -> str:
        path, line = site.rsplit(":", 1)
        return line_text(path, int(line))

    for probe in probes:
        header = int(shifted(f"{probe.file}:{probe.header}", insertions).rsplit(":", 1)[1])
        matches = [
            entry
            for entry in changed
            if "overridden_by" not in entry
            and entry["file"] == probe.file
            and entry["name"] == probe.name
            and int(cast(int, entry["first"])) <= header <= int(cast(int, entry["last"]))
        ]
        if len(matches) != 1:
            problems.append(f"DECLARATION_NOT_MAPPED:{probe.case_id}")
            continue
        entry = matches[0]
        expected = {shifted(site, insertions) for site in probe.sites}
        listed = set(cast(list[str], entry["production"])) | set(cast(list[str], entry["tests"]))
        reference = re.compile(rf"::{re.escape(probe.name)}\b")
        references = {site for site in listed - expected if reference.search(text_at(unshifted(site, insertions)))}
        reported = listed - references
        if reported != expected:
            problems.append(
                f"USES_DIFFER:{probe.case_id}:missing={sorted(expected - reported)}:extra={sorted(reported - expected)}"
            )
    names = {probe.name for probe in probes}
    own = [entry for entry in changed if entry.get("overridden_by") not in names]
    if len(own) != len(probes):
        problems.append(f"CHANGED_COUNT:{len(own)}!={len(probes)}")
    if report.get("unmapped_lines") != 0:
        problems.append(f"UNMAPPED:{report.get('unmapped_lines')}")
    completeness = report.get("completeness")
    complete = isinstance(completeness, dict) and completeness.get("state") == "COMPLETE"
    if not isinstance(completeness, dict) or "changed" not in report:
        outcome = Outcome.REJECTED
    elif problems:
        outcome = Outcome.WRONG_COMPLETE if complete else Outcome.WRONG_QUALIFIED
    else:
        outcome = Outcome.EXACT_COMPLETE if complete else Outcome.EXACT_QUALIFIED
    return {"outcome": outcome.value, "problems": problems}


def _apply(checkout: Path, probes: Sequence[Probe]) -> list[str]:
    files: dict[str, list[int]] = {}
    for probe in probes:
        files.setdefault(probe.file, []).append(probe.after)
    for file, afters in files.items():
        path = checkout / file
        lines = path.read_text(encoding="utf-8").split("\n")
        for after in sorted(afters, reverse=True):
            indent = re.match(r"\s*", lines[after - 1])
            lines.insert(after, (indent.group(0) if indent else "") + "    " + PROBE)
        path.write_text("\n".join(lines), encoding="utf-8")
    return sorted(files)


def command_affected(arguments: argparse.Namespace) -> None:
    document, cases = _frozen_cases(Path(arguments.cases))
    workspace = cast(dict[str, object], document["workspace"])
    checkout, recipe = Path(arguments.checkout).resolve(), Path(arguments.recipe).resolve()
    status = subprocess.run(["git", "status", "--porcelain"], cwd=checkout, capture_output=True, text=True, check=True)
    if status.stdout.strip():
        raise SystemExit(f"DIRTY_CHECKOUT: {checkout} must be clean before probes are inserted")

    def source(path: str) -> list[str]:
        return (checkout / path).read_text(encoding="utf-8").split("\n")

    line_text = line_reader(checkout)
    eligible = probes_for(cases, source)
    generator = random.Random(arguments.seed)
    singles = sorted(generator.sample(eligible, min(arguments.diffs, len(eligible))), key=lambda probe: probe.case_id)
    by_declaration: dict[tuple[str, int], Probe] = {}
    for probe in generator.sample(eligible, len(eligible)):
        by_declaration.setdefault((probe.file, probe.header), probe)
    timing = list(by_declaration.values())[: arguments.timing_declarations]
    diffs = [("single", [probe]) for probe in singles] + [("timing", timing)]
    with Path(arguments.out).open("w", encoding="utf-8") as ledger:
        for kind, probes in diffs:
            files = _apply(checkout, probes)
            try:
                exit_code, stdout, elapsed = _run_recipe(
                    recipe, checkout, ["affected", "--base", "HEAD", "--relation-in", str(workspace["module_dir"])]
                )
            finally:
                subprocess.run(["git", "checkout", "--", *files], cwd=checkout, check=True)
            try:
                report = cast(dict[str, object], json.loads(stdout))
            except json.JSONDecodeError:
                report = {"type": "unparseable", "exit": exit_code}
            scored = score_affected(report, probes, line_text)
            row = {
                "kind": kind,
                "cases": [probe.case_id for probe in probes],
                **scored,
                "seconds": round(elapsed, 3),
                "bytes": len(stdout.encode()),
                "exit": exit_code,
            }
            ledger.write(json.dumps(row) + "\n")
            ledger.flush()


def command_affected_report(arguments: argparse.Namespace) -> None:
    rows = _ledger(Path(arguments.ledger))
    singles = [row for row in rows if row["kind"] == "single"]
    outcomes = Counter(str(row["outcome"]) for row in singles)
    print(
        json.dumps(
            {
                "diffs": len(singles),
                "outcomes": {outcome.value: outcomes.get(outcome.value, 0) for outcome in Outcome},
                "exact_complete_share": round(outcomes.get(Outcome.EXACT_COMPLETE.value, 0) / max(1, len(singles)), 4),
                "seconds": {"p50": _percentile([float(cast(float, r["seconds"])) for r in singles], 0.5)},
                "timing": [
                    {key: row[key] for key in ("outcome", "seconds", "problems")} | {"declarations": len(cast(list[str], row["cases"]))}
                    for row in rows
                    if row["kind"] == "timing"
                ],
                "problems": [{"cases": row["cases"], "problems": row["problems"]} for row in singles if row["problems"]],
            },
            indent=1,
        )
    )


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    build = commands.add_parser("inventory")
    build.add_argument("--checkout", required=True)
    build.add_argument("--module-dir", required=True)
    build.add_argument("--kotlin-module", required=True)
    build.add_argument("--source-set", action="append")
    build.add_argument("--repository", required=True)
    build.add_argument("--revision", required=True)
    build.add_argument("--out", required=True)
    draw = commands.add_parser("sample")
    draw.add_argument("--inventory", required=True)
    draw.add_argument("--seed", type=int, required=True)
    draw.add_argument("--per-stratum", type=int, required=True)
    draw.add_argument("--out", required=True)
    run = commands.add_parser("run")
    run.add_argument("--cases", required=True)
    run.add_argument("--checkout", required=True)
    run.add_argument("--recipe", default=str(RECIPE))
    run.add_argument("--jobs", type=int, default=4)
    run.add_argument("--out", required=True)
    report = commands.add_parser("report")
    report.add_argument("--ledger", required=True)
    affected = commands.add_parser("affected")
    affected.add_argument("--cases", required=True)
    affected.add_argument("--checkout", required=True)
    affected.add_argument("--recipe", default=str(RECIPE))
    affected.add_argument("--diffs", type=int, default=30)
    affected.add_argument("--seed", type=int, default=20261207)
    affected.add_argument("--timing-declarations", type=int, default=20)
    affected.add_argument("--out", required=True)
    affected_report = commands.add_parser("affected-report")
    affected_report.add_argument("--ledger", required=True)
    parsed = parser.parse_args(argv)
    {
        "inventory": command_inventory,
        "sample": command_sample,
        "run": command_run,
        "report": command_report,
        "affected": command_affected,
        "affected-report": command_affected_report,
    }[parsed.command](parsed)


if __name__ == "__main__":
    main(sys.argv[1:])
