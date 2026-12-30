"""The view of the file system that one agent session gets, without root and without mounts.

Landlock, a Linux security module that any user can apply to itself, refuses each read, listing, start and write that no rule
permits. The rules hold for the process and for everything that it starts, and nothing can remove them.

A rule permits a whole directory, and no rule can take a part of it back. Thus `open_around` permits what stands beside a hidden
path on each level. The directories above a hidden path cannot be listed then, except where a `Listed` rule permits it.

Usage, by the provider:
  python tool_suites_sandbox.py POLICY.json COMMAND [ARGUMENT...]
"""

from __future__ import annotations

import ctypes
import json
import os
import subprocess
import sys
from collections.abc import Iterable, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path


class NoIsolation(Exception):
    """This machine cannot hide the answers from a session. The message starts with `NO_ISOLATION`."""


class Access(Enum):
    """What a rule permits for a path and everything below it. The rules of one path add up."""

    # The names of the entries, without their contents.
    LIST = "list"
    READ = "read"
    # Change, make and remove entries. This does not let a session read them.
    WRITE = "write"


@dataclass(frozen=True)
class Rule:
    path: Path
    access: Access


Policy = tuple[Rule, ...]


def open_around(root: Path, hidden: Iterable[Path]) -> list[Path]:
    """The largest paths below `root` that hold no hidden path. Together they are all of `root` except the hidden paths."""
    # A symbolic link gives no access of its own, so only real paths count.
    root, below = root.resolve(), {path.resolve() for path in hidden}
    if any(root.is_relative_to(path) for path in below):
        return []
    inside = {path for path in below if path.is_relative_to(root)}
    if not inside:
        return [root]
    try:
        with os.scandir(root) as entries:
            children = sorted(Path(entry.path) for entry in entries if not entry.is_symlink())
    except PermissionError:
        # This user cannot list the directory, so what it holds stays refused.
        return []
    return [path for child in children for path in open_around(child, inside)]


# The kernel interface: linux/landlock.h. The numbers are the same on x86_64 and aarch64.

_CREATE, _ADD_RULE, _RESTRICT = 444, 445, 446
_VERSION = 1 << 0
_RULE_PATH = 1
_NO_NEW_PRIVILEGES = 38
_EXECUTE, _WRITE_FILE, _READ_FILE, _READ_DIR = (1 << bit for bit in range(4))
_REFER, _TRUNCATE = 1 << 13, 1 << 14
# Removing and making entries of each kind.
_CHANGE_ENTRIES = sum(1 << bit for bit in range(4, 13))
# A rule for a file takes these rights only.
_OF_FILE = _EXECUTE | _WRITE_FILE | _READ_FILE | _TRUNCATE


class _Ruleset(ctypes.Structure):
    _fields_ = [("handled_access_fs", ctypes.c_uint64)]


class _PathRule(ctypes.Structure):
    _pack_ = 1
    _layout_ = "ms"
    _fields_ = [("allowed_access", ctypes.c_uint64), ("parent_fd", ctypes.c_int32)]


def _call(name: str, number: int, *arguments: object) -> int:
    result = ctypes.CDLL(None, use_errno=True).syscall(number, *arguments)
    if result < 0:
        raise NoIsolation(f"NO_ISOLATION: {name}: {os.strerror(ctypes.get_errno())}. The sessions need a Linux kernel with Landlock, "
                          "and a container that permits its system calls")
    return int(result)


def version() -> int:
    """The Landlock version of the kernel."""
    if sys.platform != "linux":
        raise NoIsolation(f"NO_ISOLATION: Landlock needs Linux, and this is {sys.platform}")
    return _call("landlock_create_ruleset", _CREATE, None, ctypes.c_size_t(0), ctypes.c_uint32(_VERSION))


def _rights(access: Access) -> int:
    match access:
        case Access.LIST:
            return _READ_DIR
        case Access.READ:
            return _READ_DIR | _READ_FILE | _EXECUTE
        case Access.WRITE:
            return _WRITE_FILE | _CHANGE_ENTRIES | _REFER | _TRUNCATE


def apply(policy: Policy) -> None:
    """Restrict this process, and each one that it starts, to the policy."""
    found = version()
    # An older kernel refuses all moves between directories, and does not know the truncation of a file that is not open for writing.
    known = (_rights(Access.READ) | _rights(Access.WRITE)) & ~(_REFER if found < 2 else 0) & ~(_TRUNCATE if found < 3 else 0)
    asked = _Ruleset(known)
    ruleset = _call("landlock_create_ruleset", _CREATE, ctypes.byref(asked), ctypes.c_size_t(ctypes.sizeof(asked)), ctypes.c_uint32(0))
    for rule in policy:
        # A path that is gone needs no permission.
        try:
            opened = os.open(rule.path, os.O_PATH | os.O_CLOEXEC)
        except FileNotFoundError:
            continue
        try:
            rights = _rights(rule.access) & known & (-1 if rule.path.is_dir() else _OF_FILE)
            if rights:
                permitted = _PathRule(rights, opened)
                _call("landlock_add_rule", _ADD_RULE, ctypes.c_int(ruleset), ctypes.c_int(_RULE_PATH), ctypes.byref(permitted), ctypes.c_uint32(0))
        finally:
            os.close(opened)
    if ctypes.CDLL(None, use_errno=True).prctl(_NO_NEW_PRIVILEGES, 1, 0, 0, 0) != 0:
        raise NoIsolation(f"NO_ISOLATION: prctl: {os.strerror(ctypes.get_errno())}")
    _call("landlock_restrict_self", _RESTRICT, ctypes.c_int(ruleset), ctypes.c_uint32(0))
    os.close(ruleset)


# The policy file, and the process that applies it.


def write(policy: Policy, path: Path) -> None:
    path.write_text(json.dumps([[str(rule.path), rule.access.value] for rule in policy]), encoding="utf-8")


def read(path: Path) -> Policy:
    return tuple(Rule(Path(name), Access(access)) for name, access in json.loads(path.read_text(encoding="utf-8")))


def wrapped(policy: Path, command: Sequence[str]) -> list[str]:
    """The command line that runs the command under the policy in the file."""
    return [sys.executable, "-I", str(Path(__file__).resolve()), str(policy), *command]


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


def look(policy: Path, paths: Sequence[Path]) -> tuple[Seen, ...]:
    """Open each path under the policy, as a session would."""
    asked = subprocess.run(wrapped(policy, [sys.executable, "-I", "-c", _LOOK, *map(str, paths)]), capture_output=True, text=True, check=False)
    if asked.returncode != 0:
        said = asked.stderr.strip()
        raise NoIsolation(said if said.startswith("NO_ISOLATION") else f"NO_ISOLATION: {said[-300:]}")
    return tuple(Seen(word) for word in json.loads(asked.stdout))


def main(arguments: Sequence[str]) -> int:
    policy, *command = arguments
    try:
        apply(read(Path(policy)))
    except NoIsolation as error:
        print(error, file=sys.stderr)
        return 2
    os.execvp(command[0], command)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
