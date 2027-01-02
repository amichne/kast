"""Runs the planned comparison of the tool suites, one session at a time. A run costs money.

One Kast can be installed at a time, so the sessions are in three blocks: half of arm `kast-before`,
all pairs of `source` and `kast`, and the other half of `kast-before`. The seed decides the rest of the order.

Each session has its own result file in the output directory. A second run of a block skips the sessions that have an answer.
`run.json` there records what all sessions share, such as the Kast versions, the model and the commits. A block stops with `RUN_CHANGED`
when one of them differs, so that no arm mixes two builds.
The run stops at the first session that the harness broke, and before a session when the recorded cost reached the limit.

Usage:
  python tool_suites_run.py session CASE ARM --out NEW_DIRECTORY
  python tool_suites_run.py grade CASE REPLY_FILE
  python tool_suites_run.py plan --seed N
  python tool_suites_run.py check [ARM...]
  python tool_suites_run.py run BLOCK --seed N --out DIRECTORY --limit-usd AMOUNT

`session` writes a task for an existing agent. The caller supplies isolation and runs the agent in the pinned project.
`grade` checks its reply. The question holds the whole skill, because the caller starts the agent. Neither command launches a provider or records an episode of the paid comparison.

BLOCK is `before-1`, `pairs` or `before-2`. The settings are the ones of `tool_suites_agent.py` and `tool_suites_provider.py`.
`check` checks isolation, local settings and the installed Kast without starting a model.
"""

from __future__ import annotations

import argparse
import json
import random
import subprocess
import tempfile
import time
from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path

from tool_suites import DEVELOPED_ON, Case, Spent, Suite, UnknownCost, Verdict, Workspace, digest, grade, load, paired_cases, parse, read_results
from tool_suites_agent import (
    BEFORE_SKILL_COMMIT, BEFORE_VERSION, PLUGIN, REPOSITORY, Arm, Kast, Place, arm_text, check_version, checkout, plugin_of, prove_isolation, question,
    start_kast, task,
)
from tool_suites_provider import Delivery, SetupError, Subject, delivery, described, program_version, setting
from tool_suites_sandbox import NoIsolation, System

CONFIGS = Path(__file__).resolve().parent / "tool-suites"
BLOCKS = ("before-1", "pairs", "before-2")
# What the limit counts for a session that ended without a known cost. It is more than twice the mean of the most expensive arm so far.
UNKNOWN_USD = 2.0
# Kast exits 10 for a valid request without a complete proof. The warming query needs only an answer of the Host.
HOST_ANSWERED = frozenset({0, 10})


@dataclass(frozen=True)
class Planned:
    case: Case
    arm: Arm

    @property
    def name(self) -> str:
        return f"{self.case.id}.{self.arm.value}"


def plan(cases: Sequence[Case], seed: int) -> dict[str, tuple[Planned, ...]]:
    """The sessions of each block, in their order."""
    chosen = list(paired_cases(cases))
    # No change concerns the other library cases, so the older Kast does not answer them.
    changed = [case for case in chosen if case.suite is not Suite.LIBRARY_USES or case.id in DEVELOPED_ON]
    order = random.Random(seed)
    order.shuffle(chosen)
    order.shuffle(changed)
    first = [(Arm.SOURCE, Arm.KAST) if n % 2 else (Arm.KAST, Arm.SOURCE) for n in range(len(chosen))]
    order.shuffle(first)
    half = len(changed) // 2
    before = tuple(Planned(case, Arm.BEFORE) for case in changed)
    pairs = tuple(Planned(case, arm) for case, arms in zip(chosen, first, strict=True) for arm in arms)
    return dict(zip(BLOCKS, (before[:half], pairs, before[half:]), strict=True))


def _said(arguments: Sequence[str], work: Path) -> str:
    return subprocess.run(arguments, cwd=work, capture_output=True, text=True, check=True).stdout.strip()


