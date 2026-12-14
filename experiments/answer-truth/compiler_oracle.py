"""Ask the Kotlin compiler which source uses resolve to one declaration, and grade other answers by it.

A probe marks one function `@Deprecated("kast-compiler-oracle")` on its own header line, so that no
line moves. The default level is WARNING, so every source set still compiles. The probe runs the
given Gradle compile tasks and keeps each compiler warning that carries the mark. kotlinc reports
the warning at each use whose resolved target is the marked function: calls, operator and convention
calls, callable references and imports. javac does not print the message, so a Java warning must
name the function. The probe then writes the original file back and checks its bytes.

The Gradle build compiles the module and every module that its compile tasks depend on. The
compiled scope is that set of source roots, as `--scope` names them. `freeze` keeps the probes, the
tasks and the scope in one case file with a digest, so that `report` can grade a later Kast build
without compiling again. A use outside the scope is not
seen by the compiler, so grading is done only inside the scope.

Usage:
  python compiler_oracle.py probe --inventory INVENTORY.json --checkout DIR --task TASK [--task ...] \\
      [--init-script FILE] [--no-incremental] [--ids IDS.json] --out COMPILER.jsonl
  python compiler_oracle.py ask --inventory INVENTORY.json --checkout DIR [--recipe PATH] [--jobs N] \\
      [--timeout SECONDS] --out KAST.jsonl
  python compiler_oracle.py freeze --inventory INVENTORY.json --checkout DIR --compiler COMPILER.jsonl \\
      --task TASK [--task ...] --scope ROOT [--scope ...] --out cases/compiler-http4k-core.json
  python compiler_oracle.py report --inventory INVENTORY.json --checkout DIR \\
      --frozen cases/compiler-http4k-core.json --kast KAST.jsonl [--out ROWS.json]

The cases are the 200 frozen cases of cases/http4k-core.json and the 476 pinned other-name rows of
the navigation comparison. Run `probe` and `ask` on an unchanged checkout, never at the same time.
"""

from __future__ import annotations

import argparse
import hashlib
import json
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
from typing import Any, cast

import answer_truth as truth
import navigation

Record = dict[str, Any]  # Ledger rows and inventory rows at the JSON boundary.
MARK = "kast-compiler-oracle"
_KOTLIN_WARNING = re.compile(r"^w: file://(?P<path>/[^:]+):(?P<line>[1-9]\d*):(?P<column>[1-9]\d*) (?P<message>.*)$")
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
    """The 676 navigation declarations with the inventory's current expected sites."""
    _, original = truth._frozen_cases(navigation.ROOT / "cases" / "http4k-core.json")
    rows = {str(row["id"]): row for row in cast(list[Record], inventory["candidates"])}
    selected = [rows[str(row["id"])] for row in original] + navigation.other_catalog(cast(Record, inventory))
    return sorted(selected, key=lambda row: str(row["id"]))


def _sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _require_clean(checkout: Path) -> None:
    status = subprocess.run(["git", "status", "--porcelain", "--untracked-files=no"], cwd=checkout,
                            capture_output=True, text=True, check=True).stdout
    if status.strip():
        raise SystemExit(f"The checkout has tracked changes:\n{status}")


def probe(case: Mapping[str, object], checkout: Path, command: Sequence[str]) -> Record:
    """Mark one declaration, compile, read the marked warnings, and put the file back."""
    path = checkout / str(case["file"])
    original = path.read_bytes()
    lines = original.decode("utf-8").split("\n")
    line = int(cast(int, case["line"]))
    marked = annotate(lines[line - 1], str(case["name"]))
    if marked is None:
        return {"id": case["id"], "outcome": ProbeOutcome.NOT_ANNOTATABLE.value}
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
    if completed.returncode != 0:
        return {"id": case["id"], "outcome": ProbeOutcome.COMPILE_FAILED.value, "seconds": round(seconds, 1),
                "tail": (completed.stdout + completed.stderr)[-2000:]}
    original_line = truth.line_reader(checkout)

    def read(source: str, number: int) -> str:
        # Columns on the header line count the mark, so classify that line as the compiler saw it.
        return marked if (source, number) == (str(case["file"]), line) else original_line(source, number)

    uses = parse_uses(completed.stdout + completed.stderr, checkout, str(case["name"]), read)
    return {"id": case["id"], "outcome": ProbeOutcome.COMPILED.value, "seconds": round(seconds, 1),
            "uses": [[u.path, u.line, u.column, u.kind.value] for u in sorted(uses)]}


