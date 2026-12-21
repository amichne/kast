"""Verify and emit the exact patches from the active navigation edit tasks."""

import argparse
import csv
import hashlib
import re
import subprocess
import sys
import tempfile
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path

import agent_navigation as study
import compiler_oracle as oracle
from agent_navigation import Arm, Runner

DATA = study.DATA / "edits"
TEST_COUNTS = {"cookie": 46, "lens": 66, "mapping": 66}
TASKS = tuple(TEST_COUNTS)


@dataclass(frozen=True)
class Change:
    site: str
    column: int
    before: str
    after: str

    def __post_init__(self) -> None:
        if (self.column < 1 or not self.before or self.before == self.after
                or not re.fullmatch(r"core/(?:[\w-]+/)+[\w-]+\.kt:[1-9][0-9]*", self.site)):
            raise ValueError(f"Invalid edit at {self.site}")


def changes(task: str) -> list[Change]:
    with (DATA / "changes.tsv").open() as src:
        return [Change(site, int(col), old, new)
                for key, site, col, old, new in csv.reader(src, delimiter="\t", quoting=csv.QUOTE_NONE)
                if key == task]


def patch(checkout: Path, edits: list[Change], omitted: str) -> bytes:
    """Rebuild the Git patch in a temporary directory. The participant checkout stays untouched."""
    sites = {edit.site for edit in edits}
    if not sites or len(sites) != len(edits) or (omitted != "-" and omitted not in sites):
        raise ValueError("Empty, repeated or unknown change")
    files = defaultdict(list)
    for edit in edits:
        if edit.site != omitted:
            files[edit.site.rsplit(":", 1)[0]].append(edit)
    chunks = []
    with tempfile.TemporaryDirectory() as folder:
        for name in sorted(files):
            source = checkout / name
            if not source.resolve().is_relative_to(checkout.resolve()):
                raise ValueError("File outside checkout")
            original = source.read_text()
            lines = original.splitlines(keepends=True)
            for edit in files[name]:
                index = int(edit.site.rsplit(":", 1)[1]) - 1
                start = edit.column - 1
                if index >= len(lines) or not lines[index].startswith(edit.before, start):
                    raise ValueError(f"Source drift at {edit.site}")
                line = lines[index]
                lines[index] = line[:start] + edit.after + line[start + len(edit.before):]
            for side, text in (("a", original), ("b", "".join(lines))):
                path = Path(folder) / side / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text)
            diff = subprocess.run(["git", "diff", "--no-index", "--no-prefix", "--abbrev=7", "--",
                                   f"a/{name}", f"b/{name}"], cwd=folder, stdout=subprocess.PIPE, timeout=10)
            if diff.returncode != 1:
                raise ValueError(f"Expected a changed file: {name}")
            chunks.append(diff.stdout)
    return b"".join(chunks)


def prompt(task: str, arm: Arm) -> str:
    if task not in TASKS:
        raise ValueError(f"Unknown migration: {task}")
    text = (DATA / f"{task}.txt").read_text()
    if arm == Arm.KAST:
        text += (DATA / "kast.txt").read_text().replace("SCOPE", "core" if task == "mapping" else "core/core")
    return text


def sessions() -> dict[str, dict[str, str]]:
    pending = {(task, runner, arm) for task in TASKS for runner in Runner for arm in Arm}
    results = {}
    with (DATA / "runs.tsv").open() as src:
        for row in csv.DictReader(src, delimiter="\t"):
            runner = Runner((row["model"], row["effort"]))
            arm = Arm(row["arm"])
            task = row["task"]
            key = task, runner, arm
            if key not in pending:
                raise ValueError(f"Unexpected or repeated session: {key}")
            pending.remove(key)
            study.require_build(row["build"])
            study.exposure(row["inspections"].replace(" ", "\n").replace(":", "\t"), arm)
            sites = {change.site for change in changes(task)}
            if row["omitted"] != "-" and row["omitted"] not in sites:
                raise ValueError(f"Unknown omitted line: {key}")
            if int(row["lines"]) != len(sites) - (row["omitted"] != "-"):
                raise ValueError(f"Wrong line count: {key}")
            if row["format"] not in {"standard", "alternate"}:
                raise ValueError(f"Unknown submission format: {key}")
            if (row["outcome"], int(row["tests"])) not in {("pass", TEST_COUNTS[task]), ("compile-error", 0)}:
                raise ValueError(f"Inconsistent test outcome: {key}")
            results[f"{task}-{runner.name.lower()}-{arm}"] = row
    if pending or len({row["build"] for row in results.values()}) != 1:
        raise ValueError(f"Missing session or inconsistent build: {pending}")
    return results


def replay(checkout: Path, session: str | None) -> None:
    oracle._require_revision(checkout, study.nav.REVISION)
    records = sessions()
    for name in ([session] if session else records):
        row = records[name]
        diff = patch(checkout, changes(row["task"]), row["omitted"])
        if hashlib.sha256(diff).hexdigest() != row["diff_sha256"]:
            raise ValueError(f"Patch hash mismatch for {name}")
        if session:
            sys.stdout.buffer.write(diff)
        else:
            print(name, "verified patch,", "recorded outcome", row["outcome"], "tests", row["tests"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--checkout", type=Path, help="Reconstruct all recorded diffs on the clean pinned revision")
    mode.add_argument("--prompt", nargs=2, metavar=("TASK", "ARM"), help="Emit the participant instructions")
    parser.add_argument("--patch", choices=sessions(), help="Write one verified patch to stdout")
    args = parser.parse_args()
    if args.prompt:
        print(prompt(args.prompt[0], Arm(args.prompt[1])), end="")
    else:
        replay(args.checkout, args.patch)
