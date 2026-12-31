"""Ask the Kotlin compiler for the uses of every function in a module with one compile.

`compiler_oracle.py` marks one function in each compile. That needs hours for a large module. This module marks every
function at once, and each mark has a number of its own, so that a warning names the function that the compiler selected.
Overrides are marked too. Without a mark, a call to an override could carry the mark of the function that it overrides.

The method depends on one property of kotlinc: a use inside a marked function still gives a warning. `compare` tests the
property. It checks the batch answers against a frozen case file whose probes ran one at a time.

javac gives no message text, so the batch cannot tell which function a Java use selects. Use a module without Java callers,
or compare only the Kotlin uses.

Usage:
  python batch_oracle.py probe --checkout DIR --module DIR --task TASK [--task ...] --out BATCH.json
  python batch_oracle.py compare --batch BATCH.json --frozen cases/compiler-http4k-core.json
  python batch_oracle.py same --batch BATCH.json --other BATCH.json
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
from collections.abc import Callable, Iterable, Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path

import answer_truth as truth
import compiler_oracle as oracle

NUMBERED = re.compile(rf"{re.escape(oracle.MARK)}-(?P<number>\d+)\b")
_OVERRIDE = re.compile(r"\boverride\b.*\bfun\b")
_COMMENT = ("*", "//", "/*")
_DECLARED = re.compile(r"\bfun\b[^=(]*?[\s.](?P<name>`[^`]+`|\w+)\s*\(")


@dataclass(frozen=True, order=True)
class Declared:
    """One function header in the source text."""

    file: str
    line: int
    name: str
    is_override: bool

    @property
    def id(self) -> str:
        return f"{self.file}:{self.line}:{self.name}"


class CompileFailed(Exception):
    """The marked sources did not compile, so the compiler gave no complete set of uses."""

    def __init__(self, reason: str, output: str) -> None:
        super().__init__(reason)
        self.output = output


def declared(files: Mapping[str, Sequence[str]]) -> tuple[Declared, ...]:
    """Every header line that declares exactly one function and that has no deprecation of its own."""
    found = []
    for file, lines in sorted(files.items()):
        for number, written in enumerate(lines, 1):
            text = _without_text(written)
            header = _DECLARED.search(text)
            if header is None or text.lstrip().startswith(_COMMENT):
                continue
            name = header["name"].strip("`")
            if len(list(truth.header_pattern(name).finditer(text))) == 1 and not _is_deprecated(lines, number):
                found.append(Declared(file, number, name, _OVERRIDE.search(text) is not None))
    return tuple(found)


_TEXT = re.compile(r'"(?:[^"\\]|\\.)*"')


def _without_text(line: str) -> str:
    """The line with each string literal blanked, so that no word in a string reads as code. No column moves."""
    return _TEXT.sub(lambda found: f'"{" " * (len(found[0]) - 2)}"', line)


def _is_deprecated(lines: Sequence[str], header: int) -> bool:
    """Whether the header line, or what belongs to it directly above, holds @Deprecated. An annotation can span lines, and a comment can follow it."""
    first, start = header - 1, header - 1
    depth = 0
    while start > 0:
        start -= 1
        text = _without_text(lines[start]).strip()
        if not text or text.startswith(_COMMENT):
            continue
        depth += text.count(")") - text.count("(")
        if depth <= 0 and not text.startswith(("@", "context(")):
            break
        if depth <= 0:
            first, depth = start, 0
    return any("@Deprecated" in text for text in lines[first:header])


def mark(files: Mapping[str, Sequence[str]], functions: Sequence[Declared]) -> dict[str, list[str]]:
    """The files with a numbered mark before each `fun`. No line moves."""
    marked = {file: list(files[file]) for file in {function.file for function in functions}}
    for number, function in enumerate(functions):
        text = marked[function.file][function.line - 1]
        at = next(truth.header_pattern(function.name).finditer(_without_text(text))).start()
        marked[function.file][function.line - 1] = f'{text[:at]}@Deprecated("{oracle.MARK}-{number}") {text[at:]}'
    return marked


def parse(output: str, checkout: Path, functions: Sequence[Declared], marked: Mapping[str, Sequence[str]],
          read: Callable[[str, int], str]) -> tuple[oracle.Compiled, ...]:
    """The uses of each function. Columns count the marks, so a marked file is read as the compiler saw it."""
    root = checkout.resolve()
    uses: list[set[oracle.Use]] = [set() for _ in functions]
    for raw in output.splitlines():
        warning = oracle._KOTLIN_WARNING.match(raw)
        numbered = NUMBERED.search(warning["message"]) if warning else None
        if warning is None or numbered is None:
            continue
        path, line, column = Path(warning["path"]).relative_to(root).as_posix(), int(warning["line"]), int(warning["column"])
        text = marked[path][line - 1] if path in marked else read(path, line)
        uses[int(numbered["number"])].add(oracle.Use(path, line, column, oracle.use_kind(text, column)))
    return tuple(oracle.Compiled(f.id, frozenset(found)) for f, found in zip(functions, uses, strict=True))


def probe(checkout: Path, module: str, tasks: Sequence[str]) -> tuple[oracle.Compiled, ...]:
    """Mark every function under the module's main sources, compile once, and put each file back.

    The compile is never incremental and always runs every task. An incremental compile prints warnings only for the files
    that it compiles again, so after an earlier marked build it loses uses without an error.
    """
    originals = {p: p.read_bytes() for p in sorted((checkout / module / "src" / "main").rglob("*.kt"))}
    files = {p.relative_to(checkout).as_posix(): body.decode("utf-8").split("\n") for p, body in originals.items()}
    functions = declared(files)
    marked = mark(files, functions)
    output = compile_changed(checkout, marked, [*oracle.gradle_command(tasks, None, incremental=False), "--rerun-tasks"], os.environ)
    return parse(output, checkout, functions, marked, truth.line_reader(checkout))


def compile_changed(checkout: Path, changed: Mapping[str, Sequence[str]], command: Sequence[str], environment: Mapping[str, str]) -> str:
    """The output of one build of the checkout with other text in some files. Each file gets its own bytes back."""
    oracle._require_clean(checkout)
    originals = {file: (checkout / file).read_bytes() for file in changed}
    try:
        for file, lines in changed.items():
            (checkout / file).write_text("\n".join(lines), encoding="utf-8", newline="")
        completed = subprocess.run(command, cwd=checkout, capture_output=True, text=True, env=environment)
    finally:
        for file, body in originals.items():
            (checkout / file).write_bytes(body)
    oracle._require_clean(checkout)
    output = completed.stdout + completed.stderr
    if completed.returncode != 0:
        raise CompileFailed(oracle.first_error(output, checkout), output)
    return output


def lines_used(probe: oracle.Compiled) -> frozenset[tuple[str, oracle.UseKind]]:
    """The Kotlin lines of the uses. Columns differ between a batch and a single probe, because the marks move them."""
    return frozenset((use.site, use.kind) for use in probe.uses if use.path.endswith(".kt"))


def differences(left: Iterable[oracle.Probe], right: Iterable[oracle.Probe]) -> tuple[int, dict[str, list[list[str]]]]:
    """How many functions both sides compiled, and for each one that differs, the lines on only one side."""
    ours = {p.id: lines_used(p) for p in left if isinstance(p, oracle.Compiled)}
    theirs = {p.id: lines_used(p) for p in right if isinstance(p, oracle.Compiled)}
    shared = ours.keys() & theirs.keys()
    return len(shared), {
        i: [sorted(f"{s} {k.value}" for s, k in ours[i] - theirs[i]), sorted(f"{s} {k.value}" for s, k in theirs[i] - ours[i])]
        for i in sorted(shared)
        if ours[i] != theirs[i]
    }


def read_batch(path: Path) -> tuple[oracle.Probe, ...]:
    return tuple(oracle.decode_probe(record) for record in json.loads(path.read_text(encoding="utf-8")))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    run = commands.add_parser("probe")
    run.add_argument("--checkout", type=Path, required=True)
    run.add_argument("--module", required=True)
    run.add_argument("--task", action="append", required=True)
    run.add_argument("--out", type=Path, required=True)
    for name, other in (("compare", "--frozen"), ("same", "--other")):
        command = commands.add_parser(name)
        command.add_argument("--batch", type=Path, required=True)
        command.add_argument(other, dest="other", type=Path, required=True)
    arguments = parser.parse_args()
    if arguments.command == "probe":
        probes = probe(arguments.checkout.resolve(), arguments.module, arguments.task)
        arguments.out.write_text(json.dumps([p.encode() for p in probes]) + "\n", encoding="utf-8")
        print(json.dumps({"functions": len(probes), "uses": sum(len(p.uses) for p in probes)}))
        return
    other = oracle.load_frozen(arguments.other).probes if arguments.command == "compare" else read_batch(arguments.other)
    shared, found = differences(read_batch(arguments.batch), other)
    print(json.dumps({"compared": shared, "different": len(found), "differences": found}, indent=1))


if __name__ == "__main__":
    main()