def gradle_command(tasks: Sequence[str], init_script: Path | None, incremental: bool) -> list[str]:
    command = ["./gradlew", "--offline", "--console=plain", "--no-build-cache",
               f"-Pkotlin.incremental={'true' if incremental else 'false'}"]
    if init_script is not None:
        command += ["-I", str(init_script.resolve())]
    return command + list(tasks)


def _done(path: Path) -> set[str]:
    return {json.loads(line)["id"] for line in path.read_text().splitlines()} if path.exists() else set()


def command_probe(arguments: argparse.Namespace) -> None:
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
                ledger.write(json.dumps(probe(row, checkout, command)) + "\n")
                ledger.flush()
    _require_clean(checkout)


def kast_answer(status: int, stdout: str) -> Record:
    """One recipe answer as a ledger field. A site outside the workspace shape is an error."""
    answer = truth.read_answer(status, stdout)
    if answer.sites is not None and not all(_SITE.fullmatch(site) for site in answer.sites):
        raise ValueError("Malformed call site")
    return {"complete": answer.complete, "rejection": answer.rejection,
            "sites": sorted(answer.sites) if answer.sites is not None else None}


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


def command_ask(arguments: argparse.Namespace) -> None:
    checkout = Path(arguments.checkout).resolve()
    _require_clean(checkout)
    recipe = Path(arguments.recipe)
    selected = cases(truth._load(Path(arguments.inventory)))
    out = Path(arguments.out)
    done = _done(out)

    def ask(row: Record) -> Record:
        result: Record = {"id": row["id"]}
        base = ["call-sites", "--name", str(row["name"]), "--file", str(row["file"]), "--line", str(row["line"])]
        for label, scope in (("module", ["--relation-in", navigation.MODULE]), ("workspace", [])):
            finished = run_recipe(recipe, checkout, [*base, *scope], arguments.timeout)
            if finished is None:
                result[label] = {"complete": False, "rejection": "harness:TIMEOUT", "sites": None,
                                 "seconds": arguments.timeout}
                continue
            status, stdout, seconds = finished
            result[label] = kast_answer(status, stdout) | {"seconds": round(seconds, 3)}
        return result

    with ThreadPoolExecutor(arguments.jobs) as pool, out.open("a", encoding="utf-8") as ledger:
        for result in pool.map(ask, [row for row in selected if row["id"] not in done]):
            ledger.write(json.dumps(result) + "\n")
            ledger.flush()


class Grade(Enum):
    EXACT_COMPLETE = "EXACT_COMPLETE"
    WRONG_COMPLETE = "WRONG_COMPLETE"
    NOT_COMPLETE = "NOT_COMPLETE"


def expected_sites(uses: Iterable[Use], inside: Callable[[str], bool]) -> frozenset[str]:
    """The lines of the compiler's uses that the call-site recipe also counts, inside one scope."""
    return frozenset(u.site for u in uses if u.kind is UseKind.USE and inside(u.site))


def grade(answer: Mapping[str, object], expected: frozenset[str], inside: Callable[[str], bool]) -> Grade:
    sites = answer.get("sites")
    if answer.get("complete") is not True or not isinstance(sites, list):
        return Grade.NOT_COMPLETE
    return Grade.EXACT_COMPLETE if frozenset(s for s in sites if inside(s)) == expected else Grade.WRONG_COMPLETE


def text_sites(name: str, declaration: str, files: Mapping[str, Sequence[str]]) -> frozenset[str]:
    """Lines with the whole word, as `rg -w` finds them, less imports and the declaration's own line."""
    word = re.compile(rf"(?<!\w){re.escape(name)}(?!\w)")
    return frozenset(
        f"{path}:{number}"
        for path, lines in files.items()
        for number, text in enumerate(lines, 1)
        if word.search(text) and not _IMPORT.match(text) and f"{path}:{number}" != declaration
    )


