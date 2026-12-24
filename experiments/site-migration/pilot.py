#!/usr/bin/env python3
"""Drive the frozen site-migration study on one machine: warm, run, grade, report. RUNBOOK.md gives the commands.

    pilot.py warm    each task's base build, and proof that the compiler oracle gives the frozen site list here
    pilot.py run     the episodes that have no result yet, one at a time, in the frozen order
    pilot.py grade   the compiler's grade of each episode that has none
    pilot.py report  copy the publishable records out of the state directory, and analyse the pilot

Each value of the machine comes from an argument or an environment variable. A missing one stops with a named error.
Each command can be interrupted and started again: it does only the work that has no result.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

import analysis
import episode_runner
import grader
import site_oracle
import task_builder
from episode_runner import Arm, End, Harness
from clean_git import decode
from site_oracle import Compiled, Declaration, TaskError

HERE = Path(__file__).resolve().parent
FROZEN = ("analysis.py", "clean_git.py", "episode_runner.py", "grader.py", "pilot.py", "prompts/arm-kast.md", "prompts/task.md", "protocol.json",
          "repositories.gradle", "site-oracle.gradle", "site_oracle.py", "task_builder.py", "tasks.json")
SHARED = ("../answer-truth/compiler_oracle.py", "../natural-tasks/episode_runner.py")
REQUIRED_TOOLS = ("git", "python3")
OPTIONAL_TOOLS = ("node", "rg", "fd")
SYSTEM_PATH = ("/usr/bin", "/bin", "/usr/sbin", "/sbin")
PUBLISHED = ("episode.json", "grade.json", "patch.diff", episode_runner.ACCOUNT_FILE)


class Set(Enum):
    DEVELOPMENT = "development"
    PILOT = "pilot"


@dataclass(frozen=True)
class Episode:
    task: Mapping[str, object]
    arm: Arm

    @property
    def name(self) -> str:
        return f"{self.task['id']}.{self.arm.value}"


@dataclass(frozen=True)
class State:
    """The operator's state directory. It holds checkouts, traces and the study's Gradle home, and is never published."""

    root: Path

    def area(self, *names: str) -> Path:
        path = self.root.joinpath(*names)
        path.mkdir(parents=True, exist_ok=True)
        return path

    def record(self, chosen: Set, episode: Episode) -> Path:
        return self.area("records", chosen.value) / episode.name


def digests(names: Sequence[str]) -> dict[str, str]:
    return {name: hashlib.sha256((HERE / name).read_bytes()).hexdigest() for name in names}


def require_frozen() -> str:
    """The digest of the freeze, after proof that no frozen file differs from it."""
    path = HERE / "frozen.json"
    if not path.is_file():
        raise TaskError("NOT_FROZEN", "frozen.json is absent")
    frozen = json.loads(path.read_text(encoding="utf-8"))["files"]
    current = digests([*FROZEN, *SHARED])
    changed = sorted(name for name in {*frozen, *current} if frozen.get(name) != current.get(name))
    if changed:
        raise TaskError("FROZEN_FILE_CHANGED", f"{', '.join(changed)} differ from the freeze; check out the freeze commit")
    return hashlib.sha256(path.read_bytes()).hexdigest()


def order(document: Mapping[str, object], chosen: Set) -> list[Episode]:
    """Each task's two arms next to each other. The arm that goes first alternates from task to task."""
    match chosen:
        case Set.DEVELOPMENT:
            tasks = document["development"]
        case Set.PILOT:
            tasks = document["tasks"]
    assert isinstance(tasks, list)
    episodes: list[Episode] = []
    for index, task in enumerate(sorted(tasks, key=lambda item: str(item["id"]))):
        arms = (Arm.SOURCE, Arm.KAST) if index % 2 == 0 else (Arm.KAST, Arm.SOURCE)
        episodes += [Episode(task, arm) for arm in arms]
    return episodes


