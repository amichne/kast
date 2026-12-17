#!/usr/bin/env python3
"""Project the shipped Kast skill into the checkout at `.agents/skills/kast` and `.claude/skills/kast`.

`agent-tools/skills/kast` stays the only authored copy. This projection copies each of its regular
files byte for byte into each target and keeps the executable bit, so an agent that reads
`.agents/skills` (Codex) or `.claude/skills` (Claude Code) in this checkout loads the skill that the
plugin ships from the same revision. The plugin build adds the
product version to the shipped front matter; the checkout copy has no product version and keeps the
authored front matter. Run it through `mise run generated --write checkout-skill`.
"""

from __future__ import annotations

import shutil
import stat
import sys
from collections.abc import Sequence
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path, PurePosixPath

ROOT = Path(__file__).resolve().parents[3]
SOURCE = PurePosixPath("agent-tools/skills/kast")
# Each agent reads its own directory; every target receives the same bytes.
TARGETS = (PurePosixPath(".agents/skills/kast"), PurePosixPath(".claude/skills/kast"))
# The shipped skill is a few files; a larger tree means the source is not the skill.
MAXIMUM_FILES = 32
EXECUTABLE = 0o755
REGULAR = 0o644


class Refusal(StrEnum):
    SOURCE_ABSENT = "SOURCE_ABSENT"  # the authored skill directory does not exist
    NO_SKILL = "NO_SKILL"  # the authored directory has no SKILL.md
    NOT_REGULAR = "NOT_REGULAR"  # a symbolic link, device, or other entry the projection cannot copy
    TOO_MANY_FILES = "TOO_MANY_FILES"
    TARGET_NOT_DIRECTORY = "TARGET_NOT_DIRECTORY"  # the target exists as something other than a real directory


@dataclass(frozen=True, slots=True)
class Refused:
    refusal: Refusal
    path: str


@dataclass(frozen=True, slots=True)
class Member:
    path: PurePosixPath  # relative to the skill directory
    executable: bool


@dataclass(frozen=True, slots=True)
class Projected:
    members: tuple[Member, ...]


def members(source: Path) -> tuple[Member, ...] | Refused:
    """Every regular file under the authored skill, in a stable order."""
    if source.is_symlink() or not source.is_dir():
        return Refused(Refusal.SOURCE_ABSENT, str(SOURCE))
    found: list[Member] = []
    for entry in sorted(source.rglob("*")):
        relative = PurePosixPath(entry.relative_to(source).as_posix())
        if entry.is_symlink() or not (entry.is_dir() or entry.is_file()):
            return Refused(Refusal.NOT_REGULAR, str(SOURCE / relative))
        if entry.is_file():
            found.append(Member(relative, bool(entry.stat().st_mode & stat.S_IXUSR)))
        if len(found) > MAXIMUM_FILES:
            return Refused(Refusal.TOO_MANY_FILES, str(SOURCE))
    if PurePosixPath("SKILL.md") not in {member.path for member in found}:
        return Refused(Refusal.NO_SKILL, str(SOURCE / "SKILL.md"))
    return tuple(found)


def project(root: Path) -> Projected | Refused:
    source = root / SOURCE
    selected = members(source)
    if isinstance(selected, Refused):
        return selected
    # Admit every target before writing any, so a refusal leaves all of them as they were.
    for target in TARGETS:
        path = root / target
        if path.is_symlink() or (path.exists() and not path.is_dir()):
            return Refused(Refusal.TARGET_NOT_DIRECTORY, str(target))
    for target in TARGETS:
        path = root / target
        # Replace the whole target so a file removed from the source leaves the projection too.
        if path.exists():
            shutil.rmtree(path)
        for member in selected:
            destination = path / member.path
            destination.parent.mkdir(parents=True, exist_ok=True)
            _ = destination.write_bytes((source / member.path).read_bytes())
            destination.chmod(EXECUTABLE if member.executable else REGULAR)
    return Projected(selected)


def describe(outcome: Projected | Refused) -> str:
    match outcome:
        case Projected(projected):
            return (f"checkout-skill: wrote {len(projected)} files from {SOURCE} to "
                    f"{', '.join(map(str, TARGETS))}")
        case Refused(refusal, path):
            return f"checkout-skill: refused {refusal.value} {path}"


def main(arguments: Sequence[str] | None = None, root: Path = ROOT) -> int:
    if list(sys.argv[1:] if arguments is None else arguments):
        print("checkout-skill: takes no arguments", file=sys.stderr)
        return 64
    outcome = project(root)
    print(describe(outcome), file=sys.stderr if isinstance(outcome, Refused) else sys.stdout)
    return 1 if isinstance(outcome, Refused) else 0


if __name__ == "__main__":
    sys.exit(main())
