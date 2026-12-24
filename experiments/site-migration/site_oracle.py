"""Ask the compiler for every use site of one declaration, at any revision of a Gradle workspace.

This module reuses the deprecation probe of `experiments/answer-truth/compiler_oracle.py`. That probe marks one
`fun`. A migration can target a property, a class or a constructor, so this module puts the same mark before
a named piece of the declaration's header line. The mark stays on one line, so no line moves.

kotlinc reports a warning with the mark at each use that it resolves to the declaration: calls, operator and
convention calls, property reads and writes, callable references and imports. javac reports a Java use only
with `-Xlint:deprecation`, and it prints the JVM name, so a declaration lists its JVM names. The init script
`site-oracle.gradle` adds that lint and stops a build from turning the warnings into errors. Kast is never
asked: the site list is the compiler's.

Usage:
  python site_oracle.py sites --checkout DIR --task-file tasks.json --task ID --java-home DIR \\
      [--gradle-home DIR] [--out SITES.json]
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import time
from collections.abc import Callable, Mapping, Sequence
from enum import Enum
from dataclasses import dataclass
from pathlib import Path

# The other studies have modules with the names of this one, such as episode_runner. Only this import sees their directories.
_own_path = list(sys.path)
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "answer-truth"))
import compiler_oracle as oracle  # noqa: E402  The path above must come first.
sys.path[:] = _own_path

Use, UseKind = oracle.Use, oracle.UseKind
Compiled, CompileFailed, NotAnnotatable = oracle.Compiled, oracle.CompileFailed, oracle.NotAnnotatable
Probe = Compiled | CompileFailed | NotAnnotatable
INIT_SCRIPT = Path(__file__).resolve().parent / "site-oracle.gradle"
# Kotlin before 1.9 printed `w: /path/File.kt: (12, 5): message`. The reused parser reads the newer form.
_OLD_KOTLIN_WARNING = re.compile(r"^w: (?P<path>/[^:]+): \((?P<line>[1-9]\d*), (?P<column>[1-9]\d*)\): (?P<message>.*)$")


class TaskError(SystemExit):
    """A named failure of an input. The name is the first word of the message."""

    def __init__(self, name: str, detail: str):
        super().__init__(f"{name}: {detail}")
        self.name = name


@dataclass(frozen=True)
class Declaration:
    """The declaration that a task migrates away from, as the base commit holds it."""

    name: str
    file: str
    line: int
    header: str  # The exact text of the header line, without its line end.
    before: str  # The mark goes before this text. It must occur exactly once in the header.
    jvm_names: tuple[str, ...]  # The method names that javac prints for a Java use.

    @staticmethod
    def decode(value: object) -> Declaration:
        if not isinstance(value, dict):
            raise TaskError("MALFORMED_DECLARATION", "a declaration is a JSON object")
        keys = {"name", "file", "line", "header", "before", "jvm_names"}
        if set(value) != keys:
            raise TaskError("MALFORMED_DECLARATION", f"a declaration has exactly the keys {sorted(keys)}")
        names = value["jvm_names"]
        texts = [value[key] for key in ("name", "file", "header", "before")]
        if not all(isinstance(text, str) and text for text in texts):
            raise TaskError("MALFORMED_DECLARATION", "name, file, header and before are non-empty strings")
        if not isinstance(value["line"], int) or isinstance(value["line"], bool) or value["line"] < 1:
            raise TaskError("MALFORMED_DECLARATION", "line is a positive integer")
        if not isinstance(names, list) or not names or not all(isinstance(name, str) and name for name in names):
            raise TaskError("MALFORMED_DECLARATION", "jvm_names is a non-empty list of strings")
        if mark(value["header"], value["before"]) is None:
            raise TaskError("MALFORMED_DECLARATION", f"`before` must occur exactly once in the header of {value['name']}")
        return Declaration(value["name"], value["file"], value["line"], value["header"], value["before"], tuple(names))


def mark(header: str, before: str) -> str | None:
    """The header with the deprecation mark before `before`, or None unless `before` occurs exactly once."""
    if header.count(before) != 1:
        return None
    at = header.index(before)
    return f'{header[:at]}@Deprecated("{oracle.MARK}") {header[at:]}'


def locate(text: str, declaration: Declaration) -> int | None:
    """The 1-based line of the unchanged header in `text`, or None unless exactly one line is that header."""
    found = [number for number, line in enumerate(text.split("\n"), start=1) if line.rstrip("\r") == declaration.header]
    return found[0] if len(found) == 1 else None


def normalize(output: str) -> str:
    """Compiler output with each old-form Kotlin warning rewritten to the form that the reused parser reads."""
    lines = []
    for raw in output.splitlines():
        old = _OLD_KOTLIN_WARNING.match(raw)
        lines.append(f"w: file://{old['path']}:{old['line']}:{old['column']} {old['message']}" if old else raw)
    return "\n".join(lines)


def parse(output: str, checkout: Path, jvm_names: Sequence[str], read: Callable[[str, int], str]) -> frozenset[Use]:
    """Each use in compiler output: a Kotlin warning with the mark, or a javac warning for one JVM name."""
    text = normalize(output)
    uses: set[Use] = set()
    for name in jvm_names:
        uses |= oracle.parse_uses(text, checkout, name, read)
        uses |= java_type_uses(text, checkout, name, read)
    return frozenset(uses)


def java_type_uses(text: str, checkout: Path, name: str, read: Callable[[str, int], str]) -> set[Use]:
    """javac names a deprecated class or annotation as `Name in package`, with no argument list."""
    root = f"{checkout.resolve()}/"
    pattern = re.compile(rf"^(.+\.java):(\d+): warning: \[deprecation\] {re.escape(name)} in \S+ has been deprecated", re.MULTILINE)
    uses: set[Use] = set()
    for found in pattern.finditer(text):
        path, line = found.group(1), int(found.group(2))
        if not path.startswith(root):
            raise TaskError("WARNING_OUTSIDE_CHECKOUT", f"javac reports a use in {path}, which is not under {root}")
        relative = path.removeprefix(root)
        kind = UseKind.IMPORT if read(relative, line).lstrip().startswith("import ") else UseKind.USE
        uses.add(Use(relative, line, None, kind))
    return uses


def sites(uses: frozenset[Use]) -> list[str]:
    """The use sites as sorted `path:line`. An import is not a site: its uses are, each on its own line."""
    def select(use: Use) -> bool:
        match use.kind:
            case UseKind.USE | UseKind.CALLABLE_REFERENCE:
                return True
            case UseKind.IMPORT:
                return False

    return sorted({use.site for use in uses if select(use)}, key=site_key)


def site_key(site: str) -> tuple[str, int]:
    path, _, line = site.rpartition(":")
    return path, int(line)


def hidden(site_list: Sequence[str], name: str, read: Callable[[str, int], str]) -> list[str]:
    """The sites whose line does not hold the name as a whole word, so a text search for the name misses them."""
    word = re.compile(rf"(?<![\w$]){re.escape(name)}(?![\w$])")
    return [site for site in site_list if not word.search(read(*site_key(site)))]


class SiteKind(Enum):
    """Why a plain text search for a call of the name can miss a site. The protocol admits a task on any of these."""

    NAME_ABSENT = "NAME_ABSENT"
    CALLABLE_REFERENCE = "CALLABLE_REFERENCE"
    JAVA_CALLER = "JAVA_CALLER"


def indirect(uses: frozenset[Use], name: str, read: Callable[[str, int], str]) -> dict[str, list[str]]:
    """Each site that has one or more kinds from `SiteKind`, with its kinds. A direct Kotlin use by name is not in it."""
    found: dict[str, set[SiteKind]] = {}

    def add(site: str, kind: SiteKind) -> None:
        found.setdefault(site, set()).add(kind)

    for use in uses:
        match use.kind:
            case UseKind.IMPORT:
                continue
            case UseKind.CALLABLE_REFERENCE:
                add(use.site, SiteKind.CALLABLE_REFERENCE)
            case UseKind.USE:
                pass
        if use.path.endswith(".java"):
            add(use.site, SiteKind.JAVA_CALLER)
    for site in hidden(sites(uses), name, read):
        add(site, SiteKind.NAME_ABSENT)
    return {site: sorted(kind.value for kind in found[site]) for site in sorted(found, key=site_key)}


def reader(checkout: Path) -> Callable[[str, int], str]:
    cache: dict[str, list[str]] = {}

    def read(path: str, line: int) -> str:
        if path not in cache:
            cache[path] = (checkout / path).read_text(encoding="utf-8", errors="replace").split("\n")
        return cache[path][line - 1]

    return read


def gradle_command(tasks: Sequence[str]) -> list[str]:
    """The reused offline, uncached, non-incremental compile command, with this study's init script.

    `--rerun-tasks` is needed: a probe leaves the outputs of the marked build behind, and a later probe of the
    same declaration would find its tasks up to date and print no warning.
    """
    return [*oracle.gradle_command([], INIT_SCRIPT, incremental=False), "--rerun-tasks", *tasks]


# A file or a declaration can switch the deprecation warning off, and the compiler then reports no use there.
# The probe replaces each such name with one of the same length that suppresses nothing, so no column moves.
SUPPRESSIONS = {".kt": (b'"DEPRECATION"', b'"DEPRECATIO_"'), ".java": (b'"deprecation"', b'"deprecatio_"')}


def unsuppress(checkout: Path) -> dict[Path, bytes]:
    """Neutralize each deprecation suppression in the checkout's sources. Returns the original bytes of each changed file."""
    listed = subprocess.run(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", "*.kt", "*.java"],
                            cwd=checkout, capture_output=True, check=True).stdout
    changed: dict[Path, bytes] = {}
    for name in listed.decode("utf-8").split("\0"):
        path = checkout / name
        if not name or not path.is_file():
            continue
        old, new = SUPPRESSIONS[path.suffix]
        original = path.read_bytes()
        if old in original:
            changed[path] = original
            path.write_bytes(original.replace(old, new))
    return changed


