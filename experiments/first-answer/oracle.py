#!/usr/bin/env python3
"""Make or check an answer key from the Kotlin compiler and the source text. Kast has no part in it.

  oracle.py write --subject ID --revision base|edit --work DIR   write subjects/ID/key-REVISION.json
  oracle.py check --subject ID --revision base|edit --work DIR   compile again and require the kept key

The tool checks out the subject below DIR and marks the target class with `@Deprecated`. kotlinc and javac then report
each use whose resolved target is the class or one of its constructors, with its line. The rows of a key are:

  1. each marked warning of kotlinc and javac;
  2. each import line and documentation link, from the text of files where the name means the target;
  3. the rows of `reviewed` in subject.json, which a person read and the compiler cannot report.

A reviewed row that the compiler reports, or an unknown warning format, stops the tool.

The calls of the library function in subject.json come from the compiled classes: javap gives the line of each call. The
name must be at the same lines of the Kotlin sources, and at no other, so a call that no compiled class has stops the tool.
"""

from __future__ import annotations

import argparse
import json
import re
import shutil
import subprocess
import sys
from collections import Counter
from collections.abc import Callable, Mapping
from pathlib import Path
from typing import assert_never

from subjects import HERE, HarnessError, Revision, Subject, check_out, load_subject, reader, require_tools, run, subject_ids

from answer import KEY_KIND, Category, LibraryFunction, NoLibraryCalls, Site, decode_key
from decoding import ContractError

MARK = "kast-compiler-oracle"
KOTLIN_WARNING = re.compile(r"^w: file://(?P<path>/[^:]+):(?P<line>[1-9]\d*):(?P<column>[1-9]\d*) .*$")
JAVA_WARNING = re.compile(r"^(?P<path>/[^:]+\.java):(?P<line>[1-9]\d*): warning: \[deprecation\] (?P<name>\w+) in ")
ATTEMPTS = 6


def mark(subject: Subject, checkout: Path) -> None:
    """Mark the class on its own line, so that no line moves, and undo each suppression of the warning."""
    path = checkout / subject.target.file
    lines = path.read_text().split("\n")
    header = lines[subject.target.line - 1]
    if not re.search(rf"\bclass {subject.target.name}\b", header):
        raise HarnessError(f"TARGET_MOVED: line {subject.target.line} of {subject.target.file} does not declare {subject.target.name}")
    lines[subject.target.line - 1] = f'@Deprecated("{MARK}") {header}'
    path.write_text("\n".join(lines))
    for source in checkout.rglob("*.kt"):
        body = source.read_text()
        if '@Suppress("DEPRECATION"' in body:
            source.write_text(body.replace('@Suppress("DEPRECATION"', '@Suppress("UNUSED"'))


def compile_marked(subject: Subject, checkout: Path) -> str:
    """The output of all attempts. A registry can refuse a download, and Gradle keeps the finished tasks of a failed attempt."""
    command = [
        "./gradlew", "--init-script", str(HERE / "oracle.init.gradle"), "-Dorg.gradle.unsafe.isolated-projects=false",
        "--no-build-cache", "--no-configuration-cache", "--no-scan", "--console=plain", "--continue", *subject.oracle_tasks,
    ]
    output: list[str] = []
    for _ in range(ATTEMPTS):
        done = subprocess.run(command, cwd=checkout, capture_output=True, text=True, check=False)
        output += [done.stdout, done.stderr]
        if done.returncode == 0:
            return "\n".join(output)
    raise HarnessError(f"COMPILE_FAILED: {ATTEMPTS} attempts failed\n{output[-1][-3000:]}")


