"""Ask the Kotlin compiler which source uses resolve to one declaration, and grade other answers by it.

A probe marks one function `@Deprecated("kast-compiler-oracle")` on its own header line, so that no
line moves. The default level is WARNING, so every source set still compiles. The probe runs the
given Gradle compile tasks and keeps each compiler warning that carries the mark. kotlinc reports
the warning at each use whose resolved target is the marked function: calls, operator and convention
calls, callable references and imports. javac does not print the message, so a Java warning must
name the function. The probe then writes the original file back and checks its bytes.

The Gradle build compiles the module and every module that its compile tasks depend on. The
compiled scope is that set of source roots, as `--scope` names them. `freeze` keeps the probes, the
tasks, the scope and a digest of the scope's source contents in one case file with a digest, so that
`report` can grade a later Kast build without compiling again. `report` refuses a checkout at another
revision, with tracked changes, or whose scope sources differ in any byte. A use outside the scope is
not seen by the compiler, so grading is done only inside the scope.

Usage:
  python compiler_oracle.py probe --inventory INVENTORY.json --checkout DIR --task TASK [--task ...] \\
      [--init-script FILE] [--no-incremental] [--ids IDS.json] --out COMPILER.jsonl
  python compiler_oracle.py ask --inventory INVENTORY.json --checkout DIR [--recipe PATH] [--jobs N] \\
      [--timeout SECONDS] --out KAST.jsonl
  python compiler_oracle.py freeze --inventory INVENTORY.json --checkout DIR --compiler COMPILER.jsonl \\
      --task TASK [--task ...] --scope ROOT [--scope ...] --out cases/compiler-http4k-core.json
  python compiler_oracle.py report --inventory INVENTORY.json --checkout DIR \\
      --frozen cases/compiler-http4k-core.json --kast KAST.jsonl [--kast-build VERSION] \\
      [--known-incomplete cases/compiler-http4k-core-not-complete.json] [--summary SUMMARY.json] [--out ROWS.json] \\
      [--observations OBSERVATIONS.tsv]

The cases are the 676 functions that cases/compiler-http4k-core.json names. Run `probe` and `ask` on an unchanged
checkout, never at the same time.

`report` exits 1 and names each declaration whose complete answer is wrong, or that Kast did not answer. An answer
that is not complete does not fail it. `--known-incomplete` names the declarations that were not complete before, and
the summary then lists each difference.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import re
import signal
import subprocess
import sys
import time
from collections import Counter
from collections.abc import Callable, Iterable, Mapping, Sequence
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import Any, ClassVar, cast

import answer_truth as truth

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "evidence"))

from evidence import tsv  # noqa: E402

Record = dict[str, Any]  # Inventory rows, report rows and a JSON object before `decode` admits it.
MARK = "kast-compiler-oracle"
SCHEMA = "kast.answer-truth.compiler-oracle.v2"
FROZEN = Path(__file__).resolve().parent / "cases" / "compiler-http4k-core.json"
MODULE = "core/core"
TAIL = 2000  # The most characters of compiler output that a failed probe keeps.
# Kotlin before 1.8 writes `w: /A.kt: (3, 5): message`, and later versions write `w: file:///A.kt:3:5 message`.
_KOTLIN_WARNING = re.compile(r"^w: (?:file://)?(?P<path>/[^:]+):(?: \()?(?P<line>[1-9]\d*)(?::|, )(?P<column>[1-9]\d*)(?:\):)? (?P<message>.*)$")
_JAVA_WARNING = re.compile(r"^(?P<path>/[^:]+\.java):(?P<line>[1-9]\d*): warning: \[deprecation\] (?P<message>.*)$")
_IMPORT = re.compile(r"\s*import\b")
_SITE = re.compile(r"(?:[\w.-]+/)+src/[\w.-]+/(?:kotlin|java)/[^:\n]+\.(?:kt|java):[1-9][0-9]*")


class UseKind(Enum):
    """What one compiler warning points at. The call-site recipe leaves out the last two."""

    USE = "USE"
    IMPORT = "IMPORT"
    CALLABLE_REFERENCE = "CALLABLE_REFERENCE"


class ProbeOutcome(Enum):
    COMPILED = "COMPILED"
    COMPILE_FAILED = "COMPILE_FAILED"
    NOT_ANNOTATABLE = "NOT_ANNOTATABLE"


@dataclass(frozen=True, order=True)
class Use:
    """One warning the compiler gave for the marked function. javac gives no column."""

    path: str
    line: int
    column: int | None
    kind: UseKind

    @property
    def site(self) -> str:
        return f"{self.path}:{self.line}"

    def encode(self) -> list[object]:
        return [self.path, self.line, self.column, self.kind.value]

    @staticmethod
    def decode(value: object) -> Use:
        if not isinstance(value, list) or len(value) != 4:
            raise ValueError("A use is [path, line, column, kind]")
        path, line, column, kind = value
        if not isinstance(path, str) or not path or not _positive(line) or not (column is None or _positive(column)):
            raise ValueError(f"Malformed use {value}")
        return Use(path, line, column, UseKind(kind))


@dataclass(frozen=True)
class Compiled:
    """The build compiled with the mark. The uses are every marked warning."""

    outcome: ClassVar[ProbeOutcome] = ProbeOutcome.COMPILED
    id: str
    uses: frozenset[Use]

    def encode(self) -> Record:
        return {"id": self.id, "outcome": self.outcome.value, "uses": [u.encode() for u in sorted(self.uses)]}


@dataclass(frozen=True)
class CompileFailed:
    """The mark broke the build, as on a function that already has @Deprecated. reason is the first error."""

    outcome: ClassVar[ProbeOutcome] = ProbeOutcome.COMPILE_FAILED
    id: str
    reason: str

    def encode(self) -> Record:
        return {"id": self.id, "outcome": self.outcome.value, "reason": self.reason}


@dataclass(frozen=True)
class NotAnnotatable:
    """The header line does not declare the name exactly once, so no compiler ran."""

    outcome: ClassVar[ProbeOutcome] = ProbeOutcome.NOT_ANNOTATABLE
    id: str

    def encode(self) -> Record:
        return {"id": self.id, "outcome": self.outcome.value}


Probe = Compiled | CompileFailed | NotAnnotatable


def decode_probe(value: object) -> Probe:
    record = _object(value, "probe")
    outcome = ProbeOutcome(record.get("outcome"))
    if outcome is ProbeOutcome.COMPILED:
        _exact(record, {"id", "outcome", "uses"}, "compiled probe")
        if not isinstance(record["uses"], list):
            raise ValueError("A compiled probe holds an array of uses")
        uses = [Use.decode(use) for use in record["uses"]]
        if len(set(uses)) != len(uses):
            raise ValueError(f"The probe {record['id']} repeats a use")
        return Compiled(_text(record, "id"), frozenset(uses))
    if outcome is ProbeOutcome.COMPILE_FAILED:
        _exact(record, {"id", "outcome", "reason"}, "failed probe")
        return CompileFailed(_text(record, "id"), _text(record, "reason"))
    _exact(record, {"id", "outcome"}, "unannotatable probe")
    return NotAnnotatable(_text(record, "id"))


@dataclass(frozen=True)
class ProbeRun:
    """One row of the probe ledger: the probe, the seconds of a compile, and the end of a failed compile's output."""

    probe: Probe
    seconds: float | None
    tail: str | None = None

    def __post_init__(self) -> None:
        if isinstance(self.probe, NotAnnotatable) != (self.seconds is None):
            raise ValueError("A probe has seconds exactly when it ran the compiler")
        if self.seconds is not None:
            _seconds(self.seconds)
        if isinstance(self.probe, CompileFailed) != (self.tail is not None) or len(self.tail or "") > TAIL:
            raise ValueError(f"Only a failed compile keeps its output, at most {TAIL} characters")

    def encode(self) -> Record:
        return (self.probe.encode() | ({} if self.seconds is None else {"seconds": self.seconds})
                | ({} if self.tail is None else {"tail": self.tail}))

    @staticmethod
    def decode(value: object) -> ProbeRun:
        record = _object(value, "ledger row")
        seconds = _number(record, "seconds") if "seconds" in record else None
        tail = record["tail"] if "tail" in record else None
        if tail is not None and not isinstance(tail, str):
            raise ValueError("tail is a string; a compile with no output keeps an empty one")
        return ProbeRun(decode_probe({k: v for k, v in record.items() if k not in ("seconds", "tail")}), seconds, tail)


