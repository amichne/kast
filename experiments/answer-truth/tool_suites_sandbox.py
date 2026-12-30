"""What one agent session can see and change, and the sandbox that enforces it: bubblewrap on Linux and `sandbox-exec` on macOS.

Both need no root, and both hold for everything that the session starts.

A `View` marks some paths. The nearest marked path at or above a file decides if the session can read it, so a session can read its own
directory inside a hidden one. Both systems enforce the same view. They differ in how a refusal looks: on Linux nothing is
at a hidden path, and on macOS the system refuses to open it.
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


class NoIsolation(Exception):
    """This machine cannot hide the answers from a session. The message starts with `NO_ISOLATION`."""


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

    def nearest(self, path: Path) -> Mark:
        """The mark that decides for the path. The root always has one."""
        return next(self.marks[above] for above in (path, *path.parents) if above in self.marks)

    def can_change(self, path: Path) -> bool:
        return any(path.is_relative_to(above) for above in self.writable)


class System(Enum):
    LINUX = "bubblewrap"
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


def _names_only(source: Path, copy: Path) -> None:
    """Make a copy of a directory that has its names, and an empty file that nobody can open in the place of each file."""
    copy.mkdir()
    with os.scandir(source) as entries:
        for entry in entries:
            target = copy / entry.name
            if entry.is_symlink():
                target.symlink_to(os.readlink(entry.path))
            elif entry.is_dir():
                _names_only(Path(entry.path), target)
            else:
                target.touch(mode=0)


def bubblewrap_options(view: View, made: Path) -> list[str]:
    """The mounts of the view. `made` is a new directory for what they need. A later mount covers an earlier one, so the deeper paths come later."""
    closed = made / "closed"
    closed.touch(mode=0)
    # Without its own user namespace, a session of root could reach the files through the /proc entry of a process outside.
    options = ["--unshare-user", "--cap-drop", "ALL"]
    covered: list[Path] = []
    for path in sorted({*view.marks, *view.writable}, key=lambda path: len(path.parts)):
        # A session cannot make what is absent, because all above it is read-only or its own.
        if not path.exists():
            continue
        match view.nearest(path):
            case Mark.SHOWN:
                # A plain mount refuses to open devices.
                write = "--dev-bind" if path == Path("/dev") else "--bind"
                options += [write if view.can_change(path) else "--ro-bind", str(path), str(path)]
            case Mark.NAMES if path.is_dir():
                names = made / f"names-{len(options)}"
                _names_only(path, names)
                options += ["--ro-bind", str(names), str(path)]
            case Mark.HIDDEN if path.is_dir():
                # The session can go through to its own directories below, and it can list nothing.
                options += ["--perms", "0111", "--tmpfs", str(path)]
                covered.append(path)
            case Mark.NAMES | Mark.HIDDEN:
                options += ["--ro-bind", str(closed), str(path)]
    # Only now, because the mounts above make their mount points in these directories.
    return [*options, *(word for path in covered for word in ("--remount-ro", str(path)))]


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


def _program(name: str, hint: str = "") -> str:
    program = shutil.which(name)
    if program is None:
        raise NoIsolation(f"NO_ISOLATION: {name} is not on PATH{hint}")
    return program


@dataclass(frozen=True)
class Sandbox:
    """A view in the form of this system: the words before a command that run it inside."""

    before: tuple[str, ...]

    @staticmethod
    def write(view: View, made: Path) -> Sandbox:
        """`made` is a new directory that must stay until the last command ends."""
        made.mkdir()
        match System.here():
            case System.LINUX:
                return Sandbox((_program("bwrap", "; install the package bubblewrap"), *bubblewrap_options(view, made), "--"))
            case System.MACOS:
                profile = made / "profile.sb"
                profile.write_text(seatbelt_profile(view), encoding="utf-8")
                return Sandbox((_program("sandbox-exec"), "-f", str(profile)))

    def around(self, command: Sequence[str]) -> list[str]:
        """The command line that runs the command in the sandbox."""
        return [*self.before, *command]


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
