"""Prepare one packet for fresh agents. This command fetches main but never launches a model."""

import argparse
import json
import os
import subprocess
from dataclasses import dataclass
from pathlib import Path

import agent_migrations as migrations
import agent_navigation as study
import agent_refactor as refactor
import agent_replication as replica
import agent_review as review
import agent_selection as selection
from agent_navigation import Arm, Runner
from agent_navigation_session import host_settings, run_inspection


@dataclass(frozen=True)
class Assignment:
    name: str
    runner: Runner
    arm: Arm
    task: str


def instructions(name: str) -> tuple[int, dict[Arm, str]]:
    if name in migrations.TASKS:
        return migrations.TASKS.index(name), {arm: migrations.prompt(name, arm) for arm in Arm}
    if name.startswith(study.REVIEW_PASSES):
        probes = study.oracle.load_frozen(study.ORACLE).probes
        truth = {p.id: study.expected(p) for p in probes if isinstance(p, study.oracle.Compiled)}
        proposals = review.propose(truth)
        for i, packet in enumerate(review.packets(proposals, clarified=name.startswith("clear"))):
            if packet.name == name:
                return i, {arm: review.prompt(packet, proposals, arm) for arm in Arm}
    if name.startswith("refactor"):
        for i, packet in enumerate(study.plan(refactor.TASKS)):
            if packet.name == name:
                return i, {arm: refactor.prompt(packet, arm) for arm in Arm}
    if name.startswith("replica"):
        _, proposals, packets = replica.frozen()
        for i, packet in enumerate(packets):
            if packet.name == name:
                return i, {arm: review.prompt(packet, proposals, arm) for arm in Arm}
    if name.startswith("select"):
        packets = study.plan(selection.TARGETS)
        if name.startswith("selectF"):
            packets = selection.fixture_packets(packets)
        for i, packet in enumerate(packets):
            if packet.name == name:
                return i, {arm: selection.prompt(packet, arm) for arm in Arm}
    for stage in study.STAGES:
        for i, packet in enumerate(study.stage_packets(stage)):
            if packet.name == name:
                return i, {arm: study.prompt(packet, arm) for arm in Arm}
    raise ValueError(f"Unknown packet: {name}")


def assignments(name: str) -> list[Assignment]:
    number, prompts = instructions(name)
    runners = (Runner.SOL,) if name == "smoke" else tuple(Runner)
    rows = []
    for i, runner in enumerate(runners):
        arms = tuple(Arm) if (number + i) % 2 == 0 else tuple(reversed(Arm))
        for arm in arms:
            rows.append(Assignment(f"{name}-{runner.name.lower()}-{arm}", runner, arm, prompts[arm]))
    return rows


def installed(revision: str, version: str, status: dict) -> str:
    product = status["product"]
    loaded = status["loadedVersion"]
    if (product["state"] != "VERIFIED" or loaded["state"] != "VERIFIED"
            or product["value"]["sourceRevision"] != revision
            or product["value"]["version"] != version or loaded["value"] != version):
        raise ValueError(f"Install the current main revision and verify kast status before a run: {revision}")
    return f"{revision} {version}"


def build(kast_checkout: Path) -> str:
    def output(*cmd: str) -> str:
        return subprocess.check_output(cmd, cwd=kast_checkout, text=True).strip()

    output("git", "fetch", "--quiet", "origin", "main")
    revision = output("git", "rev-parse", "FETCH_HEAD")
    return installed(revision, output("kast", "--version"), json.loads(output("kast", "status", "--json")))


def verify_host(checkout: Path, workspace: study.Workspace) -> None:
    env = os.environ.copy()
    env.update(host_settings(checkout.parent, workspace))
    command = study.inspection("kast query --name WarmStartProbe --kind class --fields name --json", Arm.KAST)
    result = run_inspection(command, checkout, env)
    if result.returncode or json.loads(result.stdout).get("type") != "COMPLETE":
        raise ValueError(f"Participant Host probe failed (exit {result.returncode}): {result.stdout[:500]}")


def prepare(root: Path, tasks: list[Assignment], version: str) -> None:
    runs = root / "runs"
    look = Path(__file__).resolve().with_name("agent_navigation_session.py")
    for task in tasks:
        study.require_build(version, study.Workspace.for_packet(task.name))
        if (runs / task.name).exists() or (runs / task.name).is_symlink():
            raise FileExistsError(f"Session already exists: {runs / task.name}")
    for task in tasks:
        session = runs / task.name
        session.mkdir(parents=True)
        (session / "home").mkdir()
        (session / "look").symlink_to(look)
        (session / "version").write_text(version + "\n")
        (session / "task").write_text(task.task)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("packet", help="For example clear01, select01 or mapping")
    parser.add_argument("--root", type=Path, required=True, help="Outside the repository, contains http4k or kast-target")
    parser.add_argument("--kast-checkout", type=Path, required=True, help="Kast clone with an origin remote")
    parser.add_argument("--verify-host", action="store_true", help="Probe the trusted warm target before writing tasks")
    args = parser.parse_args()
    root = args.root.resolve()
    tasks = assignments(args.packet)
    workspace = study.Workspace.for_packet(args.packet)
    checkout = root / workspace.directory
    revision = workspace.revision
    study.oracle._require_revision(checkout, revision)
    version = f"{build(args.kast_checkout.resolve())} {revision}"
    if args.verify_host:
        verify_host(checkout, workspace)
    prepare(root, tasks, version)
    for task in tasks:
        session = root / "runs" / task.name
        print(*task.runner.value, session / "task", session / "look", sep="\t")


if __name__ == "__main__":
    main()