def java_home(version: str) -> Path:
    name = f"JAVA_HOME_{version}"
    value = os.environ.get(name)
    if not value:
        raise TaskError("MISSING_ENV", f"set {name} to the home directory of a JDK {version}")
    if not (Path(value) / "bin" / "java").is_file():
        raise TaskError("MISSING_JAVA_HOME", f"{name}={value} has no bin/java")
    return Path(value)


def gradle_home(state: State, document: Mapping[str, object]) -> Path:
    """The study's own Gradle home, so that no setting of the operator's enters a build. Both arms and the grader share it."""
    tasks = [*document["tasks"], *document["development"]]  # type: ignore[misc]
    versions = {str(task["java_version"]) for task in tasks} | set(document.get("toolchains", []))  # type: ignore[arg-type]
    homes = [str(java_home(version)) for version in sorted(versions, key=int)]
    home = state.area("gradle-home")
    (home / "gradle.properties").write_text(
        f"org.gradle.java.installations.paths={','.join(homes)}\norg.gradle.java.installations.auto-download=false\n"
        "org.gradle.daemon.idletimeout=60000\n", encoding="utf-8")
    shutil.copyfile(HERE / "repositories.gradle", state.area("gradle-home", "init.d") / "repositories.gradle")
    return home


def arm_path(state: State, arm: Arm, harness: Harness) -> str:
    """A PATH made for one arm: links to named tools, then the system directories. Only the kast arm gets a kast link."""
    required = [*REQUIRED_TOOLS, episode_runner.harness_executable(harness)]
    match arm:
        case Arm.SOURCE:
            pass
        case Arm.KAST:
            required.append("kast")
    directory = state.root / f"bin-{arm.value}"
    shutil.rmtree(directory, ignore_errors=True)
    directory.mkdir(parents=True)
    for name in required:
        found = shutil.which(name)
        if found is None:
            raise TaskError("MISSING_TOOL", f"{name} is not on PATH")
        (directory / name).symlink_to(found)
    for name in OPTIONAL_TOOLS:
        found = shutil.which(name)
        if found is not None:
            (directory / name).symlink_to(found)
    path = os.pathsep.join([str(directory), *SYSTEM_PATH])
    episode_runner.check_path(arm, path)
    return path


def tool_version(name: str) -> str:
    found = shutil.which(name)
    if found is None:
        raise TaskError("MISSING_TOOL", f"{name} is not on PATH")
    lines = subprocess.run([found, "--version"], capture_output=True, text=True).stdout.strip().splitlines()
    return lines[-1] if lines else "unknown"


@dataclass(frozen=True)
class KastBuild:
    version: str
    main_commit: str
    build_commit: str


def kast_build() -> KastBuild:
    """The installed Kast. The evaluation rules need the main commit with each result, not the version alone."""
    version = tool_version("kast")
    done = subprocess.run([str(shutil.which("kast")), "status", "--json"], capture_output=True, text=True)
    try:
        value = json.loads(done.stdout)["installedBuild"]["value"]
        return KastBuild(version, str(value["mainRevision"]), str(value["buildRevision"]))
    except (json.JSONDecodeError, KeyError, TypeError) as error:
        raise TaskError("KAST_BUILD_UNKNOWN", "kast status --json names no main commit of the installed build") from error


def require_same_run(state: State, chosen: Set, run: Mapping[str, object]) -> None:
    """One freeze, model, harness version and Kast version for all episodes of a set."""
    path = state.area("records", chosen.value) / "run.json"
    if not path.is_file():
        path.write_text(json.dumps(run, indent=1, sort_keys=True) + "\n", encoding="utf-8")
        return
    first = json.loads(path.read_text(encoding="utf-8"))
    changed = sorted(key for key in {*first, *run} if first.get(key) != run.get(key))
    if changed:
        detail = "; ".join(f"{key}: {first.get(key)} then {run.get(key)}" for key in changed)
        raise TaskError("RUN_CHANGED", f"the set started with other values ({detail}). Restore them.")


