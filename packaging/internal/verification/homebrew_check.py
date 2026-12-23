"""Install kast with Homebrew, then exercise the published product.

Contributor and CI use on an Apple silicon Mac. With --directory, the check renders the formula for
local bytes in a temporary tap. Without it, the check installs the published formula, and it also
moves a script installation to Homebrew. Each lifecycle command runs in a disposable HOME. It
downloads the stable and the preview product, so its result depends on the network and on what is
published. It refuses to run when a `kast` formula is already installed.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from collections.abc import Iterator, Mapping, Sequence
from contextlib import contextmanager
from pathlib import Path

if not sys.flags.isolated:
    sys.path[:0] = [str(Path(__file__).resolve().parents[1] / "bootstrap")]

import homebrew_formula

LOCAL_TAP = "kast-check/local"
PUBLISHED_FORMULA = "amichne/tap/kast"
# The last release whose Mac installation came from the script.
SCRIPT_VERSION = "0.55.2"
SCRIPT_INSTALLER = f"https://raw.githubusercontent.com/amichne/kast/v{SCRIPT_VERSION}/install.sh"
BREW_ENVIRONMENT = {
    "HOMEBREW_NO_AUTO_UPDATE": "1",
    "HOMEBREW_NO_INSTALL_CLEANUP": "1",
    "HOMEBREW_NO_ENV_HINTS": "1",
}


def run(
    command: Sequence[str],
    environment: Mapping[str, str],
    status: int = 0,
    timeout: int = 1200,
    cwd: Path | None = None,
) -> str:
    """Run one command and require its exit status. The combined output is the evidence."""
    print(f"$ {' '.join(command)}", flush=True)
    result = subprocess.run(
        command,
        cwd=cwd,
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


def takeover(kast: str, home: Path) -> None:
    """Move an installation of the last release before the formula, as its Mac users have it."""
    environment = {**os.environ, "HOME": str(home)}
    second = home / ".local/bin/kast"
    installer = run(("curl", "--fail", "--silent", "--show-error", SCRIPT_INSTALLER), environment)
    _ = run(("/bin/bash", "-c", installer, "--", "--version", SCRIPT_VERSION), environment)
    require(second.is_file(), "the script writes its own command")
    _ = run((kast, "upgrade", "--channel", "preview"), environment)
    require(not second.exists(), "the upgrade removes the command of the script")
    require(f"Command: {kast}" in run((kast, "status"), environment), "Homebrew owns the command")
    _ = run((kast, "uninstall"), environment)


@contextmanager
def disposable_home() -> Iterator[Path]:
    with tempfile.TemporaryDirectory(prefix="kast-homebrew-") as temporary:
        # Kast rejects a HOME that a link reaches, and macOS links its temporary directory.
        yield Path(temporary).resolve()


@contextmanager
def built_formula(brew: str, environment: Mapping[str, str], directory: Path) -> Iterator[str]:
    """The formula of local bytes, in a temporary tap."""
    _ = run((brew, "tap-new", "--no-git", LOCAL_TAP), environment)
    try:
        tap = Path(run((brew, "--repository", LOCAL_TAP), environment).strip())
        formula = tap / "Formula/kast.rb"
        formula.parent.mkdir(exist_ok=True)
        _ = formula.write_text(
            homebrew_formula.render(directory, "1.0.0-rc.1", f"file://{directory}")
        )
        yield f"{LOCAL_TAP}/kast"
    finally:
        _ = subprocess.run((brew, "untap", "--force", LOCAL_TAP), env=environment, check=False)


@contextmanager
def installed(brew: str, environment: Mapping[str, str], formula: str) -> Iterator[str]:
    try:
        _ = run((brew, "install", formula), environment)
        _ = run((brew, "test", formula), environment)
        prefix = Path(run((brew, "--prefix"), environment).strip())
        yield str(prefix / "bin/kast")
    finally:
        _ = subprocess.run(
            (brew, "uninstall", "--force", formula), env=dict(environment), check=False
        )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument(
        "--directory", type=Path, help=f"built bootstrap files; without it, {PUBLISHED_FORMULA}"
    )
    args = parser.parse_args()
    brew = shutil.which("brew")
    if brew is None:
        raise SystemExit("MISSING_TOOL: brew is not on PATH")
    environment = {**os.environ, **BREW_ENVIRONMENT}
    if "kast" in run((brew, "list", "--formula", "-1"), environment).split():
        raise SystemExit("homebrew-check: run `brew uninstall kast` first")
    if args.directory is None:
        with installed(brew, environment, PUBLISHED_FORMULA) as kast:
            with disposable_home() as home:
                lifecycle(kast, home)
            with disposable_home() as home:
                takeover(kast, home)
    else:
        directory = args.directory.resolve(strict=True)
        with built_formula(brew, environment, directory) as formula:
            with installed(brew, environment, formula) as kast, disposable_home() as home:
                _ = run((brew, "style", formula), environment)
                lifecycle(kast, home)
    print("homebrew-check: passed", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