@dataclass(frozen=True)
class KastAnswer:
    """One call-site recipe answer. A declined answer has a rejection and no sites; a qualified one is not complete."""

    complete: bool
    sites: frozenset[str] | None
    rejection: str | None
    seconds: float

    def __post_init__(self) -> None:
        if (self.sites is None) == (self.rejection is None) or (self.complete and self.sites is None):
            raise ValueError("An answer has sites or a rejection, and a complete answer has sites")
        if self.rejection == "" or not all(_SITE.fullmatch(site) for site in self.sites or ()):
            raise ValueError("Malformed call site or empty rejection")
        _seconds(self.seconds)

    def encode(self) -> Record:
        return {"complete": self.complete, "rejection": self.rejection,
                "sites": None if self.sites is None else sorted(self.sites), "seconds": self.seconds}

    @staticmethod
    def decode(value: object) -> KastAnswer:
        record = _exact(_object(value, "answer"), {"complete", "rejection", "sites", "seconds"}, "answer")
        complete, sites, rejection = record["complete"], record["sites"], record["rejection"]
        if not isinstance(complete, bool) or not (rejection is None or isinstance(rejection, str)):
            raise ValueError("complete is a boolean and rejection a string or null")
        if sites is not None and not (isinstance(sites, list) and all(isinstance(site, str) for site in sites)):
            raise ValueError("sites is an array of strings or null")
        if sites is not None and len(set(sites)) != len(sites):
            raise ValueError("An answer repeats a site")
        return KastAnswer(complete, None if sites is None else frozenset(sites), rejection, _number(record, "seconds"))