def _uses(row: Mapping[str, object]) -> frozenset[Use]:
    return frozenset(Use(p, line, column, UseKind(kind)) for p, line, column, kind in cast(list[list[Any]], row["uses"]))


def report(
    selected: Sequence[Mapping[str, object]],
    compiler: Mapping[str, Mapping[str, object]],
    kast: Mapping[str, Mapping[str, object]],
    files: Mapping[str, Sequence[str]],
    module: str,
) -> list[Record]:
    """One row per case: Kast in both scopes, the bytecode inventory and text search, each against the compiler."""
    in_module = lambda site: site.startswith(f"{module}/src/")  # noqa: E731
    in_scope = lambda site: site.rsplit(":", 1)[0] in files  # noqa: E731
    rows = []
    for case in selected:
        probe_row = compiler[str(case["id"])]
        row: Record = {"id": case["id"], "stratum": case["stratum"], "outcome": probe_row["outcome"]}
        if probe_row["outcome"] == ProbeOutcome.COMPILED.value:
            uses = _uses(probe_row)
            module_expected = expected_sites(uses, in_module)
            scope_expected = expected_sites(uses, in_scope)
            answers = kast[str(case["id"])]
            text = text_sites(str(case["name"]), f"{case['file']}:{case['line']}", files)
            bytecode = frozenset(cast(list[str], case["sites"]))
            row |= {
                "compiler_module": len(module_expected),
                "compiler_scope": len(scope_expected),
                "set_aside": len([u for u in uses if u.kind is not UseKind.USE]),
                "kast_module": grade(cast(Record, answers["module"]), module_expected, in_module).value,
                "kast_workspace": grade(cast(Record, answers["workspace"]), scope_expected, in_scope).value,
                "kast_module_rejection": cast(Record, answers["module"]).get("rejection"),
                "kast_workspace_rejection": cast(Record, answers["workspace"]).get("rejection"),
                "bytecode_exact": bytecode == module_expected,
                "text_module_exact": frozenset(s for s in text if in_module(s)) == module_expected,
                "text_scope_exact": text == scope_expected,
                "text_extra": len(text - scope_expected),
                "text_missing": len(scope_expected - text),
                "differences": {
                    label: [sorted(expected - found), sorted(found - expected)]
                    for label, expected, found in (
                        ("bytecode", module_expected, bytecode),
                        ("kast_module", module_expected, _found(answers["module"], in_module)),
                        ("kast_workspace", scope_expected, _found(answers["workspace"], in_scope)),
                    )
                    if found is not None and found != expected
                },
            }
        rows.append(row)
    return rows


def _found(answer: object, inside: Callable[[str], bool]) -> frozenset[str] | None:
    fields = cast(Mapping[str, object], answer)
    sites = fields.get("sites")
    if fields.get("complete") is not True or not isinstance(sites, list):
        return None
    return frozenset(s for s in cast(list[str], sites) if inside(s))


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


def summary(rows: Sequence[Mapping[str, object]], files: Iterable[str]) -> Record:
    compiled = [row for row in rows if row["outcome"] == ProbeOutcome.COMPILED.value]
    files = list(files)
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
        "scope_sha256": scope_digest(files),
        "kast_module": dict(Counter(row["kast_module"] for row in compiled)),
        "kast_workspace": dict(Counter(row["kast_workspace"] for row in compiled)),
        "bytecode_exact": sum(row["bytecode_exact"] for row in compiled),
        "text_module_exact": sum(row["text_module_exact"] for row in compiled),
        "text_scope_exact": sum(row["text_scope_exact"] for row in compiled),
        "cases_with_uses_outside_module": sum(row["compiler_scope"] > row["compiler_module"] for row in compiled),
        "uses_outside_module": sum(row["compiler_scope"] - row["compiler_module"] for row in compiled),
        "strata": strata,
    }


