"""What one agent session can see and change, and the sandbox that enforces it: Landlock on Linux and `sandbox-exec` on macOS.

Both need no root and no mounts, and both hold for everything that the session starts.

A `View` marks some paths. The nearest marked path at or above a file decides if the session can read it, so a session can read its own
directory inside a hidden one. Both systems enforce the same view, except for names. Landlock cannot list a directory that holds
a hidden path, and macOS can.
"""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

import tool_suites_landlock as landlock
from tool_suites_landlock import Access, NoIsolation, Rule


class Mark(Enum):
    """What a session gets from a path and everything below it, up to the next mark."""

    SHOWN = "shown"
    # The session can list the directories, and it can open no file.
    NAMES = "names"
    HIDDEN = "hidden"


@dataclass(frozen=True)
class View:
    marks: Mapping[Path, Mark]
    # A session can change only these.
    writable: frozenset[Path]

    @staticmethod
    def of(shown: Iterable[Path], names: Iterable[Path], hidden: Iterable[Path], writable: Iterable[Path]) -> View:
        """A path with two marks gets the stricter one. A symbolic link gives no access of its own, so only real paths count."""
        marked = ((Mark.SHOWN, [Path("/"), *shown]), (Mark.NAMES, names), (Mark.HIDDEN, hidden))
        return View({path.resolve(): mark for mark, paths in marked for path in paths}, frozenset(path.resolve() for path in writable))


class System(Enum):
    LINUX = "landlock"
    MACOS = "sandbox-exec"

    @staticmethod
    def here() -> System:
        match sys.platform:
            case "linux":
                return System.LINUX
            case "darwin":
                return System.MACOS
            case other:
                raise NoIsolation(f"NO_ISOLATION: the sessions need Linux or macOS, and this is {other}")


# Linux.


def open_around(root: Path, closed: Iterable[Path]) -> list[Path]:
    """The largest paths below `root` that hold no closed path. Together they are all of `root` except the closed paths."""
    # Landlock permits a whole directory, and no rule can take a part of it back.
    inside = {path for path in closed if path.is_relative_to(root)}
    if root in inside:
        return []
    if not inside:
        return [root]
    try:
        with os.scandir(root) as entries:
            children = sorted(Path(entry.path) for entry in entries if not entry.is_symlink())
    except PermissionError:
        # This user cannot list the directory, so what it holds stays refused.
        return []
    return [path for child in children for path in open_around(child, inside)]


def landlock_rules(view: View) -> landlock.Rules:
    rules: list[Rule] = []
    for shown in (path for path, mark in view.marks.items() if mark is Mark.SHOWN):
        inside = {path: mark for path, mark in view.marks.items() if path != shown and path.is_relative_to(shown)}
        rules += [Rule(path, Access.READ) for path in open_around(shown, inside)]
        # The rules above list no directory that holds a mark. One rule for the whole directory can, if nothing in it is hidden.
        if inside and set(inside.values()) == {Mark.NAMES}:
            rules.append(Rule(shown, Access.LIST))
    rules += [Rule(path, Access.LIST) for path, mark in view.marks.items() if mark is Mark.NAMES]
    return (*rules, *(Rule(path, access) for path in sorted(view.writable) for access in (Access.LIST, Access.WRITE)))


# macOS.


def _quoted(path: Path) -> str:
    text = str(path)
    if not text.isprintable():
        raise NoIsolation(f"NO_ISOLATION: {text!r} holds a character that a sandbox profile cannot name")
    return '"' + text.replace("\\", "\\\\").replace('"', '\\"') + '"'


def _marked(path: Path, mark: Mark) -> str:
    below = f"(subpath {_quoted(path)})"
    match mark:
        case Mark.SHOWN:
            return f"(allow file-read-data process-exec* {below})"
        case Mark.NAMES:
            return f"(allow file-read-data {below})\n(deny file-read-data process-exec* (require-all {below} (vnode-type REGULAR-FILE)))"
        case Mark.HIDDEN:
            # Without the refusal to start, a session could still run a program that it cannot read.
            return f"(deny file-read-data process-exec* {below})"


# The `bash` and `sh` of macOS ignore TMPDIR. They write each here-document to `sh-thd-NUMBER` in a system directory that they first test
# for writing, and remove it at once.
_HERE_DOCUMENTS = """(allow file-write-data (literal "/private/tmp") (literal "/private/var/tmp"))
(allow file-read-data file-write* (regex #"^/private/(var/)?tmp/sh-thd"))"""


def seatbelt_profile(view: View) -> str:
    """The profile for `sandbox-exec`. The last rule that fits a path decides, so the deeper paths come later."""
    marks = (_marked(path, mark) for path, mark in sorted(view.marks.items(), key=lambda marked: len(marked[0].parts)))
    writable = (f"(allow file-write* (subpath {_quoted(path)}))" for path in sorted(view.writable))
    return "\n".join(("(version 1)", "(allow default)", *marks, "(deny file-write*)", *writable, _HERE_DOCUMENTS)) + "\n"


# Both.


@dataclass(frozen=True)
class Sandbox:
    """A view that a file holds in the form of this system."""

    system: System
    rules: Path

    @staticmethod
    def write(view: View, path: Path) -> Sandbox:
        system = System.here()
        match system:
            case System.LINUX:
                text = landlock.written(landlock_rules(view))
            case System.MACOS:
                text = seatbelt_profile(view)
        path.write_text(text, encoding="utf-8")
        return Sandbox(system, path)

    def around(self, command: Sequence[str]) -> list[str]:
        """The command line that runs the command in the sandbox."""
        match self.system:
            case System.LINUX:
                return [sys.executable, "-I", str(Path(landlock.__file__).resolve()), str(self.rules), *command]
            case System.MACOS:
                program = shutil.which("sandbox-exec")
                if program is None:
                    raise NoIsolation("NO_ISOLATION: sandbox-exec is not on PATH")
                return [program, "-f", str(self.rules), *command]


class Seen(Enum):
    """What a session finds when it opens a path."""

    READABLE = "readable"
    REFUSED = "refused"
    ABSENT = "absent"


# This runs inside the sandbox, which cannot read this file.
_LOOK = """
import json, os, sys
def look(path):
    try:
        os.listdir(path) if os.path.isdir(path) else open(path, "rb").read(1)
        return "readable"
    except PermissionError:
        return "refused"
    except FileNotFoundError:
        return "absent"
print(json.dumps([look(path) for path in sys.argv[1:]]))
"""


def python_inside() -> str:
    """This Python without its virtual environment, which can be in the hidden repository."""
    return str(Path(sys.executable).resolve())


def look(sandbox: Sandbox, paths: Sequence[Path]) -> tuple[Seen, ...]:
    """Open each path in the sandbox, as a session would."""
    asked = subprocess.run(sandbox.around([python_inside(), "-I", "-c", _LOOK, *map(str, paths)]), capture_output=True, text=True, check=False)
    if asked.returncode != 0:
        said = asked.stderr.strip()
        raise NoIsolation(said if said.startswith("NO_ISOLATION") else f"NO_ISOLATION: {said[-300:]}")
    return tuple(Seen(word) for word in json.loads(asked.stdout))
