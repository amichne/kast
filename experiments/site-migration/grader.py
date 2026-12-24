"""Grade one episode patch against the compiler's site list of its task.

The grader receives only the patch, the account file if the arm wrote one, and a clean checkout at the base
commit. It applies the patch, asks the compiler again for the uses of the unchanged old declaration, and
gives each site of the base commit one outcome. A site is still bound when the compiler still resolves a use
to the old declaration there. That count is the primary measure. Kast is never asked.

Usage:
  python grader.py grade --task-file tasks.json --task ID --checkout DIR --patch patch.diff \\
      [--account site-account.json] --java-home DIR [--gradle-home DIR] --out grade.json
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

import site_oracle
from site_oracle import Compiled, CompileFailed, Declaration, NotAnnotatable, TaskError, site_key

SCHEMA = "kast.eval.site-migration.grade.v1"
ACCOUNT_FILE = "site-account.json"
_HUNK = re.compile(r"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")


@dataclass(frozen=True)
class Hunk:
    """One change of a file: `old_count` lines from `old_start` become the `added` lines from `new_start`."""

    old_start: int
    old_count: int
    new_start: int
    removed: tuple[str, ...]
    added: tuple[str, ...]

    def holds_old(self, line: int) -> bool:
        return self.old_count > 0 and self.old_start <= line < self.old_start + self.old_count

    def holds_new(self, line: int) -> bool:
        return bool(self.added) and self.new_start <= line < self.new_start + len(self.added)


@dataclass(frozen=True)
class FileChange:
    old_path: str | None  # None for a new file.
    new_path: str | None  # None for a deleted file.
    hunks: tuple[Hunk, ...]


@dataclass(frozen=True)
class Kept:
    """The old line is unchanged, at `line` of `path` after the patch."""

    path: str
    line: int


@dataclass(frozen=True)
class Edited:
    """The old line is removed or replaced. `path` is None when its file is deleted."""

    path: str | None
    hunk: Hunk | None


OldLine = Kept | Edited


class LineMap:
    """Where each line of the base commit is after a patch, read from a `git diff -U0 -M` of the two trees."""

    def __init__(self, changes: Sequence[FileChange]):
        self._by_old = {change.old_path: change for change in changes if change.old_path is not None}
        self._by_new = {change.new_path: change for change in changes if change.new_path is not None}

    @staticmethod
    def parse(diff: str) -> LineMap:
        changes: list[FileChange] = []
        old: str | None = None
        new: str | None = None
        hunks: list[Hunk] = []
        header: tuple[int, int, int] | None = None
        removed: list[str] = []
        added: list[str] = []
        started = False

        def close_hunk() -> None:
            nonlocal header
            if header is not None:
                hunks.append(Hunk(header[0], header[1], header[2], tuple(removed), tuple(added)))
                removed.clear()
                added.clear()
                header = None

        def close_file() -> None:
            close_hunk()
            if started:
                changes.append(FileChange(old, new, tuple(hunks)))
                hunks.clear()

        for line in diff.split("\n"):
            if line.startswith("diff --git "):
                close_file()
                started, old, new = True, None, None
                names = re.match(r"diff --git a/(.*) b/(.*)$", line)
                if names and names[1] == names[2]:
                    old = new = names[1]
            elif header is None and line.startswith("rename from "):
                old = line[len("rename from "):]
            elif header is None and line.startswith("rename to "):
                new = line[len("rename to "):]
            elif header is None and line.startswith("--- "):
                old = None if line == "--- /dev/null" else line[len("--- a/"):]
            elif header is None and line.startswith("+++ "):
                new = None if line == "+++ /dev/null" else line[len("+++ b/"):]
            elif line.startswith("@@ "):
                close_hunk()
                found = _HUNK.match(line)
                if found is None:
                    raise TaskError("MALFORMED_DIFF", f"cannot read the hunk header {line!r}")
                old_count = 1 if found[2] is None else int(found[2])
                new_count = 1 if found[4] is None else int(found[4])
                # With no line on a side, git names the line before the change.
                old_start = int(found[1]) if old_count else int(found[1]) + 1
                new_start = int(found[3]) if new_count else int(found[3]) + 1
                header = (old_start, old_count, new_start)
            elif header is not None and line.startswith("-"):
                removed.append(line[1:])
            elif header is not None and line.startswith("+"):
                added.append(line[1:])
        close_file()
        return LineMap(changes)

    def forward(self, path: str, line: int) -> OldLine:
        """Where line `line` of `path` at the base commit is after the patch."""
        change = self._by_old.get(path)
        if change is None:
            return Kept(path, line)
        if change.new_path is None:
            return Edited(None, None)
        shift = 0
        for hunk in change.hunks:
            if hunk.holds_old(line):
                return Edited(change.new_path, hunk)
            if hunk.old_start <= line:
                shift += len(hunk.added) - hunk.old_count
        return Kept(change.new_path, line + shift)

    def added_in(self, path: str, line: int) -> Hunk | None:
        """The hunk that added line `line` of `path` after the patch, or None for a line of the base commit."""
        change = self._by_new.get(path)
        if change is None:
            return None
        return next((hunk for hunk in change.hunks if hunk.holds_new(line)), None)

    def whole_new_file(self, path: str) -> bool:
        change = self._by_new.get(path)
        return change is not None and change.old_path is None

    def replacement(self, path: str, line: int) -> str | None:
        """The text that replaces an edited base line, with white space folded. None for an unchanged line."""
        match self.forward(path, line):
            case Kept():
                return None
            case Edited(hunk=None):
                return ""
            case Edited(hunk=hunk) if hunk is not None:
                if len(hunk.added) == hunk.old_count:
                    return fold(hunk.added[line - hunk.old_start])
                return fold(" ".join(hunk.added))
        raise AssertionError("unreachable")


def fold(text: str) -> str:
    return " ".join(text.split())


class Outcome(Enum):
    """What the patch did to one site of the base commit."""

    MIGRATED = "MIGRATED"  # The compiler no longer resolves a use to the old declaration there.
    MISSED = "MISSED"  # The line is unchanged and still bound to the old declaration.
    STILL_BOUND = "STILL_BOUND"  # The line was edited, and an added line of the same change is still bound.
    UNCHANGED_LINE = "UNCHANGED_LINE"  # No compiler result: the line is unchanged.
    EDITED_UNVERIFIED = "EDITED_UNVERIFIED"  # No compiler result: the line was edited.


BOUND = frozenset({Outcome.MISSED, Outcome.STILL_BOUND, Outcome.UNCHANGED_LINE})


class Basis(Enum):
    COMPILER = "COMPILER"  # The patched tree compiled with the mark. Outcomes come from the compiler.
    LINE = "LINE"  # The patched tree gave no compiler result. Outcomes come from the diff alone.


def classify(site_list: Sequence[str], residual: Sequence[str], lines: LineMap) -> tuple[dict[str, Outcome], list[str]]:
    """Give each base site its outcome from the uses that the compiler still reports after the patch.

    Returns the outcomes and the new uses: residual uses on added lines that replace no listed site.
    """
    after = set(residual)
    outcomes: dict[str, Outcome] = {}
    claimed: set[str] = set()
    edited: dict[int, list[str]] = {}
    hunks: dict[int, tuple[str, Hunk]] = {}
    for site in site_list:
        path, line = site_key(site)
        match lines.forward(path, line):
            case Kept(path=new_path, line=new_line):
                now = f"{new_path}:{new_line}"
                outcomes[site] = Outcome.MISSED if now in after else Outcome.MIGRATED
                claimed.add(now)
            case Edited(path=None):
                outcomes[site] = Outcome.MIGRATED
            case Edited(path=new_path, hunk=hunk) if new_path is not None and hunk is not None:
                outcomes[site] = Outcome.MIGRATED
                edited.setdefault(id(hunk), []).append(site)
                hunks[id(hunk)] = (new_path, hunk)
    new_uses: list[str] = []
    for use in sorted(after - claimed, key=site_key):
        path, line = site_key(use)
        hunk = lines.added_in(path, line)
        waiting = [site for site in edited.get(id(hunk), []) if outcomes[site] is Outcome.MIGRATED] if hunk else []
        if waiting:
            outcomes[waiting[0]] = Outcome.STILL_BOUND
        else:
            new_uses.append(use)
    return outcomes, new_uses


def classify_by_line(site_list: Sequence[str], lines: LineMap) -> dict[str, Outcome]:
    """The outcomes when the patched tree gives no compiler result."""
    outcomes = {}
    for site in site_list:
        match lines.forward(*site_key(site)):
            case Kept():
                outcomes[site] = Outcome.UNCHANGED_LINE
            case Edited():
                outcomes[site] = Outcome.EDITED_UNVERIFIED
    return outcomes


class AccountState(Enum):
    ABSENT = "ABSENT"  # The arm wrote no account file.
    MALFORMED = "MALFORMED"  # The file is not the JSON that the prompt asks for.
    EQUAL = "EQUAL"  # The accounted sites are exactly the compiler's sites.
    DIFFERENT = "DIFFERENT"


def compare_account(text: str | None, site_list: Sequence[str]) -> dict[str, object]:
    """Compare the sites that the arm accounted for, changed plus residue, with the compiler's list.

    A site is a file and a line. One line can hold two uses, and an account can give it a row for each, so repeated
    rows do not make an account different. Their number is recorded.
    """
    if text is None:
        return {"state": AccountState.ABSENT.value}
    try:
        rows = json.loads(text)
    except json.JSONDecodeError as error:
        return {"state": AccountState.MALFORMED.value, "reason": f"not JSON: {error.msg}"}
    statuses = {"changed", "residue"}
    if not isinstance(rows, list) or not all(
        isinstance(row, dict) and isinstance(row.get("file"), str) and isinstance(row.get("line"), int)
        and not isinstance(row.get("line"), bool) and isinstance(row.get("status"), str) and row["status"] in statuses for row in rows
    ):
        return {"state": AccountState.MALFORMED.value, "reason": "each row needs file, line and a status of changed or residue"}
    accounted = {f"{row['file'].removeprefix('./')}:{row['line']}" for row in rows}
    expected = set(site_list)
    state = AccountState.EQUAL if accounted == expected else AccountState.DIFFERENT
    return {
        "state": state.value,
        "rows": len(rows),
        "repeated_rows": len(rows) - len(accounted),
        "changed": sum(row["status"] == "changed" for row in rows),
        "residue": sum(row["status"] == "residue" for row in rows),
        "residue_without_reason": sum(row["status"] == "residue" and not str(row.get("reason", "")).strip() for row in rows),
        "missing": sorted(expected - accounted, key=site_key),
        "extra": sorted(accounted - expected, key=site_key),
    }


def git(checkout: Path, *arguments: str, stdin: str | None = None) -> subprocess.CompletedProcess[str]:
    return subprocess.run(["git", *arguments], cwd=checkout, capture_output=True, text=True, input=stdin)


def require_clean(checkout: Path, base: str) -> None:
    head = git(checkout, "rev-parse", "HEAD").stdout.strip()
    if head != base:
        raise TaskError("REVISION_CHANGED", f"the checkout is at {head or 'no commit'}, not the base commit {base}")
    status = git(checkout, "status", "--porcelain").stdout
    if status.strip():
        raise TaskError("CHECKOUT_NOT_CLEAN", f"the grade checkout has changes:\n{status}")


def restore(checkout: Path, base: str) -> None:
    git(checkout, "reset", "--hard", base)
    git(checkout, "clean", "-fdq")


def grade(task: Mapping[str, object], checkout: Path, patch: str, account: str | None, env: Mapping[str, str]) -> dict[str, object]:
    """Apply the patch to the clean base checkout, probe the compiler, and return the grade record."""
    declaration = Declaration.decode(task["declaration"])
    base = str(task["base_commit"])
    oracle_block = task["oracle"]
    assert isinstance(oracle_block, dict)
    site_list: list[str] = list(oracle_block["sites"])
    must: list[str] = list(oracle_block["must_migrate"])
    fix_text: dict[str, str] = dict(oracle_block["fix_text"])
    require_clean(checkout, base)
    record: dict[str, object] = {"schema": SCHEMA, "task": task["id"], "sites": len(site_list), "must_migrate": len(must)}
    record["account"] = compare_account(account, site_list)
    if not patch.strip():
        record.update(patch_state="EMPTY", basis=Basis.LINE.value)
        outcomes = classify_by_line(site_list, LineMap([]))
        return finish(record, outcomes, must, [], LineMap([]), fix_text)
    try:
        applied = git(checkout, "apply", "--whitespace=nowarn", "--exclude", ACCOUNT_FILE, "-", stdin=patch)
        if applied.returncode != 0:
            record.update(patch_state="DOES_NOT_APPLY", basis=Basis.LINE.value, reason=applied.stderr[-500:])
            outcomes = classify_by_line(site_list, LineMap([]))
            return finish(record, outcomes, must, [], LineMap([]), fix_text)
        git(checkout, "add", "-A")
        lines = LineMap.parse(git(checkout, "diff", "--cached", "-U0", "-M", base).stdout)
        git(checkout, "reset", "-q")
        command = site_oracle.gradle_command(list(task["compile_tasks"]))
        result, seconds, output = site_oracle.probe(checkout, declaration, command, env)
        record["probe_seconds"] = seconds
        match result:
            case Compiled(uses=uses):
                record.update(patch_state="COMPILED", basis=Basis.COMPILER.value)
                outcomes, new_uses = classify(site_list, site_oracle.sites(uses), lines)
            case CompileFailed(reason=reason):
                record.update(patch_state="COMPILE_FAILED", basis=Basis.LINE.value, reason=reason)
                outcomes, new_uses = classify_by_line(site_list, lines), []
            case NotAnnotatable():
                record.update(patch_state="DECLARATION_ALTERED", basis=Basis.LINE.value, reason=output)
                outcomes, new_uses = classify_by_line(site_list, lines), []
        return finish(record, outcomes, must, new_uses, lines, fix_text)
    finally:
        restore(checkout, base)


def finish(record: dict[str, object], outcomes: Mapping[str, Outcome], must: Sequence[str], new_uses: Sequence[str],
           lines: LineMap, fix_text: Mapping[str, str]) -> dict[str, object]:
    """Add the counts. The primary measure counts the must-migrate sites that are still bound."""
    counts = {outcome.value: sum(outcomes[site] is outcome for site in must) for outcome in Outcome}
    differs = []
    for site in must:
        mine = lines.replacement(*site_key(site))
        if mine is not None and outcomes[site] is not Outcome.STILL_BOUND and site in fix_text and mine != fix_text[site]:
            differs.append({"site": site, "episode": mine, "fix": fix_text[site]})
    record.update(
        outcomes={site: outcomes[site].value for site in sorted(outcomes, key=site_key)},
        must_migrate_counts=counts,
        still_bound=sum(outcomes[site] in BOUND for site in must),
        still_bound_sites=[site for site in must if outcomes[site] in BOUND],
        new_uses=list(new_uses),
        differs_from_fix=differs,
    )
    return record


def command_grade(arguments: argparse.Namespace) -> None:
    task = site_oracle.load_task(arguments.task_file, arguments.task)
    env = site_oracle.build_environment(arguments.java_home, arguments.gradle_home)
    account = arguments.account.read_text(encoding="utf-8", errors="replace") if arguments.account and arguments.account.is_file() else None
    record = grade(task, arguments.checkout.resolve(), arguments.patch.read_text(encoding="utf-8"), account, env)
    arguments.out.write_text(json.dumps(record, indent=1, sort_keys=True) + "\n", encoding="utf-8")
    print(json.dumps({key: record[key] for key in ("task", "patch_state", "basis", "still_bound", "must_migrate")}))


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    grade_parser = commands.add_parser("grade")
    grade_parser.add_argument("--task-file", type=Path, required=True)
    grade_parser.add_argument("--task", required=True)
    grade_parser.add_argument("--checkout", type=Path, required=True)
    grade_parser.add_argument("--patch", type=Path, required=True)
    grade_parser.add_argument("--account", type=Path)
    grade_parser.add_argument("--java-home", type=Path, required=True)
    grade_parser.add_argument("--gradle-home", type=Path)
    grade_parser.add_argument("--out", type=Path, required=True)
    grade_parser.set_defaults(run=command_grade)
    arguments = parser.parse_args(argv)
    arguments.run(arguments)


if __name__ == "__main__":
    main(sys.argv[1:])