def compiler_sites(output: str, subject: Subject, checkout: Path, read: Callable[[str], str]) -> set[Site]:
    sites: set[Site] = set()
    prefix = f"{checkout.resolve()}/"
    for row in output.splitlines():
        kotlin = KOTLIN_WARNING.match(row)
        java = JAVA_WARNING.match(row)
        if MARK in row and kotlin is None:
            raise HarnessError(f"UNKNOWN_WARNING: {row[:300]}")
        if kotlin is not None and MARK in row:
            file = kotlin["path"].removeprefix(prefix)
            column = int(kotlin["column"])
            # The mark itself moves nothing, except on its own line.
            if (file, int(kotlin["line"])) == (subject.target.file, subject.target.line):
                column -= len(f'@Deprecated("{MARK}") ')
            sites.add(Site(file, int(kotlin["line"]), column, Category.USE))
        elif java is not None and java["name"] == subject.target.name:
            file, line = java["path"].removeprefix(prefix), int(java["line"])
            # javac gives no column. The name must be on the line exactly once.
            found = [match.start() for match in re.finditer(rf"\b{subject.target.name}\b", read(file).split("\n")[line - 1])]
            if len(found) != 1:
                raise HarnessError(f"AMBIGUOUS_JAVA_USE: {file}:{line} has the name {len(found)} times")
            sites.add(Site(file, line, found[0] + 1, Category.USE))
    return sites


def text_sites(subject: Subject, checkout: Path, read: Callable[[str], str]) -> set[Site]:
    """Import lines and documentation links, in files whose package or imports give the name its target."""
    name, qualified = subject.target.name, subject.target.qualified_identity
    package = qualified.removesuffix(f".{name}")
    sites: set[Site] = set()
    imported = re.compile(rf"^import {re.escape(qualified)}(?: as \w+)?;?$")
    for path in sorted([*checkout.rglob("*.kt"), *checkout.rglob("*.java")]):
        file = path.relative_to(checkout).as_posix()
        if "/build/" in f"/{file}":
            continue
        lines = read(file).split("\n")
        imports = [number for number, line in enumerate(lines, 1) if imported.match(line)]
        sites |= {Site(file, number, len(f"import {package}.") + 1, Category.IMPORT) for number in imports}
        if imports or re.search(rf"^package {re.escape(package)};?$", read(file), re.MULTILINE):
            for number, line in enumerate(lines, 1):
                if line.lstrip().startswith(("*", "/**")):
                    sites |= {Site(file, number, link.start() + 2, Category.LINK) for link in re.finditer(rf"\[{name}(?=[\].])", line)}
    return sites


CLASS_FILE = re.compile(r'^Compiled from "(?P<file>[^"]+)"$')
MEMBER = re.compile(r"^  \S.*;$")
INVOKE = re.compile(r"^\s+(?P<offset>\d+): invoke\w+ .*// (?:Interface)?Method (?P<owner>[\w/$]+)\.\"?(?P<name>[\w$]+)\"?:")
LINE = re.compile(r"^\s+line (?P<line>\d+): (?P<offset>\d+)$")


def bytecode_calls(listing: str, function: LibraryFunction) -> Counter[tuple[str, int]]:
    """The file name and line of each call in the output of `javap -c -l -p`. A line table entry holds until the next one."""
    found: Counter[tuple[str, int]] = Counter()
    file = "ABSENT"
    offsets: list[int] = []
    table: list[tuple[int, int]] = []

    def close() -> None:
        for offset in offsets:
            before = [(start, line) for start, line in table if start <= offset]
            if not before:
                raise HarnessError(f"NO_LINE: a call of {function.name} in {file} has no line; compile with line tables")
            found[file, max(before)[1]] += 1
        offsets.clear()
        table.clear()

    for row in listing.splitlines():
        if source := CLASS_FILE.match(row):
            close()
            file = source["file"]
        elif MEMBER.match(row):
            close()
        elif call := INVOKE.match(row):
            package = call["owner"].rpartition("/")[0].replace("/", ".")
            if package == function.package and call["name"] in (function.name, f"{function.name}$default"):
                offsets.append(int(call["offset"]))
        elif entry := LINE.match(row):
            table.append((int(entry["offset"]), int(entry["line"])))
    close()
    return found