@dataclass(frozen=True)
class KastRow:
    """One row of the Kast ledger: the answer scoped to the module, and the unscoped answer."""

    id: str
    module: KastAnswer
    workspace: KastAnswer

    def encode(self) -> Record:
        return {"id": self.id, "module": self.module.encode(), "workspace": self.workspace.encode()}

    @staticmethod
    def decode(value: object) -> KastRow:
        record = _exact(_object(value, "Kast row"), {"id", "module", "workspace"}, "Kast row")
        return KastRow(_text(record, "id"), KastAnswer.decode(record["module"]), KastAnswer.decode(record["workspace"]))


@dataclass(frozen=True)
class Workspace:
    """The checkout that the probes compiled, as the inventory names it."""

    repository: str
    revision: str
    module_dir: str
    kotlin_module: str
    source_sets: tuple[str, ...]

    def __post_init__(self) -> None:
        if not re.fullmatch(r"[0-9a-f]{40}", self.revision):
            raise ValueError("The workspace revision is a full commit id")

    def encode(self) -> Record:
        return {"repository": self.repository, "revision": self.revision, "module_dir": self.module_dir,
                "kotlin_module": self.kotlin_module, "source_sets": list(self.source_sets)}

    @staticmethod
    def decode(value: object) -> Workspace:
        record = _exact(_object(value, "workspace"),
                        {"repository", "revision", "module_dir", "kotlin_module", "source_sets"}, "workspace")
        sets = record["source_sets"]
        if not isinstance(sets, list) or not all(isinstance(name, str) for name in sets):
            raise ValueError("source_sets is an array of strings")
        return Workspace(_text(record, "repository"), _text(record, "revision"), _text(record, "module_dir"),
                         _text(record, "kotlin_module"), tuple(sets))


@dataclass(frozen=True)
class FrozenOracle:
    """The case file: one probe for each case, and what the probes depend on."""

    workspace: Workspace
    tasks: tuple[str, ...]
    scope: tuple[str, ...]
    sources_sha256: str
    probes: tuple[Probe, ...]

    def __post_init__(self) -> None:
        ids = [probe.id for probe in self.probes]
        if len(set(ids)) != len(ids) or list(self.scope) != sorted(set(self.scope)):
            raise ValueError("The case file repeats a case or a scope root, or its scope is not sorted")

    def probes_digest(self) -> str:
        return hashlib.sha256(json.dumps([p.encode() for p in self.probes], sort_keys=True).encode()).hexdigest()

    def encode(self) -> Record:
        return {"schema": SCHEMA, "workspace": self.workspace.encode(), "tasks": list(self.tasks),
                "scope": list(self.scope), "sources_sha256": self.sources_sha256,
                "probes": [p.encode() for p in self.probes], "digest": self.probes_digest()}

    @staticmethod
    def decode(value: object) -> FrozenOracle:
        record = _exact(_object(value, "case file"),
                        {"schema", "workspace", "tasks", "scope", "sources_sha256", "probes", "digest"}, "case file")
        if record["schema"] != SCHEMA:
            raise ValueError(f"The case file schema is not {SCHEMA}")
        tasks, scope, probes = record["tasks"], record["scope"], record["probes"]
        if not all(isinstance(v, list) for v in (tasks, scope, probes)):
            raise ValueError("tasks, scope and probes are arrays")
        if not all(isinstance(v, str) for v in [*tasks, *scope]):
            raise ValueError("tasks and scope hold strings")
        document = FrozenOracle(Workspace.decode(record["workspace"]), tuple(tasks), tuple(scope),
                                _text(record, "sources_sha256"), tuple(decode_probe(p) for p in probes))
        if document.probes_digest() != record["digest"]:
            raise ValueError("CASES_CHANGED: the probes no longer match their recorded digest")
        return document


def _object(value: object, shape: str) -> Record:
    if not isinstance(value, dict):
        raise ValueError(f"The {shape} is a JSON object")
    return cast(Record, value)


def _exact(record: Record, keys: set[str], shape: str) -> Record:
    if set(record) != keys:
        raise ValueError(f"The {shape} must hold exactly {sorted(keys)}, not {sorted(record)}")
    return record


def _text(record: Record, key: str) -> str:
    value = record[key]
    if not isinstance(value, str) or not value:
        raise ValueError(f"{key} is a non-empty string")
    return value


def _number(record: Record, key: str) -> float:
    value = record[key]
    if type(value) not in (int, float):
        raise ValueError(f"{key} is a number")
    return float(value)


