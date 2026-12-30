"""The Promptfoo provider of `outside_use.py`: one Claude Code session for one case and one arm.

The isolation, the time limit and the trace are those of `tool_suites_agent.py`. Settings, all from the environment:
  OUTSIDE_USE_CHECKOUTS  A directory with the clean checkout of each repository, each with the name of its profile.
  TOOL_SUITES_MODEL, TOOL_SUITES_RECORDS and TOOL_SUITES_EFFORT, as in `tool_suites_agent.py`.

Keep the work directories of `outside_use_admit.py`, which hold the key, below TOOL_SUITES_RECORDS or /tmp. No session can read these.
"""

from __future__ import annotations

import os
import subprocess
from collections.abc import Mapping
from pathlib import Path
from typing import cast

import tool_suites_agent as agent
from outside_use import PROFILES, Profile, by_id
from tool_suites import Record
from tool_suites_agent import Arm, Kast, SetupError


def checkout(repository: str) -> Path:
    """The checkout of a repository, if it is clean and at the revision that the key describes."""
    work, profile = Path(agent.setting("OUTSIDE_USE_CHECKOUTS")).resolve() / repository, Profile.read(PROFILES / f"{repository}.json")
    if not work.is_dir():
        raise SetupError(f"MISSING_CHECKOUT: {work} is absent")
    head = subprocess.run(["git", "rev-parse", "HEAD"], cwd=work, capture_output=True, text=True, check=True).stdout.strip()
    changed = subprocess.run(["git", "status", "--porcelain", "--untracked-files=no"], cwd=work, capture_output=True, text=True, check=True).stdout
    if head != profile.revision or changed:
        raise SetupError(f"WRONG_REVISION: {work} is not a clean {profile.revision}")
    return work


def arm_text(arm: Arm, kast: Kast) -> str:
    match arm:
        case Arm.SOURCE:
            return ""
        case Arm.KAST:
            return agent.skill_text(kast)
        case Arm.GUIDED:
            raise SetupError("NO_SUCH_ARM: this suite has the arms source and kast")


def call_session(prompt: str, options: Mapping[str, object], context: Mapping[str, object]) -> Record:
    arm = Arm(cast(Record, options["config"])["arm"])
    case = by_id(str(cast(Record, context["vars"])["case"]))
    return agent.respond(lambda: agent.run_session(
        case.id, checkout(case.repository), {}, arm, lambda kast: arm_text(arm, kast), agent.setting("TOOL_SUITES_MODEL"),
        os.environ.get("TOOL_SUITES_EFFORT", "low"), prompt))