def shared(seed: int, subject: Subject) -> dict[str, str]:
    """What must stay equal in all sessions of a run."""
    # The sessions get the plugin of this checkout, and the harness grades with its code.
    changed = _said(["git", "status", "--porcelain", "--", str(PLUGIN), str(CONFIGS.parent)], REPOSITORY)
    if changed:
        raise SetupError(f"UNCOMMITTED: commit these files, so that the run can name what it used:\n{changed}")
    return {
        "seed": str(seed),
        "kast": setting("TOOL_SUITES_KAST_VERSION"),
        "kast_before": BEFORE_VERSION,
        "skill_before": BEFORE_SKILL_COMMIT,
        **described(subject),
        "program": _said(program_version(subject), REPOSITORY),
        "sandbox": System.here().value,
        "repository": _said(["git", "rev-parse", "HEAD"], REPOSITORY),
        "cases": digest(load()),
        **{workspace.value: _said(["git", "rev-parse", "HEAD"], checkout(workspace)) for workspace in (Workspace.HTTP4K, Workspace.KONSIST)},
    }


def bind(out: Path, now: dict[str, str]) -> None:
    """Record the run in a new directory, or refuse a directory that holds sessions of another run."""
    path = out / "run.json"
    if path.is_file():
        before = json.loads(path.read_text(encoding="utf-8"))
        differ = [f"{name}: {before.get(name)} before, {now.get(name)} now" for name in sorted({*before, *now}) if before.get(name) != now.get(name)]
        if differ:
            raise SetupError(f"RUN_CHANGED: use a new directory, or restore {'; '.join(differ)}")
        return
    if any(out.glob("*.result.json")):
        raise SetupError(f"RUN_UNKNOWN: {out} has results and no run.json")
    path.write_text(json.dumps(now, indent=1) + "\n", encoding="utf-8")


def spent(out: Path) -> float:
    """The recorded cost of every session in the directory, repeats included."""
    total = 0.0
    for path in out.glob("*.result.json"):
        episodes, failed = read_results(path)
        total += UNKNOWN_USD * len(failed)
        for episode in episodes:
            match episode.cost:
                case Spent(usd):
                    total += usd
                case UnknownCost.TIME_LIMIT:
                    total += UNKNOWN_USD
    return total


def warm(sessions: Sequence[Planned], kast: Kast) -> dict[str, float]:
    """Ask each project once for a type that no case asks for, so that no session pays for the start of the Host."""
    seconds = {}
    for workspace in sorted({planned.case.workspace for planned in sessions}, key=lambda w: w.value):
        match workspace:
            case Workspace.HTTP4K:
                directory = "core"
            case Workspace.KONSIST:
                directory = "lib"
            case Workspace.REPLACEMENT:
                raise SetupError("NOT_PLANNED: the comparison has no case of the replacement project")
        started = time.monotonic()
        asked = subprocess.run([str(kast.command), "query", "--all", "--kind", "function", "--in", directory, "--return-type", "kotlin.Boolean",
                                "--accepted-completeness=partial", "--json"], cwd=checkout(workspace), capture_output=True, text=True, check=False)
        if asked.returncode not in HOST_ANSWERED:
            raise SetupError(f"KAST_NOT_READY: {workspace.value}: {asked.stdout[-300:]}")
        seconds[workspace.value] = round(time.monotonic() - started, 1)
    return seconds


def check(arms: Sequence[Arm], subject: Subject, kast: Kast) -> None:
    """Prove each arm on each project before a session costs money."""
    records = Path(setting("TOOL_SUITES_RECORDS")).resolve()
    # The first case of each project stands for it, because the policy depends on the project and the arm only.
    for case in {case.workspace: case for case in reversed(paired_cases(load()))}.values():
        for arm in arms:
            version = check_version(arm, kast)
            if arm is not Arm.SOURCE:
                start_kast(kast, checkout(case.workspace))
            prove_isolation(task(case, arm, delivery(subject.provider)), arm, subject, kast, records)
            print(f"READY: {case.workspace.value} {arm.value}, Kast {version}", flush=True)


def ask(planned: Planned, target: Path) -> None:
    subprocess.run(["promptfoo", "eval", "-c", f"{planned.case.suite.value}.yaml", "--no-cache", "--no-table", "--no-write", "-j", "1",
                    "--filter-providers", f"^{planned.arm.value}$", "--filter-pattern", f"^{planned.case.id}$", "-o", str(target)],
                   cwd=CONFIGS, check=False)
    # Promptfoo also ends with an error when an answer is wrong, so only the file shows if there was a session.
    if not target.is_file():
        raise SetupError(f"NO_RESULT: Promptfoo wrote no result for {planned.name}")


