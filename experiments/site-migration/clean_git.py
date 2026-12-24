"""Run Git on a study checkout without the operator's own Git settings.

A setting such as `diff.noprefix`, an external diff tool, `core.autocrlf` or a global ignore file changes what a
checkout, an add and a diff give. A patch and its grade must be the same on each machine.
"""

from __future__ import annotations

import os
import subprocess
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class GitResult:
    returncode: int
    stdout: str
    stderr: str


def encode(text: str) -> bytes:
    """The exact bytes of a text that `decode` gave: line ends stay, and bytes that are not UTF-8 come back."""
    return text.encode("utf-8", errors="surrogateescape")


def decode(content: bytes) -> str:
    return content.decode("utf-8", errors="surrogateescape")


def git(cwd: Path, *arguments: str, stdin: str | None = None) -> GitResult:
    env = {**os.environ, "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1"}
    return _run(cwd, arguments, stdin, env)


def fetch(cwd: Path, *arguments: str) -> GitResult:
    """A fetch keeps the operator's settings: a network can need its proxy. It writes objects only, no file."""
    return _run(cwd, ("fetch", *arguments), None, dict(os.environ))


def _run(cwd: Path, arguments: tuple[str, ...], stdin: str | None, env: dict[str, str]) -> GitResult:
    done = subprocess.run(["git", *arguments], cwd=cwd, capture_output=True, input=None if stdin is None else encode(stdin), env=env)
    return GitResult(done.returncode, decode(done.stdout), decode(done.stderr))