def _positive(value: object) -> bool:
    return type(value) is int and cast(int, value) >= 1


def _seconds(value: float) -> None:
    if not math.isfinite(value) or value < 0:
        raise ValueError("A duration is a finite, non-negative number of seconds")


def annotate(text: str, name: str) -> str | None:
    """The header line with the mark before its `fun`, or None unless exactly one header declares name."""
    found = list(truth.header_pattern(name).finditer(text))
    if len(found) != 1:
        return None
    at = found[0].start()
    return f'{text[:at]}@Deprecated("{MARK}") {text[at:]}'


def use_kind(text: str, column: int | None) -> UseKind:
    """Classify a warning by the source line it points at; column is 1-based where the compiler gives one."""
    if _IMPORT.match(text):
        return UseKind.IMPORT
    if column is not None and text[: column - 1].rstrip().endswith("::"):
        return UseKind.CALLABLE_REFERENCE
    return UseKind.USE


def parse_uses(output: str, checkout: Path, name: str, read: Callable[[str, int], str]) -> frozenset[Use]:
    """The marked function's uses in compiler output. A marked warning outside the checkout is an error."""
    uses = set()
    root = checkout.resolve()
    for raw in output.splitlines():
        kotlin, java = _KOTLIN_WARNING.match(raw), _JAVA_WARNING.match(raw)
        if kotlin and MARK in kotlin["message"]:
            found, column = kotlin, int(kotlin["column"])
        elif java and java["message"].startswith(f"{name}("):
            found, column = java, None
        else:
            continue
        absolute = Path(found["path"]).resolve()
        if not absolute.is_relative_to(root):
            raise ValueError(f"A marked warning names a file outside the checkout: {absolute}")
        path, line = absolute.relative_to(root).as_posix(), int(found["line"])
        uses.add(Use(path, line, column, use_kind(read(path, line), column)))
    return frozenset(uses)


def cases(inventory: Mapping[str, object]) -> list[Record]:
    """The functions that the frozen oracle names, with the inventory's current expected sites."""
    document = load_frozen(FROZEN)
    if inventory["workspace"] != document.workspace.encode():
        raise SystemExit(f"OTHER_WORKSPACE: the inventory is not for the workspace of {FROZEN.name}")
    rows = {str(row["id"]): row for row in cast(list[Record], inventory["candidates"])}
    absent = sorted(probe.id for probe in document.probes if probe.id not in rows)
    if absent:
        raise SystemExit(f"ABSENT_CASES: the inventory lacks {len(absent)} frozen functions, such as {absent[0]}")
    return sorted((rows[probe.id] for probe in document.probes), key=lambda row: str(row["id"]))


def _sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


class SourcesChanged(SystemExit):
    """A tracked file of the checkout differs from its revision. A command that does not handle it stops with the list of files."""


def _require_clean(checkout: Path) -> None:
    status = subprocess.run(["git", "status", "--porcelain", "--untracked-files=no"], cwd=checkout,
                            capture_output=True, text=True, check=True).stdout
    if status.strip():
        raise SourcesChanged(f"The checkout has tracked changes:\n{status}")


def first_error(output: str, checkout: Path) -> str:
    """The first compiler error, with paths relative to the checkout."""
    errors = [line for line in output.splitlines() if line.startswith("e: ")]
    return errors[0].replace(f"file://{checkout.resolve()}/", "") if errors else "no compiler error in the output"


def _require_revision(checkout: Path, revision: str) -> None:
    """The checkout is clean and its HEAD is the recorded revision."""
    _require_clean(checkout)
    head = subprocess.run(["git", "rev-parse", "HEAD"], cwd=checkout, capture_output=True, text=True,
                          check=True).stdout.strip()
    if head != revision:
        raise SystemExit(f"REVISION_CHANGED: the checkout is at {head}, not the recorded {revision}")


def probe(case: Mapping[str, object], checkout: Path, command: Sequence[str]) -> ProbeRun:
    """Mark one declaration, compile, read the marked warnings, and put the file back."""
    path = checkout / str(case["file"])
    original = path.read_bytes()
    lines = original.decode("utf-8").split("\n")
    line = int(cast(int, case["line"]))
    marked = annotate(lines[line - 1], str(case["name"]))
    if marked is None:
        return ProbeRun(NotAnnotatable(str(case["id"])), None)
    lines[line - 1] = marked
    digest = hashlib.sha256(original).hexdigest()
    started = time.monotonic()
    try:
        path.write_text("\n".join(lines), encoding="utf-8")
        completed = subprocess.run(command, cwd=checkout, capture_output=True, text=True)
    finally:
        path.write_bytes(original)
    seconds = time.monotonic() - started
    if _sha256(path) != digest:
        raise SystemExit(f"Could not restore {path}")
    output = completed.stdout + completed.stderr
    if completed.returncode != 0:
        return ProbeRun(CompileFailed(str(case["id"]), first_error(output, checkout)), round(seconds, 1),
                        output[-TAIL:])
    original_line = truth.line_reader(checkout)

    def read(source: str, number: int) -> str:
        # Columns on the header line count the mark, so classify that line as the compiler saw it.
        return marked if (source, number) == (str(case["file"]), line) else original_line(source, number)

    return ProbeRun(Compiled(str(case["id"]), parse_uses(output, checkout, str(case["name"]), read)), round(seconds, 1))


