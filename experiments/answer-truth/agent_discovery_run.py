"""Prepare the two help menus and six assignments for a qualified discovery task."""

import argparse
import hashlib
import subprocess
from pathlib import Path

import agent_batch
import agent_discovery as trial
import agent_navigation as study
from agent_replication import REVISION

ASSETS = study.DATA / "discovery-assets.tsv"
SKILL = Path("agent-tools/skills/kast")
FILES = ["SKILL.md", "recipes.md", "scripts/kast-recipe", "scripts/recipe-rejections.sh"]
TOOL_CONDITIONS = (trial.Condition.INSTALLED, trial.Condition.LOCAL)


def inventory(views: Path) -> str:
    rows = []
    for condition in TOOL_CONDITIONS:
        for name in [*FILES, "help.txt"]:
            file = Path(condition) / name
            data = (views / file).read_bytes()
            if name == "SKILL.md" and ("description: " + trial.DESCRIPTION) not in data.decode().splitlines():
                raise ValueError("Skill description drift")
            rows.append(f"{file}\t{hashlib.sha256(data).hexdigest()}\n")
    return "".join(rows)


def stage(views: Path, repo: Path, executable: Path, local: str) -> str:
    views.mkdir()
    for condition in TOOL_CONDITIONS:
        installed = condition == trial.Condition.INSTALLED
        dest = views / condition
        (dest / "scripts").mkdir(parents=True)
        for name in FILES:
            ref = f"{REVISION if installed else local}:{SKILL / name}"
            (dest / name).write_bytes(subprocess.check_output(["git", "show", ref], cwd=repo))
        help_text = subprocess.check_output(["kast" if installed else str(executable), "--help"], cwd=repo)
        (dest / "help.txt").write_bytes(help_text)
    return inventory(views)


def jobs(number: int, packet: study.Packet):
    for runner, arm in trial.order(number):
        yield f"{packet.name}-{runner.name.lower()}-{arm}", runner, arm


def prepare(root: Path, repo: Path, name: str) -> None:
    if inventory(root / "views") != ASSETS.read_text():
        raise ValueError("Menu files changed")
    source = root / "kast-target"
    study.oracle._require_revision(source, REVISION)
    tasks = study.plan(trial.PLAN)
    if tasks != trial.choose(source):
        raise ValueError("Assignment drift")
    number, task = next((i, p) for i, p in enumerate(tasks, 1) if p.name == name)
    version = f"{agent_batch.build(repo)} {REVISION}"
    study.require_build(version, study.Workspace.KAST)
    if not version.startswith(REVISION + " "):
        raise ValueError("Requalify the installed menu and build on current main before a new run")
    agent_batch.verify_host(source.resolve(), study.Workspace.KAST)
    expected = [("control", "COMPILE_ERROR"), *((p.name, "PASS") for p in tasks)]
    rows = [line.split("\t") for line in (root / "controls.tsv").read_text().splitlines()]
    if [(key, grade) for key, _, grade in rows] != expected:
        raise ValueError("Missing or unexpected reference build")
    for key, digest, grade in rows:
        path = root / "builds" / digest
        if ((path / "grade").read_text().splitlines()[0] != grade
                or (path / "version").read_text().strip() != REVISION
                or hashlib.sha256((path / "change.diff").read_bytes()).hexdigest() != digest):
            raise ValueError(f"Invalid control for {key}")
    run = root / "runs"
    if any((run / key).exists() or (run / key).is_symlink() for key, _, _ in jobs(number, task)):
        raise FileExistsError(f"Session already exists for {task.name}")
    for key, runner, arm in jobs(number, task):
        session = run / key
        (session / "home").mkdir(parents=True)
        (session / "look").symlink_to(Path(__file__).resolve().with_name("agent_navigation_session.py"))
        (session / "version").write_text(version + "\n")
        (session / "task").write_text(trial.prompt(task, arm))
        print(*runner.value, session / "task", session / "look", sep="\t")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--kast-checkout", type=Path, required=True)
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument("--stage", type=Path, metavar="LOCAL_EXECUTABLE", help="Create the views and print the manifest")
    action.add_argument("--prepare", metavar="PACKET")
    parser.add_argument("--local", default=trial.LOCAL, help="Candidate revision with the same pinned assets")
    args = parser.parse_args()
    if args.stage:
        print(stage(args.root.resolve() / "views", args.kast_checkout.resolve(), args.stage.resolve(), args.local), end="")
    else:
        prepare(args.root.resolve(), args.kast_checkout.resolve(), args.prepare)
