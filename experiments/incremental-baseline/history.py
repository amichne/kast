#!/usr/bin/env python3
"""Replay a repository's history against the rules that could decide when a new baseline is necessary.

    history.py REPOSITORY [--ref origin/main] [--since 2026-10-01] [--builds build-logic]

Each commit of the first-parent line is one push to the default branch. For each rule, a push needs a new baseline when
the digest of the files that the rule selects is not the digest of a baseline that retention still holds.
The replay reads Git only. It does not prove that a rule is complete; the trials with a change do that.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import subprocess
from collections import deque
from collections.abc import Callable
from pathlib import Path, PurePosixPath
from typing import cast

RETAINED = 5
Rule = Callable[[PurePosixPath], bool]

# What `buildInputDigest` of the product selects.
SCRIPTS = {"settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts", "gradle.properties", "gradle-wrapper.properties"}


def seen_by_kast(path: PurePosixPath) -> bool:
    return path.name in SCRIPTS or (path.name.endswith(".versions.toml") and path.parent.name == "gradle")


def build_files(builds: tuple[str, ...]) -> Rule:
    """All files that can change what Gradle resolves, without knowledge of the build except its included builds."""

    def selected(path: PurePosixPath) -> bool:
        top = path.parts[0]
        return (
            seen_by_kast(path)
            or path.name.endswith((".gradle", ".gradle.kts", ".lockfile", ".versions.toml"))
            or path.parent.name == "gradle"
            or path.parts[:-1][-2:] == ("gradle", "wrapper")
            or "buildSrc" in path.parts
            or top in builds
        )

    return selected


def scripts_only(rule: Rule, builds: tuple[str, ...]) -> Rule:
    """The same files without the tests of the included builds, which cannot change what Gradle resolves."""
    return lambda path: rule(path) and not (path.parts[0] in builds and "test" in path.parts)


def git(repository: Path, *arguments: str) -> str:
    return subprocess.run(("git", "-C", str(repository), *arguments), check=True, capture_output=True, text=True).stdout


class Replay:
    """The baselines that one rule makes, with the newest `RETAINED` of them still in the registry."""

    def __init__(self, rule: Rule) -> None:
        self.rule = rule
        self.held: deque[str] = deque(maxlen=RETAINED)
        self.known: set[str] = set()
        self.produced = 0

    def push(self, tree: list[str]) -> None:
        selected = [line for line in tree if self.rule(PurePosixPath(line.split("\t", 1)[1]))]
        key = hashlib.sha256("\n".join(selected).encode()).hexdigest()
        if key not in self.held:
            self.produced += 1
            self.known.add(key)
            self.held.append(key)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    _ = parser.add_argument("repository", type=Path)
    _ = parser.add_argument("--ref", default="origin/main")
    _ = parser.add_argument("--since", required=True)
    _ = parser.add_argument("--builds", nargs="*", default=[])
    options = parser.parse_args()
    repository, builds = cast(Path, options.repository), tuple(cast(list[str], options.builds))
    commits = git(repository, "log", "--first-parent", "--reverse", "--format=%H", f"--since={options.since}", cast(str, options.ref)).split()
    everything = build_files(builds)
    rules: dict[str, Rule] = {
        "each push": lambda _: True,
        "files that Kast digests now": seen_by_kast,
        "all build files": everything,
        "all build files without build tests": scripts_only(everything, builds),
    }
    replays = {name: Replay(rule) for name, rule in rules.items()}
    for commit in commits:
        tree = git(repository, "ls-tree", "-r", commit).splitlines()
        for each in replays.values():
            each.push(tree)
    for name, each in replays.items():
        print(json.dumps({"rule": name, "pushes": len(commits), "baselines": each.produced, "distinct": len(each.known)}))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
