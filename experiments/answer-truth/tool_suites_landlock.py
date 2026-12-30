"""Landlock, the sandbox of a session on Linux. Any user can apply it, without root and without mounts.

It refuses each read, listing, start and write that no rule permits. The rules hold for the process and for everything that it
starts, and nothing can remove them.

Usage, by `tool_suites_sandbox.py`, which makes the rules:
  python tool_suites_landlock.py RULES.json COMMAND [ARGUMENT...]
"""

from __future__ import annotations

import ctypes
import json
import os
import sys
from collections.abc import Sequence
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


Rules = tuple[Rule, ...]


# The kernel interface: linux/landlock.h. The numbers are the same on x86_64 and aarch64.

_CREATE, _ADD_RULE, _RESTRICT = 444, 445, 446
_VERSION = 1 << 0
_RULE_PATH = 1
_NO_NEW_PRIVILEGES = 38
_EXECUTE, _WRITE_FILE, _READ_FILE, _READ_DIR = (1 << bit for bit in range(4))
_REFER, _TRUNCATE = 1 << 13, 1 << 14
# Removing and making entries of each kind.
_CHANGE_ENTRIES = sum(1 << bit for bit in range(4, 13))
# The first version that refuses the truncation of a file.
_TRUNCATION = 3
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


def apply(rules: Rules) -> None:
    """Restrict this process, and each one that it starts, to the rules."""
    found = version()
    if found < _TRUNCATION:
        raise NoIsolation(f"NO_ISOLATION: Landlock {found} lets a session empty each file of the checkout; use Linux 6.2 or later, with Landlock {_TRUNCATION}")
    known = _rights(Access.READ) | _rights(Access.WRITE)
    asked = _Ruleset(known)
    ruleset = _call("landlock_create_ruleset", _CREATE, ctypes.byref(asked), ctypes.c_size_t(ctypes.sizeof(asked)), ctypes.c_uint32(0))
    for rule in rules:
        # A path that is gone needs no permission.
        try:
            opened = os.open(rule.path, os.O_PATH | os.O_CLOEXEC)
        except FileNotFoundError:
            continue
        try:
            rights = _rights(rule.access) & (-1 if rule.path.is_dir() else _OF_FILE)
            if rights:
                permitted = _PathRule(rights, opened)
                _call("landlock_add_rule", _ADD_RULE, ctypes.c_int(ruleset), ctypes.c_int(_RULE_PATH), ctypes.byref(permitted), ctypes.c_uint32(0))
        finally:
            os.close(opened)
    if ctypes.CDLL(None, use_errno=True).prctl(_NO_NEW_PRIVILEGES, 1, 0, 0, 0) != 0:
        raise NoIsolation(f"NO_ISOLATION: prctl: {os.strerror(ctypes.get_errno())}")
    _call("landlock_restrict_self", _RESTRICT, ctypes.c_int(ruleset), ctypes.c_uint32(0))
    os.close(ruleset)


# The file of the rules, and the process that applies them.


def written(rules: Rules) -> str:
    return json.dumps([[str(rule.path), rule.access.value] for rule in rules])


def read(path: Path) -> Rules:
    return tuple(Rule(Path(name), Access(access)) for name, access in json.loads(path.read_text(encoding="utf-8")))


def main(arguments: Sequence[str]) -> int:
    rules, *command = arguments
    try:
        apply(read(Path(rules)))
    except NoIsolation as error:
        print(error, file=sys.stderr)
        return 2
    os.execvp(command[0], command)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