def require_one_freeze(state: State) -> None:
    """Refuse a state directory with a record of another freeze, so that no old build proof or harness check counts."""
    current = require_frozen()
    records = [*state.area("warm").glob("*.json"), *state.area("records").glob("*/run.json")]
    other = sorted(str(path.relative_to(state.root)) for path in records
                   if json.loads(path.read_text(encoding="utf-8"))["freeze"] != current)
    if other:
        raise TaskError("STATE_OF_ANOTHER_FREEZE", f"{state.root} holds records of another freeze ({other[0]}, {len(other)} in total); "
                                                   "use a new state directory")


def set_aside(state: State, record: Path) -> None:
    """Keep an interrupted record as evidence and make its place free. Nothing is deleted."""
    parent = state.area("interrupted")
    number = 1 + sum(1 for path in parent.iterdir() if path.name.startswith(f"{record.name}."))
    record.rename(parent / f"{record.name}.{number}")


def needs_run(record: Path) -> bool:
    """True when the episode has no result: no record, an interrupted one, or a start with no model response."""
    if not (record / "episode.json").is_file():
        return True
    result = json.loads((record / "episode.json").read_text(encoding="utf-8"))
    return int(result["trace"]["responses"]) == 0


def warm(arguments: argparse.Namespace, document: Mapping[str, object], state: State) -> None:
    home = gradle_home(state, document)
    freeze = require_frozen()
    for task in [*document["development"], *document["tasks"]]:  # type: ignore[misc]
        receipt = state.area("warm") / f"{task['id']}.json"
        if receipt.is_file():
            continue
        work = state.area("bases") / str(task["id"])
        if not (work / ".git").is_dir():
            shutil.rmtree(work, ignore_errors=True)
            episode_runner.prepare(arguments.repositories.format(repository=task["repository"]), str(task["base_commit"]), work)
        env = site_oracle.build_environment(java_home(str(task["java_version"])), home)
        built, seconds, output = task_builder.warm(work, task["compile_tasks"], env, attempts=2)
        (state.area("warm") / f"{task['id']}.log").write_text(output, encoding="utf-8")
        if not built:
            raise TaskError("BASE_DOES_NOT_BUILD", f"{task['id']}: {task_builder.failure_line(output)}")
        result, probe_seconds, output = site_oracle.probe(work, Declaration.decode(task["declaration"]),
                                                          site_oracle.gradle_command(task["compile_tasks"]), env)
        found = site_oracle.sites(result.uses) if isinstance(result, Compiled) else None
        if found != task["oracle"]["sites"]:
            (state.area("warm") / f"{task['id']}.log").write_text(output, encoding="utf-8")
            raise TaskError("ORACLE_DIFFERS", f"{task['id']}: the compiler gives {'no result' if found is None else len(found)} "
                                              f"here and {len(task['oracle']['sites'])} sites in the freeze")
        receipt.write_text(json.dumps({"freeze": freeze, "build_seconds": seconds, "probe_seconds": probe_seconds,
                                       "sites": len(found)}) + "\n", encoding="utf-8")
        print(json.dumps({"warm": task["id"], "sites": len(found)}), flush=True)


