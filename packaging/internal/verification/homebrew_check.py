"""Install the built bootstrap executable with Homebrew, then exercise the published product.

Contributor and CI use on an Apple silicon Mac. The check renders the formula for local bytes in a
temporary tap, installs it, and runs each lifecycle command in a disposable HOME. It downloads the
stable and the preview product, so its result depends on the network and on what is published. It
refuses to run when a `kast` formula is already installed.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from collections.abc import Mapping, Sequence
from pathlib import Path

if not sys.flags.isolated:
    sys.path[:0] = [str(Path(__file__).resolve().parents[1] / "bootstrap")]

import homebrew_formula

TAP = "kast-check/local"
FORMULA = f"{TAP}/kast"
BREW_ENVIRONMENT = {
    "HOMEBREW_NO_AUTO_UPDATE": "1",
    "HOMEBREW_NO_INSTALL_CLEANUP": "1",
    "HOMEBREW_NO_ENV_HINTS": "1",
}


def run(
    command: Sequence[str], environment: Mapping[str, str], status: int = 0, timeout: int = 1200
) -> str:
    """Run one command and require its exit status. The combined output is the evidence."""
    print(f"$ {' '.join(command)}", flush=True)
    result = subprocess.run(
        command,
        env=dict(environment),
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        timeout=timeout,
        check=False,
    )
    print(result.stdout, flush=True)
    if result.returncode != status:
        raise SystemExit(f"homebrew-check: exit {result.returncode}, expected {status}")
    return result.stdout


def require(condition: bool, claim: str) -> None:
    if not condition:
        raise SystemExit(f"homebrew-check: failed: {claim}")
    print(f"homebrew-check: passed: {claim}", flush=True)


def lifecycle(kast: str, home: Path) -> None:
    environment = {**os.environ, "HOME": str(home)}
    share = home / ".local/share/kast"
    second = home / ".local/bin/kast"
    payload = share / "installation/share/kast/libexec/kast-management"

    require("kast install" in run((kast, "--help"), environment), "help names the next step")
    _ = run((kast, "find", "Name"), environment, status=9)
    _ = run((kast, "install", "--dry-run"), environment)
    require(not share.exists(), "a dry run installs nothing")

    _ = run((kast, "install"), environment)
    receipt = json.loads((share / "management.json").read_text())
    require(receipt["executable"] == str(payload), "the receipt names the installed executable")
    require(not second.exists(), "a stable installation writes no second command")
    status = run((kast, "status"), environment)
    require(f"Command: {kast}" in status, "the installed build reports the Homebrew command")

    _ = run((kast, "upgrade", "--channel", "preview"), environment)
    upgraded = json.loads((share / "management.json").read_text())
    require(upgraded["product"] != receipt["product"], "the upgrade switches the build")
    require(not second.exists(), "an upgrade writes no second command")
    require(f"Command: {kast}" in run((kast, "status"), environment), "the new build answers")

    require("brew uninstall kast" in run((kast, "uninstall"), environment), "uninstall ends")
    require(not share.exists(), "the product is removed")
    _ = run((kast, "find", "Name"), environment, status=9)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--directory", type=Path, required=True, help="built bootstrap files")
    args = parser.parse_args()
    brew = shutil.which("brew")
    if brew is None:
        raise SystemExit("MISSING_TOOL: brew is not on PATH")
    environment = {**os.environ, **BREW_ENVIRONMENT}
    if "kast" in run((brew, "list", "--formula", "-1"), environment).split():
        raise SystemExit("homebrew-check: run `brew uninstall kast` first")
    directory = args.directory.resolve(strict=True)
    tapped = False
    try:
        _ = run((brew, "tap-new", "--no-git", TAP), environment)
        tapped = True
        tap = Path(run((brew, "--repository", TAP), environment).strip())
        formula = tap / "Formula/kast.rb"
        formula.parent.mkdir(exist_ok=True)
        _ = formula.write_text(
            homebrew_formula.render(directory, "1.0.0-rc.1", f"file://{directory}")
        )
        _ = run((brew, "install", "--formula", FORMULA), environment)
        _ = run((brew, "test", FORMULA), environment)
        _ = run((brew, "style", FORMULA), environment)
        prefix = Path(run((brew, "--prefix"), environment).strip())
        with tempfile.TemporaryDirectory(prefix="kast-homebrew-") as temporary:
            # Kast rejects a HOME that a link reaches, and macOS links its temporary directory.
            lifecycle(str(prefix / "bin/kast"), Path(temporary).resolve())
    finally:
        if tapped:
            for command in (("uninstall", "--force", FORMULA), ("untap", "--force", TAP)):
                _ = subprocess.run((brew, *command), env=environment, check=False)
    print("homebrew-check: passed", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
