"""Render the Homebrew formula of the macOS bootstrap executable for amichne/homebrew-tap.

The formula pins the bytes in one directory that `mise run bootstrap:build` wrote. A published
formula names the bootstrap release that holds the same bytes.
"""

from __future__ import annotations

import argparse
import hashlib
import re
import subprocess
from pathlib import Path

TEMPLATE = Path(__file__).resolve().parent / "kast.rb.in"
EXECUTABLE = "kast-bootstrap-macos-aarch64"
NOTICES = "kast-bootstrap-THIRD_PARTY_NOTICES.txt"
# Homebrew upgrades only to a higher version, and it sorts a release candidate before its release.
VERSION = re.compile(r"[0-9]+\.[0-9]+\.[0-9]+(-rc\.[0-9]+)?\Z")
BASE_URL = re.compile(r"(https|file)://[A-Za-z0-9._~/%+-]+[A-Za-z0-9_-]\Z")


def digest(path: Path) -> str:
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"not a regular file: {path}")
    return hashlib.sha256(path.read_bytes()).hexdigest()


def published(repository: Path) -> str:
    """The release of the checked-out source, which publish_bootstrap.py names by its Git tree."""
    tree = subprocess.run(
        ("git", "-C", str(repository), "rev-parse", "HEAD:control-go"),
        capture_output=True,
        text=True,
        check=True,
    ).stdout.strip()
    return f"https://github.com/amichne/kast/releases/download/bootstrap-{tree[:12]}"


def render(directory: Path, version: str, base_url: str) -> str:
    if not VERSION.match(version):
        raise ValueError(f"not a formula version: {version}")
    if not BASE_URL.match(base_url):
        raise ValueError(f"not a download directory: {base_url}")
    text = TEMPLATE.read_text()
    for name, value in (
        ("VERSION", version),
        ("URL", f"{base_url}/{EXECUTABLE}"),
        ("SHA256", digest(directory / EXECUTABLE)),
        ("EXECUTABLE", EXECUTABLE),
        ("NOTICES_URL", f"{base_url}/{NOTICES}"),
        ("NOTICES_SHA256", digest(directory / NOTICES)),
        ("NOTICES", NOTICES),
    ):
        text = text.replace(f"@{name}@", value)
    if re.search(r"@[A-Z0-9_]+@", text):
        raise ValueError("unreplaced formula placeholder")
    return text


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--directory", type=Path, required=True, help="built bootstrap files")
    _ = parser.add_argument("--version", required=True, help="X.Y.Z or X.Y.Z-rc.N")
    _ = parser.add_argument("--base-url", help="default: the bootstrap release of this checkout")
    _ = parser.add_argument(
        "--output", type=Path, required=True, help="the formula, Formula/kast.rb"
    )
    args = parser.parse_args()
    base_url = args.base_url or published(Path(__file__).resolve().parents[3])
    _ = args.output.write_text(render(args.directory, args.version, base_url))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