def gradle_command(tasks: Sequence[str], init_script: Path | None, incremental: bool) -> list[str]:
    command = ["./gradlew", "--offline", "--console=plain", "--no-build-cache",
               f"-Pkotlin.incremental={'true' if incremental else 'false'}"]
    if init_script is not None:
        command += ["-I", str(init_script.resolve())]
    return command + list(tasks)


def _done(path: Path) -> set[str]:
    return {json.loads(line)["id"] for line in path.read_text().splitlines()} if path.exists() else set()


def command_probe(arguments: argparse.Namespace) -> int:
    checkout = Path(arguments.checkout).resolve()
    _require_clean(checkout)
    selected = cases(truth._load(Path(arguments.inventory)))
    if arguments.ids:
        wanted = set(json.loads(Path(arguments.ids).read_text()))
        selected = [row for row in selected if row["id"] in wanted]
    command = gradle_command(arguments.task, Path(arguments.init_script) if arguments.init_script else None,
                             not arguments.no_incremental)
    out = Path(arguments.out)
    done = _done(out)
    with out.open("a", encoding="utf-8") as ledger:
        for row in selected:
            if row["id"] not in done:
                ledger.write(json.dumps(probe(row, checkout, command).encode()) + "\n")
                ledger.flush()
    _require_clean(checkout)
    return 0


def kast_answer(status: int, stdout: str, seconds: float) -> KastAnswer:
    """One recipe answer as a ledger field. A site outside the workspace shape is an error."""
    answer = truth.read_answer(status, stdout)
    return KastAnswer(answer.complete, answer.sites, answer.rejection, seconds)


def run_recipe(recipe: Path, checkout: Path, arguments: Sequence[str], timeout: float) -> tuple[int, str, float] | None:
    """The recipe's exit status, stdout and seconds, or None after its whole process group is killed at timeout.

    Killing only the shell would leave the `kast` child holding the output pipe open.
    """
    started = time.monotonic()
    process = subprocess.Popen(
        truth._recipe_command(recipe, *arguments), cwd=checkout, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        text=True, start_new_session=True,
        env={**os.environ, "KAST_RECIPE_KAST": os.environ.get("KAST_RECIPE_KAST", "kast")},
    )
    try:
        stdout, _ = process.communicate(timeout=timeout)
    except subprocess.TimeoutExpired:
        os.killpg(process.pid, signal.SIGKILL)
        process.communicate()
        return None
    return process.returncode, stdout, time.monotonic() - started


def command_ask(arguments: argparse.Namespace) -> int:
    checkout = Path(arguments.checkout).resolve()
    _require_clean(checkout)
    recipe = Path(arguments.recipe)
    selected = cases(truth._load(Path(arguments.inventory)))
    out = Path(arguments.out)
    done = _done(out)

    def answer(base: list[str], scope: list[str]) -> KastAnswer:
        finished = run_recipe(recipe, checkout, [*base, *scope], arguments.timeout)
        if finished is None:
            return KastAnswer(False, None, "harness:TIMEOUT", arguments.timeout)
        status, stdout, seconds = finished
        return kast_answer(status, stdout, round(seconds, 3))

    def ask(row: Record) -> KastRow:
        base = ["uses", "--name", str(row["name"]), "--file", str(row["file"]), "--line", str(row["line"])]
        return KastRow(str(row["id"]), answer(base, ["--relation-in", MODULE]), answer(base, []))

    with ThreadPoolExecutor(arguments.jobs) as pool, out.open("a", encoding="utf-8") as ledger:
        for result in pool.map(ask, [row for row in selected if row["id"] not in done]):
            ledger.write(json.dumps(result.encode()) + "\n")
            ledger.flush()
    return 0


class Grade(Enum):
    EXACT_COMPLETE = "EXACT_COMPLETE"
    WRONG_COMPLETE = "WRONG_COMPLETE"
    NOT_COMPLETE = "NOT_COMPLETE"
    NO_ANSWER = "NO_ANSWER"


# The rejections in which Kast answers that it cannot prove the list. A timeout, a Host that did not start or a form
# that this program does not know is no answer, so a run of only those cannot pass as a run without a wrong list.
DECLINED = frozenset({"kast:COMPLETION_UNPROVEN", "recipe:NO_DECLARATION"})
SCOPES = ("kast_module", "kast_workspace")


