"""Print the package version IDs that no reason keeps, one per line.

A count of the newest versions deleted baselines that `layers.sh` still named, so each version is now kept
for a stated reason: a pin, a verified tag, a recent commit of main, or an age below the grace period.
A tag that this program does not know also keeps its version.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from pathlib import Path

COMMIT_TAG = re.compile(r"([0-9a-f]{40})(-ubuntu)?")


@dataclass(frozen=True, slots=True)
class Version:
    id: int
    digest: str
    created: datetime
    tags: tuple[str, ...]


def read_version(line: str) -> Version:
    record = json.loads(line)
    return Version(
        record["id"],
        record["name"],
        datetime.fromisoformat(record["created_at"]),
        tuple(record["metadata"]["container"]["tags"]),
    )


def recent_commits(versions: list[Version], main: list[str], count: int) -> frozenset[str]:
    """The newest `count` commits of main that have a seed. `main` starts with the newest commit."""
    seeded = {match[1] for version in versions for tag in version.tags if (match := COMMIT_TAG.fullmatch(tag))}
    return frozenset([commit for commit in main if commit in seeded][:count])


def kept(version: Version, pins: frozenset[str], commits: frozenset[str], cutoff: datetime) -> bool:
    if version.digest in pins or version.created > cutoff:
        return True
    return any((match := COMMIT_TAG.fullmatch(tag)) is None or match[1] in commits for tag in version.tags)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--versions", type=Path, required=True)
    parser.add_argument("--main", type=Path, required=True)
    parser.add_argument("--pin", action="append", required=True, help="must exist, or nothing is deleted")
    parser.add_argument("--proposed-pin", action="append", default=[], help="kept when it exists")
    parser.add_argument("--commits", type=int, default=10)
    parser.add_argument("--grace-days", type=int, default=7)
    options = parser.parse_args()

    # A push between two page requests can list one version on both pages.
    versions = list(dict.fromkeys(read_version(line) for line in options.versions.read_text().splitlines()))
    pins = frozenset(options.pin)
    absent = pins - {version.digest for version in versions}
    if absent:
        sys.exit(f"PIN_MISSING: the registry does not list {', '.join(sorted(absent))}; nothing was deleted")
    commits = recent_commits(versions, options.main.read_text().split(), options.commits)
    cutoff = datetime.now(UTC) - timedelta(days=options.grace_days)
    for version in versions:
        if not kept(version, pins | frozenset(options.proposed_pin), commits, cutoff):
            print(version.id)


if __name__ == "__main__":
    main()
