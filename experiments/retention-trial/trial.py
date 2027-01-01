"""A live deletion by the retention of config/workspace-baseline/publication.py, with its clock one day ahead.

  plan DIR           List each version, and name what prune selects. It deletes nothing.
  delete DIR NAME..  Delete, only when prune selects exactly the named digests. Then read each kept baseline again.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, datetime
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "config/workspace-baseline"))
import publication as product  # noqa: E402


class Recorder:
    """Reads GitHub, and records each deletion in place of a request."""

    def __init__(self, github: product.Command) -> None:
        self._github = github
        self.selected: list[int] = []

    def versions(self) -> list[product.Version]:
        return self._github.versions()

    def relation(self, base: str, head: str) -> str | product.Absent:
        return self._github.relation(base, head)

    def visibility(self) -> product.Visibility | product.Absent:
        return self._github.visibility()

    def delete(self, version: int) -> bool:
        self.selected.append(version)
        return True


def token(name: str) -> str:
    with urllib.request.urlopen(f"https://ghcr.io/token?scope=repository:{name}:pull", timeout=30) as answer:
        return json.load(answer)["token"]


def get(name: str, access: str, path: str):
    request = urllib.request.Request(f"https://ghcr.io/v2/{name}/{path}")
    request.add_unredirected_header("Authorization", f"Bearer {access}")
    request.add_header("Accept", f"{product.INDEX}, {product.MANIFEST}, application/octet-stream")
    return urllib.request.urlopen(request, timeout=120)


def read_whole(name: str, digest: str) -> tuple[int, int]:
    """Read each manifest and blob below an index as a stranger does, and compare the bytes with their digests."""
    access = token(name)
    blobs: dict[str, None] = {}

    def content(path: str, expected: str) -> bytes:
        with get(name, access, path) as answer:
            data = answer.read()
        assert "sha256:" + hashlib.sha256(data).hexdigest() == expected, expected
        return data

    for child in json.loads(content(f"manifests/{digest}", digest))["manifests"]:
        manifest = json.loads(content(f"manifests/{child['digest']}", child["digest"]))
        blobs.update((blob["digest"], None) for blob in (manifest["config"], *manifest["layers"]))

    def blob(expected: str) -> int:
        seen, length = hashlib.sha256(), 0
        with get(name, access, f"blobs/{expected}") as answer:
            while chunk := answer.read(1 << 20):
                seen.update(chunk)
                length += len(chunk)
        assert "sha256:" + seen.hexdigest() == expected, expected
        return length

    with ThreadPoolExecutor(8) as pool:
        sizes = list(pool.map(blob, blobs))
    return len(sizes), sum(sizes)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("plan", "delete"))
    parser.add_argument("checkout", type=Path)
    parser.add_argument("expected", nargs="*")
    options = parser.parse_args()
    image, repository = os.environ["BASELINE_IMAGE"], os.environ["GITHUB_REPOSITORY"]
    name = image.removeprefix("ghcr.io/")
    registry = product.Registry("https://ghcr.io", name, os.environ["GITHUB_ACTOR"], os.environ["GH_TOKEN"], "pull")
    github = product.Command(repository, name)
    count = product.DEFAULT_RETAINED
    pinned = product.pins(options.checkout, image, "main", count) | {product.CHANNEL}
    now = datetime.now(UTC)

    def run(target: product.GitHub, at: datetime) -> product.Pruned:
        return product.prune(registry, target, repository, pinned, count, at)

    before = github.versions()
    for version in sorted(before, key=lambda version: version.created):
        print(f"version {version.id} {version.created.isoformat()} {version.digest} {list(version.tags)}")
    present, later = Recorder(github), Recorder(github)
    print(f"now: {run(present, now)} selected={present.selected}")
    print(f"one day later: {run(later, now + product.GRACE)}")
    names = {version.id: version.digest for version in before}
    selected = [names[item] for item in later.selected]
    print("\n".join(f"selected {digest}" for digest in selected))
    if options.mode == "plan":
        return 0
    if present.selected or sorted(selected) != sorted(options.expected):
        print("PLAN_CHANGED: the selection is not the reviewed one, so nothing is deleted", file=sys.stderr)
        return 1
    done = run(github, now + product.GRACE)
    print(f"deleted: {done}")
    left = github.versions()
    gone = {version.digest for version in before} - {version.digest for version in left}
    assert gone == set(options.expected), gone
    for version in left:
        if version.tags:
            blobs, size = read_whole(name, version.digest)
            print(f"kept {version.digest} {list(version.tags)}: {blobs} blobs, {size} bytes, each digest correct")
    for digest in options.expected:
        print(f"registry answer for {digest}: {registry.manifest(digest)}")
    print(f"again: {run(github, now + product.GRACE)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