def run(arguments: argparse.Namespace, document: Mapping[str, object], state: State, protocol: Mapping[str, object]) -> None:
    freeze, chosen = require_frozen(), Set(arguments.set)
    parameters = protocol["parameters"]
    assert isinstance(parameters, dict)
    harness = Harness(parameters["harness"])
    match harness:
        case Harness.PI:
            pass
        case Harness.CLAUDE_CODE:
            raise TaskError("HARNESS_NOT_PI", "the owner decided that this study runs on Pi; this driver starts no other harness")
    match chosen:
        case Set.DEVELOPMENT:
            pass
        case Set.PILOT:
            for episode in order(document, Set.DEVELOPMENT):
                if not (state.record(Set.DEVELOPMENT, episode) / "grade.json").is_file():
                    raise TaskError("HARNESS_CHECK_MISSING", f"{episode.name} has no grade; run and grade --set development first")
    home = gradle_home(state, document)
    paths = {arm: arm_path(state, arm, harness) for arm in Arm}
    build = kast_build()
    require_same_run(state, chosen, {
        "freeze": freeze, "harness": harness.value, "harness_version": tool_version(episode_runner.harness_executable(harness)),
        "kast_version": build.version, "kast_main_commit": build.main_commit, "kast_build_commit": build.build_commit,
        "model": parameters["model"], "thinking": parameters["thinking"]})
    # A stopped driver can leave a private credential copy behind.
    for stale in state.area("episodes").glob("*.pi-*"):
        shutil.rmtree(stale)
    for episode in order(document, chosen):
        record = state.record(chosen, episode)
        if not needs_run(record):
            continue
        if not (state.area("warm") / f"{episode.task['id']}.json").is_file():
            raise TaskError("NOT_WARM", f"{episode.task['id']} has no warm receipt; run pilot.py warm first")
        if record.exists():
            set_aside(state, record)
        workspace = state.area("episodes") / episode.name
        kast = shutil.which("kast")
        if workspace.exists() and kast is not None:
            subprocess.run([kast, "stop", "--workspace", str(workspace)], capture_output=True)
        shutil.rmtree(workspace, ignore_errors=True)
        episode_runner.prepare(str(state.area("bases") / str(episode.task["id"])), str(episode.task["base_commit"]), workspace)
        result = episode_runner.episode(argparse.Namespace(
            task_file=HERE / "tasks.json", protocol=HERE / "protocol.json", task=episode.task["id"], arm=episode.arm.value,
            harness=harness.value, model=parameters["model"], thinking=parameters["thinking"], workspace=workspace, record=record,
            path=paths[episode.arm], java_home=java_home(str(episode.task["java_version"])), gradle_home=home,
            kast_skill=arguments.kast_skill, pi_credential=arguments.pi_credential))
        shutil.rmtree(workspace, ignore_errors=True)
        print(json.dumps({"episode": episode.name, "end": result["end"], "void": result["void"]}), flush=True)
        if needs_run(record) or End(str(result["end"])) is End.HARNESS_ERROR:
            raise TaskError("HARNESS_STOPPED", f"{episode.name}: read {record / 'events.jsonl'} and {record / 'harness-stderr.log'}, "
                                               "correct the cause, and start the same command again")


def grade(arguments: argparse.Namespace, document: Mapping[str, object], state: State) -> None:
    require_frozen()
    home, chosen = gradle_home(state, document), Set(arguments.set)
    for episode in order(document, chosen):
        record = state.record(chosen, episode)
        if needs_run(record) or (record / "grade.json").is_file():
            continue
        checkout = state.area("grade") / episode.name
        shutil.rmtree(checkout, ignore_errors=True)
        episode_runner.prepare(str(state.area("bases") / str(episode.task["id"])), str(episode.task["base_commit"]), checkout)
        account = record / episode_runner.ACCOUNT_FILE
        env = site_oracle.build_environment(java_home(str(episode.task["java_version"])), home)
        result = grader.grade(episode.task, checkout, decode((record / "patch.diff").read_bytes()),
                              account.read_text(encoding="utf-8", errors="replace") if account.is_file() else None, env)
        (record / "grade.json").write_text(json.dumps(result, indent=1, sort_keys=True) + "\n", encoding="utf-8")
        shutil.rmtree(checkout)
        print(json.dumps({"grade": episode.name, "patch_state": result["patch_state"], "still_bound": result["still_bound"]}), flush=True)


