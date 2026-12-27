"""Upgrade the baseline stable release to one candidate, with a Kotlin query before and after.

Release gate 3 of docs/release-checklist.md. The stable release is the one that
`config/ci/acceptance-baseline.json` pins. On an Apple silicon Mac, the published Homebrew formula
installs it. On Linux, the root `install.sh` does. The installed command then upgrades itself. Each
run uses a disposable HOME and downloads published builds. It needs one coding agent on PATH.
"""

from __future__ import annotations

import argparse
import json
import os
import platform
import re
import shutil
import sys
from collections.abc import Mapping
from pathlib import Path

if not sys.flags.isolated:
    sys.path[:0] = [str(Path(__file__).resolve().parent)]

import homebrew_check as check

REPOSITORY = Path(__file__).resolve().parents[3]
BASELINE = REPOSITORY / "config/ci/acceptance-baseline.json"
WORKSPACE_SOURCES = ("build.gradle.kts", "settings.gradle.kts", "core", "logging")
WRAPPER = (
    "gradlew",
    "gradle/wrapper/gradle-wrapper.jar",
    "gradle/wrapper/gradle-wrapper.properties",
)
LOGGER = "logging/src/main/kotlin/repro/logging/FixtureLogger.kt"
LOGGER_USES = 5
CONTRACT = 24
SAVED_SETTINGS = "KAST_HOST_MAX_HEAP_MIB=2048\n"


def workspace(root: Path, environment: Mapping[str, str]) -> Path:
    """A Git checkout of the semantic fixture with the Gradle wrapper of this repository."""
    target = root / "workspace"
    target.mkdir()
    fixture = REPOSITORY / "fixtures/semantic-fixture"
    for name in WORKSPACE_SOURCES:
        source = fixture / name
        if source.is_dir():
            _ = shutil.copytree(source, target / name)
        else:
            _ = shutil.copy2(source, target / name)
    (target / "noise0").mkdir()
    for name in WRAPPER:
        (target / name).parent.mkdir(parents=True, exist_ok=True)
        _ = shutil.copy2(REPOSITORY / name, target / name)
    _ = check.run(("git", "init", "--quiet", str(target)), environment)
    return target


def document(
    command: tuple[str, ...], environment: Mapping[str, str], root: Path
) -> dict[str, object]:
    """The one JSON document of a command. Progress uses other lines."""
    output = check.run(command, {**environment, "PWD": str(root)}, cwd=root)
    lines = [line for line in output.splitlines() if line.startswith("{")]
    check.require(len(lines) == 1, f"one JSON document from {command[1]}")
    return json.loads(lines[0])


def uses(kast: str, environment: Mapping[str, str], root: Path) -> None:
    """Require the contract and one complete answer from the installed build."""
    contract = document((kast, "describe", "--json"), environment, root)["public_contract_version"]
    check.require(contract == CONTRACT, f"the build reports contract {CONTRACT}")
    answer = document(
        (kast, "uses", "--name", "loggerFunction", "--file", LOGGER, "--line", "5", "--json"),
        environment,
        root,
    )
    summary, found = answer.get("completeness"), answer.get("uses")
    check.require(
        isinstance(summary, dict) and summary.get("state") == "COMPLETE", "the answer is complete"
    )
    check.require(
        isinstance(found, list) and len(found) == LOGGER_USES, f"the build finds {LOGGER_USES} uses"
    )


def upgrade(stable: str, candidate: str, home: Path, install: tuple[str, ...], kast: str) -> None:
    environment = {**os.environ, "HOME": str(home)}
    share = home / ".local/share/kast"
    settings = share / "installation/config/environment"
    root = workspace(home, environment)

    _ = check.run((*install, "--version", stable), environment)
    saved = settings.read_text() + SAVED_SETTINGS
    _ = settings.write_text(saved)
    uses(kast, environment, root)

    _ = check.run((kast, "upgrade", "--commit", candidate), environment)
    product = json.loads((share / "management.json").read_text())["product"]
    check.require(product["sourceRevision"] == candidate, "the candidate is installed")
    check.require(settings.read_text() == saved, "the upgrade keeps the saved settings")
    uses(kast, environment, root)
    _ = check.run((kast, "agent", "install", "claude"), environment)
    _ = check.run((kast, "uninstall"), environment)
    print(f"stable-upgrade-check: passed: {stable} to {product['releaseTag']}", flush=True)


def revision(value: str) -> str:
    if re.fullmatch(r"[0-9a-f]{40}", value) is None:
        raise argparse.ArgumentTypeError("a candidate is a 40-hex build revision")
    return value


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--candidate", type=revision, required=True)
    args = parser.parse_args()
    if shutil.which("claude") is None:
        raise SystemExit("MISSING_TOOL: claude is not on PATH")
    stable = json.loads(BASELINE.read_text())["releaseTag"].removeprefix("v")
    match platform.system():
        case "Linux":
            with check.disposable_home() as home:
                script = ("/bin/bash", str(REPOSITORY / "install.sh"))
                upgrade(stable, args.candidate, home, script, str(home / ".local/bin/kast"))
        case "Darwin":
            brew = shutil.which("brew")
            if brew is None:
                raise SystemExit("MISSING_TOOL: brew is not on PATH")
            environment = {**os.environ, **check.BREW_ENVIRONMENT}
            with check.installed(brew, environment, check.PUBLISHED_FORMULA) as kast:
                with check.disposable_home() as home:
                    upgrade(stable, args.candidate, home, (kast, "install"), kast)
        case system:
            raise SystemExit(f"UNSUPPORTED_PLATFORM: {system}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