def fails(result: Grade) -> bool:
    match result:
        case Grade.WRONG_COMPLETE | Grade.NO_ANSWER:
            return True
        case Grade.EXACT_COMPLETE | Grade.NOT_COMPLETE:
            return False


def expected_sites(uses: Iterable[Use], inside: Callable[[str], bool]) -> frozenset[str]:
    """The lines of the compiler's uses that the call-site recipe also counts, inside one scope."""
    return frozenset(u.site for u in uses if u.kind is UseKind.USE and inside(u.site))


def grade(answer: KastAnswer, expected: frozenset[str], inside: Callable[[str], bool]) -> Grade:
    if answer.rejection is not None and answer.rejection not in DECLINED:
        return Grade.NO_ANSWER
    found = _found(answer, inside)
    if found is None:
        return Grade.NOT_COMPLETE
    return Grade.EXACT_COMPLETE if found == expected else Grade.WRONG_COMPLETE


def text_sites(name: str, declaration: str, files: Mapping[str, Sequence[str]]) -> frozenset[str]:
    """Lines with the whole word, as `rg -w` finds them, less imports and the declaration's own line."""
    word = re.compile(rf"(?<!\w){re.escape(name)}(?!\w)")
    return frozenset(
        f"{path}:{number}"
        for path, lines in files.items()
        for number, text in enumerate(lines, 1)
        if word.search(text) and not _IMPORT.match(text) and f"{path}:{number}" != declaration
    )


def report(
    selected: Sequence[Mapping[str, object]],
    compiler: Mapping[str, Probe],
    kast: Mapping[str, KastRow],
    files: Mapping[str, Sequence[str]],
    module: str,
) -> list[Record]:
    """One row per case: Kast in both scopes, the bytecode inventory and text search, each against the compiler."""
    in_module = lambda site: site.startswith(f"{module}/src/")  # noqa: E731
    in_scope = lambda site: site.rsplit(":", 1)[0] in files  # noqa: E731
    rows = []
    for case in selected:
        probed = compiler[str(case["id"])]
        row: Record = {"id": case["id"], "stratum": case["stratum"], "outcome": probed.outcome.value}
        if isinstance(probed, Compiled):
            uses = probed.uses
            module_expected = expected_sites(uses, in_module)
            scope_expected = expected_sites(uses, in_scope)
            answers = kast[str(case["id"])]
            text = text_sites(str(case["name"]), f"{case['file']}:{case['line']}", files)
            bytecode = frozenset(cast(list[str], case["sites"]))
            row |= {
                "compiler_module": len(module_expected),
                "compiler_scope": len(scope_expected),
                "set_aside": len([u for u in uses if u.kind is not UseKind.USE]),
                "kast_module": grade(answers.module, module_expected, in_module).value,
                "kast_workspace": grade(answers.workspace, scope_expected, in_scope).value,
                "kast_module_rejection": answers.module.rejection,
                "kast_workspace_rejection": answers.workspace.rejection,
                "bytecode_exact": bytecode == module_expected,
                "text_module_exact": frozenset(s for s in text if in_module(s)) == module_expected,
                "text_scope_exact": text == scope_expected,
                "text_extra": len(text - scope_expected),
                "text_missing": len(scope_expected - text),
                "differences": {
                    label: [sorted(expected - found), sorted(found - expected)]
                    for label, expected, found in (
                        ("bytecode", module_expected, bytecode),
                        ("kast_module", module_expected, _found(answers.module, in_module)),
                        ("kast_workspace", scope_expected, _found(answers.workspace, in_scope)),
                    )
                    if found is not None and found != expected
                },
            }
        rows.append(row)
    return rows


def _found(answer: KastAnswer, inside: Callable[[str], bool]) -> frozenset[str] | None:
    """The answer's sites inside the scope, when the answer is complete."""
    if not answer.complete or answer.sites is None:
        return None
    return frozenset(s for s in answer.sites if inside(s))


def scope_files(checkout: Path, roots: Sequence[str]) -> dict[str, list[str]]:
    files = {}
    for root in roots:
        base = checkout / root
        if not base.is_dir():
            raise SystemExit(f"No source root {root}")
        for path in sorted(base.rglob("*")):
            if path.suffix in (".kt", ".java") and path.is_file():
                files[path.relative_to(checkout).as_posix()] = path.read_text(encoding="utf-8").split("\n")
    return files


