"""The Promptfoo provider of `outside_use.py`: one session for one case and one arm.

The isolation, the time limit and the trace are those of `tool_suites_agent.py`. Settings, all from the environment:
  OUTSIDE_USE_CHECKOUTS  A directory with the clean checkout of each repository, each with the name of its profile.
  TOOL_SUITES_PROVIDER, TOOL_SUITES_MODEL, TOOL_SUITES_EFFORT, TOOL_SUITES_RECORDS and TOOL_SUITES_KAST_VERSION, as there.

Keep the work directories of `outside_use_admit.py`, which hold the key, below TOOL_SUITES_RECORDS or /tmp. No session can read these.
"""

from __future__ import annotations

import argparse
import subprocess
from collections.abc import Mapping, Sequence
from pathlib import Path
from typing import cast

import tool_suites_agent as agent
from outside_use import PROFILES, Case, CaseSet, Profile, by_id, load
from tool_suites import Record
from tool_suites_agent import Arm, SetupError
from tool_suites_provider import NoAnswer, Subject, setting
from tool_suites_sandbox import NoIsolation


def checkout(repository: str) -> Path:
    """The checkout of a repository, if it is clean and at the revision that the key describes."""
    work, profile = Path(setting("OUTSIDE_USE_CHECKOUTS")).resolve() / repository, Profile.read(PROFILES / f"{repository}.json")
    if not work.is_dir():
        raise SetupError(f"MISSING_CHECKOUT: {work} is absent")
    head = subprocess.run(["git", "rev-parse", "HEAD"], cwd=work, capture_output=True, text=True, check=True).stdout.strip()
    changed = subprocess.run(["git", "status", "--porcelain", "--untracked-files=no"], cwd=work, capture_output=True, text=True, check=True).stdout
    if head != profile.revision or changed:
        raise SetupError(f"WRONG_REVISION: {work} is not a clean {profile.revision}")
    return work


def arm_text(arm: Arm, skill: Path) -> str:
    match arm:
        case Arm.SOURCE:
            return ""
        case Arm.KAST:
            return agent.skill_text(skill)
        case Arm.GUIDED | Arm.BEFORE:
            raise SetupError("NO_SUCH_ARM: this suite has the arms source and kast")


def task(case: Case, arm: Arm) -> agent.Task:
    return agent.Task(case.id, checkout(case.repository), {}, lambda skill: arm_text(arm, skill))


def call_session(prompt: str, options: Mapping[str, object], context: Mapping[str, object]) -> Record:
    arm = Arm(cast(Record, options["config"])["arm"])
    case = by_id(str(cast(Record, context["vars"])["case"]))
    return agent.respond(lambda: agent.run(task(case, arm), arm, Subject.chosen(), prompt))


def check(arms: Sequence[Arm]) -> None:
    """Prove each arm on each drawn repository without a model, before a session costs money."""
    subject, kast, records = Subject.chosen(), agent.Kast.find(), Path(setting("TOOL_SUITES_RECORDS")).resolve()
    for case in {case.repository: case for case in (*load(CaseSet.SCREEN.path), *load(CaseSet.COMPARISON.path))}.values():
        for arm in arms:
            version, made = agent.check_version(arm, kast), task(case, arm)
            if arm is not Arm.SOURCE:
                agent.start_kast(kast, made.work)
            agent.prove_isolation(made, arm, subject, kast, records)
            print(f"READY: {case.repository} {arm.value}, Kast {version}", flush=True)


def main() -> int:
    """`check ARM...` opens the answers and the checkout as a session of each arm would."""
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["check"])
    parser.add_argument("arms", nargs="+", type=Arm, choices=[Arm.SOURCE, Arm.KAST], metavar="ARM")
    try:
        check(parser.parse_args().arms)
    except (SetupError, NoAnswer, NoIsolation) as error:
        print(error)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