def run(sessions: Sequence[Planned], out: Path, limit_usd: float) -> int:
    for number, planned in enumerate(sessions, 1):
        target = out / f"{planned.name}.result.json"
        if target.is_file():
            if not read_results(target)[1]:
                continue
            # The broken session stays in the directory, for its cost and for the report.
            target.rename(out / f"{planned.name}.broken-{time.time_ns()}.result.json")
        paid = spent(out)
        if paid >= limit_usd:
            print(f"SPENDING_LIMIT: ${paid:.2f} of ${limit_usd:.2f} is spent, and {len(sessions) - number + 1} sessions of this block have not run")
            return 3
        ask(planned, target)
        episodes, failed = read_results(target)
        if failed or len(episodes) != 1:
            print(f"BROKEN_SESSION: {planned.name}: {failed or f'{len(episodes)} results'}")
            return 1
        print(f"{number}/{len(sessions)} {planned.name} {episodes[0].verdict.name} {episodes[0].seconds:.0f}s", flush=True)
    return 0


def checked(arms: Sequence[Arm]) -> int:
    try:
        subject = Subject.chosen()
        print(json.dumps(described(subject) | {"program": _said(program_version(subject), REPOSITORY)}))
        check(arms, subject, Kast.find())
        return 0
    except (SetupError, NoIsolation) as error:
        print(error)
        return 2


def session(case: Case, arm: Arm, out: Path) -> None:
    """Write only the material the participant can see. Keep the answer key with the grader."""
    if arm is not Arm.SOURCE:
        kast = Kast.find()
        check_version(arm, kast)
        start_kast(kast, checkout(case.workspace))
    with tempfile.TemporaryDirectory(prefix="case-skill-") as unpacked:
        plugin = None if arm is Arm.SOURCE else plugin_of(arm, Path(unpacked))
        out.mkdir(mode=0o700)
        place = Place.make(out, case.inputs, plugin)
    (out / "question.txt").write_text(question(case.prompt, place, arm_text(arm, case.suite, place.skill, Delivery.PROMPT)), encoding="utf-8")


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("plan", "run"):
        command = commands.add_parser(name)
        command.add_argument("--seed", type=int, required=True)
        if name == "run":
            command.add_argument("block", choices=BLOCKS)
            command.add_argument("--out", type=Path, required=True)
            command.add_argument("--limit-usd", type=float, required=True)
    commands.add_parser("check").add_argument("arms", nargs="*", type=Arm, default=[Arm.SOURCE, Arm.KAST])
    prepare = commands.add_parser("session")
    prepare.add_argument("case")
    prepare.add_argument("arm", choices=[arm.value for arm in Arm])
    prepare.add_argument("--out", type=Path, required=True)
    assess = commands.add_parser("grade")
    assess.add_argument("case")
    assess.add_argument("reply", type=Path)
    arguments = parser.parse_args(argv)
    if arguments.command in ("session", "grade"):
        case = next((item for item in load() if item.id == arguments.case), None)
        if case is None:
            parser.error(f"unknown case: {arguments.case}")
        try:
            if arguments.command == "session":
                session(case, Arm(arguments.arm), arguments.out)
                print(arguments.out / "question.txt")
                return 0
            if arguments.reply.is_symlink() or not arguments.reply.is_file():
                raise SetupError("INVALID_REPLY: supply a regular file after the session has ended")
            result = grade(parse(arguments.reply.read_text(encoding="utf-8"), case), case)
            print(f"{case.id} {result.verdict.name} missed={len(result.missed)} extra={len(result.extra)}")
            return 0 if result.verdict is Verdict.TRUSTED else 1
        except (SetupError, OSError, UnicodeDecodeError) as error:
            print(error)
            return 2
    if arguments.command == "check":
        return checked(arguments.arms)
    blocks = plan(load(), arguments.seed)
    if arguments.command == "plan":
        for block, sessions in blocks.items():
            for planned in sessions:
                print(block, planned.case.id, planned.arm.value, sep="\t")
        return 0
    sessions, out = blocks[arguments.block], arguments.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    try:
        kast, subject = Kast.find(), Subject.chosen()
        check(sorted({planned.arm for planned in sessions}, key=lambda arm: arm.value), subject, kast)
        bind(out, shared(arguments.seed, subject))
        (out / f"{arguments.block}.warm.json").write_text(json.dumps(warm(sessions, kast)) + "\n", encoding="utf-8")
        return run(sessions, out, arguments.limit_usd)
    except (SetupError, NoIsolation) as error:
        print(error)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
