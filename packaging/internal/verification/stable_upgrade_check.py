"""Upgrade stable 0.55.2 to one release candidate, with a Kotlin query before and after.

Release gate 3 of docs/release-checklist.md. The `installed` route uses the upgrade command of
0.55.2. The `homebrew` route uses the published formula on an Apple silicon Mac. Each run uses a
disposable HOME and downloads published builds. It needs one coding agent on PATH.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import sys
from collections.abc import Mapping
from enum import Enum
from pathlib import Path

if not sys.flags.isolated:
    sys.path[:0] = [str(Path(__file__).resolve().parent)]

import homebrew_check as check

REPOSITORY = Path(__file__).resolve().parents[3]
WORKSPACE_SOURCES = ("build.gradle.kts", "settings.gradle.kts", "core", "logging")
WRAPPER = (
    "gradlew",
    "gradle/wrapper/gradle-wrapper.jar",
    "gradle/wrapper/gradle-wrapper.properties",
)
LOGGER = "logging/src/main/kotlin/repro/logging/FixtureLogger.kt"
LOGGER_USES = 5
CONTRACT = 24
HEAP = "KAST_HOST_MAX_HEAP_MIB=2048"
# 0.55.2 could save these. 1.0.0 ignores them, and must still start with them.
SAVED_SETTINGS = f"{HEAP}\nCODEX_HOME=/nonexistent/codex\nKAST_APP_SERVER_PUBLIC_ENDPOINT=unused\n"


class Route(Enum):
    INSTALLED = "installed"
    HOMEBREW = "homebrew"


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


def upgrade(route: Route, candidate: str, home: Path, homebrew: str | None) -> None:
    environment = {**os.environ, "HOME": str(home)}
    script_command = home / ".local/bin/kast"
    share = home / ".local/share/kast"
    settings = share / "installation/config/environment"
    root = workspace(home, environment)

    installer = check.run(
        ("curl", "--fail", "--silent", "--show-error", check.SCRIPT_INSTALLER), environment
    )
    _ = check.run(
        ("/bin/bash", "-c", installer, "--", "--version", check.SCRIPT_VERSION), environment
    )
    saved = settings.read_text() + SAVED_SETTINGS
    _ = settings.write_text(saved)
    before = (str(script_command), "query", "--name", "FixtureLogger", "--json")
    answer = document(before, environment, root)
    check.require("FixtureLogger" in json.dumps(answer), "0.55.2 answers a query")

    match route:
        case Route.INSTALLED:
            kast = str(script_command)
        case Route.HOMEBREW:
            if homebrew is None:
                raise SystemExit("stable-upgrade-check: the homebrew route needs the formula")
            kast = homebrew
    _ = check.run((kast, "upgrade", "--commit", candidate), environment)
    product = json.loads((share / "management.json").read_text())["product"]
    check.require(product["sourceRevision"] == candidate, "the candidate is installed")
    check.require(settings.read_text() == saved, "the upgrade keeps the saved settings")
    check.require(script_command.exists() is (route is Route.INSTALLED), "one kast command stays")

    contract = document((kast, "describe", "--json"), environment, root)["public_contract_version"]
    check.require(contract == CONTRACT, f"the candidate reports contract {CONTRACT}")
    uses = document(
        (kast, "uses", "--name", "loggerFunction", "--file", LOGGER, "--line", "5", "--json"),
        environment,
        root,
    )
    summary, found = uses.get("completeness"), uses.get("uses")
    check.require(
        isinstance(summary, dict) and summary.get("state") == "COMPLETE", "the answer is complete"
    )
    check.require(
        isinstance(found, list) and len(found) == LOGGER_USES,
        f"the candidate finds {LOGGER_USES} uses",
    )
    _ = check.run((kast, "agent", "install", "claude"), environment)
    _ = check.run((kast, "uninstall"), environment)
    print(f"stable-upgrade-check: passed: {route.value} {product['releaseTag']}", flush=True)


def revision(value: str) -> str:
    if re.fullmatch(r"[0-9a-f]{40}", value) is None:
        raise argparse.ArgumentTypeError("a candidate is a 40-hex build revision")
    return value


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    _ = parser.add_argument("--candidate", type=revision, required=True)
    _ = parser.add_argument("--route", type=Route, choices=tuple(Route), required=True)
    args = parser.parse_args()
    if shutil.which("claude") is None:
        raise SystemExit("MISSING_TOOL: claude is not on PATH")
    match args.route:
        case Route.INSTALLED:
            with check.disposable_home() as home:
                upgrade(args.route, args.candidate, home, None)
        case Route.HOMEBREW:
            brew = shutil.which("brew")
            if brew is None:
                raise SystemExit("MISSING_TOOL: brew is not on PATH")
            environment = {**os.environ, **check.BREW_ENVIRONMENT}
            with check.installed(brew, environment, check.PUBLISHED_FORMULA) as kast:
                with check.disposable_home() as home:
                    upgrade(args.route, args.candidate, home, kast)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