def probe(checkout: Path, declaration: Declaration, command: Sequence[str], env: Mapping[str, str]) -> tuple[Probe, float, str]:
    """Mark the declaration where it now stands, switch off each deprecation suppression, compile, read the marked
    warnings, and put each file back."""
    path = checkout / declaration.file
    if not path.is_file():
        return NotAnnotatable(declaration.name), 0.0, f"{declaration.file} is not in the checkout"
    original = path.read_bytes()
    text = original.decode("utf-8")
    line = locate(text, declaration)
    marked = mark(declaration.header, declaration.before)
    if line is None or marked is None:
        return NotAnnotatable(declaration.name), 0.0, "the header line is not in the file exactly once"
    lines = text.split("\n")
    ending = "\r" if lines[line - 1].endswith("\r") else ""
    lines[line - 1] = marked + ending
    started = time.monotonic()
    suppressed: dict[Path, bytes] = {}
    try:
        suppressed = unsuppress(checkout)
        old, new = SUPPRESSIONS[path.suffix]
        path.write_bytes("\n".join(lines).encode("utf-8").replace(old, new))
        completed = subprocess.run(list(command), cwd=checkout, capture_output=True, text=True, env=dict(env))
    finally:
        for changed, content in suppressed.items():
            changed.write_bytes(content)
        path.write_bytes(original)
    seconds = round(time.monotonic() - started, 1)
    output = completed.stdout + completed.stderr
    if completed.returncode != 0:
        return CompileFailed(declaration.name, oracle.first_error(output, checkout)), seconds, output
    original_line = reader(checkout)

    def read(source: str, number: int) -> str:
        # Columns on the header line count the mark, so classify that line as the compiler saw it.
        return marked if (source, number) == (declaration.file, line) else original_line(source, number)

    return Compiled(declaration.name, parse(output, checkout, declaration.jvm_names, read)), seconds, output