def _ledger(path: Path) -> dict[str, Record]:
    rows = [json.loads(line) for line in path.read_text().splitlines()]
    index = {str(row["id"]): row for row in rows}
    if len(index) != len(rows):
        raise SystemExit(f"{path} repeats a case")
    return index


def scope_digest(files: Iterable[str]) -> str:
    """SHA-256 of the sorted, newline-terminated list of the compiled scope's source paths."""
    return hashlib.sha256("".join(f"{path}\n" for path in sorted(files)).encode()).hexdigest()


def _probe_record(row: Mapping[str, object], checkout: Path) -> Record:
    """A ledger row as the frozen file keeps it: a failed compile keeps only its first compiler error."""
    if row["outcome"] != ProbeOutcome.COMPILE_FAILED.value:
        return {key: row[key] for key in ("id", "outcome", "uses") if key in row}
    errors = [line for line in str(row.get("tail", "")).splitlines() if line.startswith("e: ")]
    reason = errors[0].replace(f"file://{checkout}/", "") if errors else "no compiler error in the output"
    return {"id": row["id"], "outcome": row["outcome"], "reason": reason}


def freeze(
    selected: Sequence[Mapping[str, object]], ledger: Mapping[str, Mapping[str, object]], workspace: object,
    tasks: Sequence[str], scope: Sequence[str], files: Iterable[str], checkout: Path,
) -> Record:
    missing = [row["id"] for row in selected if row["id"] not in ledger]
    if missing or len(ledger) != len(selected):
        raise SystemExit(f"The ledger does not hold exactly the {len(selected)} cases")
    probes = [_probe_record(ledger[str(row["id"])], checkout) for row in selected]
    return {
        "schema": "kast.answer-truth.compiler-oracle.v1",
        "workspace": workspace,
        "tasks": list(tasks),
        "scope": sorted(scope),
        "scope_sha256": scope_digest(files),
        "probes": probes,
        "digest": hashlib.sha256(json.dumps(probes, sort_keys=True).encode()).hexdigest(),
    }


def frozen_probes(path: Path, checkout: Path) -> tuple[dict[str, Record], dict[str, list[str]]]:
    """The frozen probes and the scope's sources, after the digest and the checkout's scope are checked."""
    document = truth._load(path)
    probes = cast(list[Record], document["probes"])
    if hashlib.sha256(json.dumps(probes, sort_keys=True).encode()).hexdigest() != document["digest"]:
        raise SystemExit(f"CASES_CHANGED: {path} no longer matches its recorded digest")
    files = scope_files(checkout, cast(list[str], document["scope"]))
    if scope_digest(files) != document["scope_sha256"]:
        raise SystemExit("The checkout's compiled scope differs from the frozen one")
    return {str(row["id"]): row for row in probes}, files


def command_freeze(arguments: argparse.Namespace) -> None:
    checkout = Path(arguments.checkout).resolve()
    inventory = truth._load(Path(arguments.inventory))
    files = scope_files(checkout, arguments.scope)
    document = freeze(cases(inventory), _ledger(Path(arguments.compiler)), inventory["workspace"], arguments.task,
                      arguments.scope, files, checkout)
    truth._write(Path(arguments.out), document)


def command_report(arguments: argparse.Namespace) -> None:
    checkout = Path(arguments.checkout).resolve()
    selected = cases(truth._load(Path(arguments.inventory)))
    compiler, files = frozen_probes(Path(arguments.frozen), checkout)
    kast = _ledger(Path(arguments.kast))
    missing = [row["id"] for row in selected if row["id"] not in compiler or row["id"] not in kast]
    if missing:
        raise SystemExit(f"{len(missing)} cases have no answer, such as {missing[0]}")
    rows = report(selected, compiler, kast, files, navigation.MODULE)
    if arguments.out:
        truth._write(Path(arguments.out), rows)
    print(json.dumps(summary(rows, files), indent=1))


def main(argv: Sequence[str]) -> None:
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
    grade_parser.add_argument("--out")
    arguments = parser.parse_args(argv)
    {"probe": command_probe, "ask": command_ask, "freeze": command_freeze, "report": command_report}[arguments.command](arguments)


if __name__ == "__main__":
    main(sys.argv[1:])