def summary(rows: Sequence[Mapping[str, object]], files: Mapping[str, Sequence[str]]) -> Record:
    compiled = [row for row in rows if row["outcome"] == ProbeOutcome.COMPILED.value]
    strata: Record = {}
    for stratum in sorted({str(row["stratum"]) for row in compiled}):
        group = [row for row in compiled if row["stratum"] == stratum]
        strata[stratum] = {
            "cases": len(group),
            "kast_module": dict(Counter(row["kast_module"] for row in group)),
            "kast_workspace": dict(Counter(row["kast_workspace"] for row in group)),
            "bytecode_exact": sum(row["bytecode_exact"] for row in group),
            "text_module_exact": sum(row["text_module_exact"] for row in group),
            "text_scope_exact": sum(row["text_scope_exact"] for row in group),
        }
    return {
        "cases": len(rows),
        "outcomes": dict(Counter(row["outcome"] for row in rows)),
        "scope_files": len(files),
        "sources_sha256": sources_digest(files),
        "kast_module": dict(Counter(row["kast_module"] for row in compiled)),
        "kast_workspace": dict(Counter(row["kast_workspace"] for row in compiled)),
        "bytecode_exact": sum(row["bytecode_exact"] for row in compiled),
        "text_module_exact": sum(row["text_module_exact"] for row in compiled),
        "text_scope_exact": sum(row["text_scope_exact"] for row in compiled),
        "cases_with_uses_outside_module": sum(row["compiler_scope"] > row["compiler_module"] for row in compiled),
        "uses_outside_module": sum(row["compiler_scope"] - row["compiler_module"] for row in compiled),
        "strata": strata,
    }


def failures(rows: Sequence[Mapping[str, object]]) -> list[str]:
    """One line for each answer that fails a run. It names the declaration, the scope and the lines that differ."""
    found = []
    for row in rows:
        for scope in SCOPES:
            if scope not in row or not fails(result := Grade(row[scope])):
                continue
            if result is Grade.NO_ANSWER:
                detail = str(row[f"{scope}_rejection"])
            else:
                missing, extra = cast(dict[str, list[list[str]]], row["differences"])[scope]
                detail = f"missing {missing}, extra {extra}"
            found.append(f"{result.value} {row['id']} ({scope}): {detail}")
    return found


@dataclass(frozen=True)
class KnownIncomplete:
    """The declarations of each scope that Kast did not answer completely when the file was written."""

    schema: ClassVar[str] = "kast.answer-truth.not-complete.v1"
    ids: Mapping[str, frozenset[str]]

    @staticmethod
    def decode(value: object) -> KnownIncomplete:
        record = _exact(_object(value, "list of incomplete answers"), {"schema", *SCOPES}, "list of incomplete answers")
        if record["schema"] != KnownIncomplete.schema:
            raise ValueError(f"The schema of the incomplete answers is not {KnownIncomplete.schema}")
        for scope in SCOPES:
            if not isinstance(record[scope], list) or not all(isinstance(one, str) for one in record[scope]):
                raise ValueError(f"{scope} is an array of strings")
        return KnownIncomplete({scope: frozenset(record[scope]) for scope in SCOPES})

    def changes(self, rows: Sequence[Mapping[str, object]]) -> Record:
        """For each scope, the declarations that are not complete now and were before, and the reverse."""
        out: Record = {}
        for scope in SCOPES:
            now = frozenset(str(row["id"]) for row in rows if row.get(scope) == Grade.NOT_COMPLETE.value)
            out[scope] = {"before": len(self.ids[scope]), "now": len(now),
                          "no_longer_complete": sorted(now - self.ids[scope]),
                          "now_complete": sorted(self.ids[scope] - now)}
        return out


def _ledger[T](path: Path, decode: Callable[[object], T], identify: Callable[[T], str]) -> dict[str, T]:
    rows = [decode(json.loads(line)) for line in path.read_text().splitlines()]
    index = {identify(row): row for row in rows}
    if len(index) != len(rows):
        raise SystemExit(f"{path} repeats a case")
    return index


def sources_digest(files: Mapping[str, Sequence[str]]) -> str:
    """SHA-256 of one sorted line per source of the scope: its path, a tab, and the SHA-256 of its bytes."""
    lines = (f"{path}\t{hashlib.sha256(chr(10).join(files[path]).encode()).hexdigest()}\n" for path in sorted(files))
    return hashlib.sha256("".join(lines).encode()).hexdigest()


def freeze(
    selected: Sequence[Mapping[str, object]], ledger: Mapping[str, ProbeRun], workspace: Workspace,
    tasks: Sequence[str], scope: Sequence[str], files: Mapping[str, Sequence[str]],
) -> FrozenOracle:
    missing = [row["id"] for row in selected if row["id"] not in ledger]
    if missing or len(ledger) != len(selected):
        raise SystemExit(f"The ledger does not hold exactly the {len(selected)} cases")
    return FrozenOracle(workspace, tuple(tasks), tuple(sorted(set(scope))), sources_digest(files),
                        tuple(ledger[str(row["id"])].probe for row in selected))


def frozen_probes(document: FrozenOracle, checkout: Path) -> tuple[dict[str, Probe], dict[str, list[str]]]:
    """The frozen probes and the scope's sources, after the scope's source contents are checked."""
    files = scope_files(checkout, document.scope)
    if sources_digest(files) != document.sources_sha256:
        raise SystemExit("SOURCES_CHANGED: the scope's sources in the checkout differ from the frozen ones")
    return {probe.id: probe for probe in document.probes}, files