def build_environment(java_home: Path, gradle_home: Path | None) -> dict[str, str]:
    """The caller's environment with the given JDK and, if given, the Gradle user home."""
    if not (java_home / "bin" / "java").is_file():
        raise TaskError("MISSING_JAVA_HOME", f"{java_home} has no bin/java; pass --java-home with a JDK directory")
    env = dict(os.environ)
    env["JAVA_HOME"] = str(java_home)
    if gradle_home is not None:
        env["GRADLE_USER_HOME"] = str(gradle_home)
    return env


def load_task(path: Path, task_id: str) -> dict:
    document = json.loads(path.read_text(encoding="utf-8"))
    found = [task for task in [*document["tasks"], *document["development"]] if task["id"] == task_id]
    if len(found) != 1:
        raise TaskError("UNKNOWN_TASK", f"{task_id} is not exactly one task of {path}")
    return found[0]


def command_sites(arguments: argparse.Namespace) -> None:
    task = load_task(arguments.task_file, arguments.task)
    declaration = Declaration.decode(task["declaration"])
    checkout = arguments.checkout.resolve()
    env = build_environment(arguments.java_home, arguments.gradle_home)
    result, seconds, output = probe(checkout, declaration, gradle_command(task["compile_tasks"]), env)
    record: dict[str, object] = {"task": arguments.task, "outcome": result.outcome.value, "seconds": seconds}
    match result:
        case Compiled(uses=uses):
            found = sites(uses)
            record["sites"] = found
            record["hidden"] = hidden(found, declaration.name, reader(checkout))
            record["imports"] = sorted(use.site for use in uses if use.kind is UseKind.IMPORT)
        case CompileFailed(reason=reason):
            record["reason"] = reason
            record["tail"] = output[-oracle.TAIL:]
        case NotAnnotatable():
            record["reason"] = output
    text = json.dumps(record, indent=1, sort_keys=True)
    if arguments.out is not None:
        arguments.out.write_text(text + "\n", encoding="utf-8")
    print(text)


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    sites_parser = commands.add_parser("sites")
    sites_parser.add_argument("--checkout", type=Path, required=True)
    sites_parser.add_argument("--task-file", type=Path, required=True)
    sites_parser.add_argument("--task", required=True)
    sites_parser.add_argument("--java-home", type=Path, required=True)
    sites_parser.add_argument("--gradle-home", type=Path)
    sites_parser.add_argument("--out", type=Path)
    sites_parser.set_defaults(run=command_sites)
    arguments = parser.parse_args(argv)
    arguments.run(arguments)


if __name__ == "__main__":
    main(sys.argv[1:])