def report(arguments: argparse.Namespace, document: Mapping[str, object], state: State) -> None:
    require_frozen()
    chosen = Set(arguments.set)
    results = arguments.results / chosen.value
    episodes = order(document, chosen)
    absent = [episode.name for episode in episodes if not (state.record(chosen, episode) / "grade.json").is_file()]
    if absent:
        raise TaskError("INCOMPLETE_SET", f"{len(absent)} of {len(episodes)} episodes have no grade: {', '.join(absent)}")
    for episode in episodes:
        target = results / episode.name
        target.mkdir(parents=True, exist_ok=True)
        for name in PUBLISHED:
            if (state.record(chosen, episode) / name).is_file():
                shutil.copyfile(state.record(chosen, episode) / name, target / name)
    aside = sorted(path.name for path in state.area("interrupted").iterdir())
    shutil.copyfile(state.area("records", chosen.value) / "run.json", arguments.results / f"{chosen.value}-run.json")
    (arguments.results / f"{chosen.value}-interrupted.json").write_text(json.dumps(aside, indent=1) + "\n", encoding="utf-8")
    match chosen:
        case Set.DEVELOPMENT:
            print(json.dumps({"copied": len(episodes), "analysed": False}))
        case Set.PILOT:
            text = json.dumps(analysis.report(results), indent=1, sort_keys=True) + "\n"
            (arguments.results / "results.json").write_text(text, encoding="utf-8")
            print(text, end="")


def freeze() -> None:
    (HERE / "frozen.json").write_text(json.dumps({"schema": "kast.eval.site-migration.freeze.v1",
                                                  "files": digests([*FROZEN, *SHARED])}, indent=1, sort_keys=True) + "\n", encoding="utf-8")


def require_file(argument: Path | None, variable: str, flag: str) -> Path:
    value = argument or (Path(os.environ[variable]) if os.environ.get(variable) else None)
    if value is None:
        raise TaskError("MISSING_ENV", f"set {variable} or pass {flag}")
    if not value.is_file():
        raise TaskError("MISSING_FILE", f"{flag}: {value} is not a file")
    return value.resolve()


def open_state(argument: Path | None) -> State:
    value = argument or (Path(os.environ["SITE_MIGRATION_STATE"]) if os.environ.get("SITE_MIGRATION_STATE") else None)
    if value is None:
        raise TaskError("MISSING_ENV", "set SITE_MIGRATION_STATE or pass --state with a directory outside every repository")
    root = value.resolve()
    # An agent sees its working directory. The source arm must read nothing about Kast there.
    if "kast" in str(root).lower():
        raise TaskError("STATE_NAMES_KAST", f"{root} holds the word kast, which an arm source episode would read")
    episode_runner.require_no_instructions_above(root / "episodes" / "one")
    root.mkdir(parents=True, exist_ok=True)
    return State(root)


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("warm", "run", "grade", "report"):
        sub = commands.add_parser(name)
        sub.add_argument("--state", type=Path, help="Or SITE_MIGRATION_STATE.")
        if name == "warm":
            sub.add_argument("--repositories", default="https://github.com/{repository}")
        else:
            sub.add_argument("--set", required=True, choices=[chosen.value for chosen in Set])
        if name == "run":
            sub.add_argument("--kast-skill", type=Path, help="The installed Kast SKILL.md. Or KAST_SKILL_FILE.")
            sub.add_argument("--pi-credential", type=Path, help="Pi's auth.json. Or PI_AUTH_FILE.")
        if name == "report":
            sub.add_argument("--results", type=Path, default=HERE / "records")
    commands.add_parser("freeze", help="Write frozen.json. Only a freeze commit uses it.")
    arguments = parser.parse_args(argv)
    if arguments.command == "freeze":
        freeze()
        return
    document = json.loads((HERE / "tasks.json").read_text(encoding="utf-8"))
    protocol = json.loads((HERE / "protocol.json").read_text(encoding="utf-8"))
    state = open_state(arguments.state)
    require_one_freeze(state)
    if arguments.command == "warm":
        warm(arguments, document, state)
    elif arguments.command == "run":
        arguments.kast_skill = require_file(arguments.kast_skill, "KAST_SKILL_FILE", "--kast-skill")
        arguments.pi_credential = require_file(arguments.pi_credential, "PI_AUTH_FILE", "--pi-credential")
        with episode_runner.interruptible():
            run(arguments, document, state, protocol)
    elif arguments.command == "grade":
        grade(arguments, document, state)
    elif arguments.command == "report":
        report(arguments, document, state)


if __name__ == "__main__":
    main(sys.argv[1:])