def load_frozen(path: Path) -> FrozenOracle:
    try:
        return FrozenOracle.decode(truth._load(path))
    except ValueError as error:
        raise SystemExit(f"{path}: {error}") from error


def command_freeze(arguments: argparse.Namespace) -> int:
    checkout = Path(arguments.checkout).resolve()
    inventory = truth._load(Path(arguments.inventory))
    workspace = Workspace.decode(inventory["workspace"])
    _require_revision(checkout, workspace.revision)
    files = scope_files(checkout, arguments.scope)
    ledger = _ledger(Path(arguments.compiler), ProbeRun.decode, lambda run: run.probe.id)
    document = freeze(cases(inventory), ledger, workspace, arguments.task, arguments.scope, files)
    truth._write(Path(arguments.out), document.encode())
    return 0


def observations(rows: Sequence[Record]) -> str:
    """One row for each function, with the grade of each answer beside the compiler's outcome."""

    def exact(value: object) -> str:
        return "EXACT" if value else "NOT_EXACT"

    return tsv(["id", "compiler", "kast_module", "kast_project", "class_files", "text_search"], [
        [row["id"], row["outcome"], row["kast_module"], row["kast_workspace"], exact(row["bytecode_exact"]), exact(row["text_module_exact"])]
        if row["outcome"] == ProbeOutcome.COMPILED.value else [row["id"], row["outcome"], *["NO_KEY"] * 4]
        for row in rows
    ])


def command_report(arguments: argparse.Namespace) -> int:
    checkout = Path(arguments.checkout).resolve()
    selected = cases(truth._load(Path(arguments.inventory)))
    document = load_frozen(Path(arguments.frozen))
    _require_revision(checkout, document.workspace.revision)
    compiler, files = frozen_probes(document, checkout)
    kast = _ledger(Path(arguments.kast), KastRow.decode, lambda row: row.id)
    missing = [row["id"] for row in selected if row["id"] not in compiler or row["id"] not in kast]
    if missing:
        raise SystemExit(f"{len(missing)} cases have no answer, such as {missing[0]}")
    rows = report(selected, compiler, kast, files, MODULE)
    if arguments.out:
        truth._write(Path(arguments.out), rows)
    if arguments.observations:
        arguments.observations.write_text(observations(rows), encoding="utf-8")
    result = {"kast": arguments.kast_build, "cases_digest": document.probes_digest(), **summary(rows, files)}
    if arguments.known_incomplete:
        known = KnownIncomplete.decode(truth._load(Path(arguments.known_incomplete)))
        result["not_complete_changes"] = known.changes(rows)
    if arguments.summary:
        truth._write(Path(arguments.summary), result)
    print(json.dumps(result, indent=1))
    failed = failures(rows)
    for line in failed:
        print(line)
    return 1 if failed else 0


def main(argv: Sequence[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    run = commands.add_parser("probe")
    run.add_argument("--inventory", required=True)
    run.add_argument("--checkout", required=True)
    run.add_argument("--task", action="append", required=True)
    run.add_argument("--init-script")
    run.add_argument("--no-incremental", action="store_true")
    run.add_argument("--ids")
    run.add_argument("--out", required=True)
    ask = commands.add_parser("ask")
    ask.add_argument("--inventory", required=True)
    ask.add_argument("--checkout", required=True)
    ask.add_argument("--recipe", default=str(truth.RECIPE))
    ask.add_argument("--jobs", type=int, default=2)
    ask.add_argument("--timeout", type=float, default=600.0)
    ask.add_argument("--out", required=True)
    frozen = commands.add_parser("freeze")
    frozen.add_argument("--inventory", required=True)
    frozen.add_argument("--checkout", required=True)
    frozen.add_argument("--compiler", required=True)
    frozen.add_argument("--task", action="append", required=True)
    frozen.add_argument("--scope", action="append", required=True)
    frozen.add_argument("--out", required=True)
    grade_parser = commands.add_parser("report")
    grade_parser.add_argument("--inventory", required=True)
    grade_parser.add_argument("--checkout", required=True)
    grade_parser.add_argument("--frozen", required=True)
    grade_parser.add_argument("--kast", required=True)
    grade_parser.add_argument("--kast-build", default="unrecorded")
    grade_parser.add_argument("--known-incomplete")
    grade_parser.add_argument("--summary")
    grade_parser.add_argument("--out")
    grade_parser.add_argument("--observations", type=Path, help="the rows for `mise run evidence accept uses-accuracy`")
    arguments = parser.parse_args(argv)
    return {"probe": command_probe, "ask": command_ask, "freeze": command_freeze, "report": command_report}[arguments.command](arguments)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