def library_sites(function: LibraryFunction, checkout: Path, read: Callable[[str], str]) -> list[Site]:
    """Each place of the name in the Kotlin sources, when the compiled classes call the function at exactly these lines."""
    if (javap := shutil.which("javap")) is None:
        raise HarnessError("MISSING_TOOL: put the `javap` of a JDK on PATH")
    classes = sorted(str(path) for path in checkout.rglob("build/classes/**/*.class"))
    compiled = bytecode_calls(run([javap, "-c", "-l", "-p", *classes], checkout, "JAVAP_FAILED"), function)
    sites: list[Site] = []
    for path in sorted(checkout.rglob("*.kt")):
        file = path.relative_to(checkout).as_posix()
        if "/build/" not in f"/{file}":
            for number, line in enumerate(read(file).split("\n"), 1):
                sites += [Site(file, number, match.start() + 1, Category.USE) for match in re.finditer(rf"\b{function.name}\b", line)]
    written = Counter((Path(site.file).name, site.line) for site in sites)
    if written != compiled:
        raise HarnessError(f"UNPROVED_CALLS: only in the sources {sorted(written - compiled)}, only in the classes {sorted(compiled - written)}")
    return sorted(sites)


def library_calls(subject: Subject, checkout: Path, read: Callable[[str], str]) -> dict[str, object]:
    match subject.library:
        case NoLibraryCalls():
            return {"type": "NONE"}
        case LibraryFunction(package, name) as function:
            return {"type": "CALLS", "package": package, "name": name, "sites": [site.encode() for site in library_sites(function, checkout, read)]}
        case _:
            assert_never(subject.library)


def make_key(subject: Subject, revision: Revision, work: Path) -> str:
    checkout = work / f"oracle-{subject.id}-{revision.value}"
    require_tools(subject)
    check_out(subject, revision, checkout)
    read = reader(checkout)
    # Read the text before the marks change it. `reader` keeps the first content of each file.
    text = text_sites(subject, checkout, read)
    mark(subject, checkout)
    compiled = compiler_sites(compile_marked(subject, checkout), subject, checkout, read)
    by_hand = {row.site for row in subject.reviewed}
    if by_hand & compiled:
        raise HarnessError(f"REVIEW_NOT_NEEDED: the compiler reports {sorted(by_hand & compiled)}; remove these rows from subject.json")
    sites = compiled | text | by_hand
    gaps = {row.site for row in subject.known_gaps}
    if not gaps <= sites:
        raise HarnessError(f"UNKNOWN_GAP: {sorted(gaps - sites)} is not a row of the key")
    library = library_calls(subject, checkout, read)
    origin: Mapping[str, int] = {"compiler": len(compiled), "text": len(text), "reviewed": len(by_hand)}
    rows = ",\n    ".join(json.dumps(site.encode()) for site in sorted(sites))
    body = (
        f'{{\n  "kind": "{KEY_KIND}",\n  "revision": "{revision.value}",\n  "origin": {json.dumps(origin)},\n'
        f'  "knownUse": {json.dumps(subject.known_use[revision].encode())},\n'
        f'  "knownGaps": {json.dumps([site.encode() for site in sorted(gaps)])},\n  "sites": [\n    {rows}\n  ],\n'
        f'  "libraryCalls": {json.dumps(library)}\n}}\n'
    )
    decode_key(body, f"key-{revision.value}.json")  # A known use that is not a row stops here, not in a trial.
    return body


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("mode", choices=("write", "check"))
    parser.add_argument("--subject", choices=subject_ids(), required=True)
    parser.add_argument("--revision", type=Revision, choices=tuple(Revision), required=True)
    parser.add_argument("--work", type=Path, required=True)
    arguments = parser.parse_args()
    subject = load_subject(arguments.subject)
    try:
        body = make_key(subject, arguments.revision, arguments.work.resolve())
    except (HarnessError, ContractError) as error:
        print(error, file=sys.stderr)
        return 1
    path = subject.key_path(arguments.revision)
    if arguments.mode == "write":
        path.write_text(body)
        print(f"KEY_WRITTEN: {path}")
        return 0
    if not path.is_file() or path.read_text() != body:
        (arguments.work / path.name).write_text(body)
        print(f"KEY_DIFFERS: {path} is not what the compiler gives now; see {arguments.work / path.name}", file=sys.stderr)
        return 1
    print(f"KEY_MATCHES: {path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
