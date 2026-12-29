"""Prepare a review and serve an external agent one private Linux shell per episode.

The shell reads Bash from standard input. Only its public inputs, scratch files and output
directory are mounted. The grader, other episodes, network, credentials and Kast installation
stay outside. Only the optional Kast arm can submit read-only navigation commands.
"""

import argparse
import csv
import hashlib
import json
import shlex
import shutil
import subprocess
import sys
import time
from dataclasses import dataclass
from pathlib import Path

import name_frequency as nf
import optional_cli
import overload_migration as migration
import package_review as reviews
from output_comparison import installed


@dataclass(frozen=True)
class Work:
    commands: int
    output_bytes: int
    session_ms: int
    query_ms: int

    @property
    def total_ms(self) -> int:
        return self.session_ms + self.query_ms


def work(episode: Path, expected_queries: int) -> Work:
    """Charge from opening the task through submission, plus serial report generation."""
    return _measure(episode, expected_queries, None)[0]


def timed_work(episode: Path, expected_queries: int, *, now_ns: int | None = None) -> tuple[Work, bool]:
    """Cap the participant clock at 25 minutes. Report generation is always charged in full."""
    return _measure(episode, expected_queries, time.monotonic_ns() if now_ns is None else now_ns)


def outside_read(episode: Path, now_ns: int) -> int:
    """Retain a documented task read before dispatch. Never count an unopened fixture as a failure."""
    row = json.loads((episode / "outside-read.json").read_text())
    sync = row["clock_sync_mono_ns"]
    start = sync - (row["clock_sync_wall_ns"] - row["task_access_utc_ns"])
    if ((row["case"], row["arm"]) != (episode.parent.name, episode.name)
            or not row["reason"].strip() or not 0 < start <= sync <= now_ns):
        raise ValueError("Invalid task access record")
    return start


def _measure(episode: Path, expected_queries: int, now_ns: int | None) -> tuple[Work, bool]:
    with (episode / "commands.tsv").open() as stream:
        steps = list(csv.DictReader(stream, delimiter="\t"))
    queries = []
    if (episode / "queries.tsv").exists():
        with (episode / "queries.tsv").open() as stream:
            queries = list(csv.DictReader(stream, delimiter="\t"))
    if [q["label"] for q in queries] != [f"F{i+1:02}" for i in range(expected_queries)]:
        raise ValueError("Missing or unexpected reports")
    stamp = episode / "submitted"
    end = int(stamp.read_text()) if stamp.exists() else now_ns
    if end is None or (steps and end < max(int(s["end_ns"]) for s in steps)):
        raise ValueError("Invalid session clock")
    if (episode / "outside-read.json").is_file() and now_ns is not None:
        start = outside_read(episode, now_ns)
        if (steps and start > int(steps[0]["start_ns"])) or (not steps and stamp.exists()):
            raise ValueError("Inconsistent task access record")
    elif steps:
        start = int(steps[0]["start_ns"])
    else:
        raise ValueError("No recorded task access")
    duration = end - start
    timeout = now_ns is not None and duration > 1500 * 10**9
    if not stamp.exists() and not timeout:
        raise ValueError("Review has not finished")
    elapsed = 1_500_000 if timeout else duration // 1_000_000
    return Work(len(steps), sum(int(s["output_bytes"]) for s in steps), elapsed,
                sum(int(q["milliseconds"]) for q in queries)), timeout


def sandbox(episode: Path, navigation: tuple[str, ...] = ()) -> list[str]:
    module = (episode / "module").read_text()
    rg = shutil.which("rg")
    if not rg:
        raise SystemExit("Install ripgrep")
    args = [
        "bwrap", "--unshare-all", "--die-with-parent", "--new-session", "--clearenv",
        "--setenv", "PATH", "/opt/bin:/usr/bin:/bin", "--setenv", "LANG", "C.UTF-8",
        "--setenv", "HOME", "/tmp", "--dev", "/dev", "--proc", "/proc",
    ]
    for path in ("/usr/bin", "/usr/lib", "/usr/lib64", "/usr/share", "/etc/alternatives"):
        if Path(path).exists():
            args += ["--ro-bind", path, path]
    for link in ("bin", "lib", "lib64"):
        args += ["--symlink", f"usr/{link}", f"/{link}"]
    args += ["--ro-bind", rg, "/opt/bin/rg", "--bind", str(episode / "tmp"), "/tmp",
             "--bind", str(episode / "work"), "/work",
             "--ro-bind", str((episode / "source").resolve(strict=True)), f"/work/{module}/src"]
    if (episode / "edits").is_dir():
        args += ["--bind", str(episode / "edits"), f"/work/{module}/src/test/java"]
    if (episode / "libraries").is_dir():
        args += ["--ro-bind", str((episode / "libraries").resolve(strict=True)), "/opt/kotlin"]
    if (episode / "libraries").is_dir() or (episode / "system-jdk").is_dir():
        # Debian links the JDK's security providers file outside /usr/lib.
        for policy in Path("/etc").glob("java-*-openjdk/security/java.security"):
            args += ["--ro-bind", str(policy), str(policy)]
    for name in ("changes.tsv", "task.txt", "tests.tsv", "files.tsv", "evidence"):
        if (episode / name).exists():
            args += ["--ro-bind", str(episode / name), f"/work/{name}"]
    return [*args, *navigation, "--chdir", "/work", "/bin/bash", "--noprofile", "--norc"]


def isolate(episode: Path, source: Path, module: str, *, writable_tests: bool = False) -> None:
    (episode / "module").write_text(module)
    (episode / "source").symlink_to(source.resolve(strict=True), target_is_directory=True)
    (episode / "tmp").mkdir()
    (episode / "work").mkdir()
    if writable_tests:
        shutil.copytree(source / "test/java", episode / "edits")
    subprocess.run(sandbox(episode), input=f"git init --quiet && git add -f -- {shlex.quote(module)}/src\n",
                   text=True, check=True)


def capture(case: nf.Case | migration.Batch, checkout: Path, episode: Path, scope: str) -> None:
    commands = [(label, ["kast", "uses", "--name", t.name, "--file", t.file, "--line", str(t.line),
                         "--relation-in", scope, "--json"]) for label, t in case.labelled]
    reports(commands, checkout, episode)


def reports(commands: list[tuple[str, list[str]]], checkout: Path, episode: Path) -> None:
    """Save each reply verbatim, preserving incomplete answers and their exit status."""
    evidence = episode / "evidence"
    evidence.mkdir()
    with (episode / "queries.tsv").open("x", newline="") as stream:
        log = csv.writer(stream, delimiter="\t", lineterminator="\n")
        log.writerow(("label", "exit", "state", "milliseconds", "bytes", "sha256"))
        for label, command in commands:
            start = time.monotonic_ns()
            result = subprocess.run(command, cwd=checkout, capture_output=True, timeout=600)
            ms = (time.monotonic_ns() - start) // 1_000_000
            if result.returncode not in (0, 10):
                raise ValueError(f"Kast rejected {label}, exit {result.returncode}: {result.stdout[:300]!r}")
            data = json.loads(result.stdout)
            state = data["completeness"]["state"]
            if (state == "COMPLETE") != (result.returncode == 0):
                raise ValueError(f"Inconsistent completeness for {label}")
            (evidence / f"{label}.json").write_bytes(result.stdout)
            log.writerow((label, result.returncode, state, ms, len(result.stdout), hashlib.sha256(result.stdout).hexdigest()))


def prepare(run: Path, case_id: str, arm: nf.Arm, model: str) -> Path:
    main, version = installed("kast")
    project = case_id.split("-", 1)[0]
    checkout = reviews.checkout(project)
    case = {c.name: c for c in reviews.cases_for(project)}[case_id]
    module = reviews.workspace(case).path
    episode = run / case.name / arm.value
    episode.mkdir(parents=True, mode=0o700)
    (episode / "task.txt").write_text(reviews.instructions(case, arm))
    (episode / "changes.tsv").write_text(reviews.declarations(case))
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=checkout, text=True).strip()
    with (episode / "session.tsv").open("x", newline="") as out:
        log = csv.writer(out, delimiter="\t", lineterminator="\n")
        log.writerow(("case", "arm", "model", "main", "kast", "revision"))
        log.writerow((case.name, arm.value, model, main, version, revision))
    if arm is nf.Arm.KAST:
        capture(case, checkout, episode, module)
    isolate(episode, checkout / module / "src", module)
    return launcher(episode)


def launcher(episode: Path) -> Path:
    (episode / "commands.tsv").write_text("start_ns\tend_ns\texit\tinput_bytes\toutput_bytes\n")
    runner = episode / "shell"
    launch = shlex.join([sys.executable, str(Path(__file__).resolve()), "shell", str(episode)])
    runner.write_text(f'#!/bin/sh\nexec {launch} "$@"\n')
    runner.chmod(0o700)
    return runner


def shell(episode: Path, submit: bool) -> int:
    if (episode / "submitted").exists():
        raise ValueError("Session already submitted")
    patch = (episode / "edits").is_dir()
    if submit and patch:
        command = b"test -d src/test/java"
    elif submit:
        # Read from inside the sandbox. A participant can create symlinks and other non-regular files.
        command = b"test -f impact.txt && test ! -L impact.txt && cat -- impact.txt"
    else:
        command = sys.stdin.buffer.read()
    start = time.monotonic_ns()
    with optional_cli.navigation(episode) as mounts:
        result = subprocess.run(sandbox(episode, mounts), input=command, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=1500)
    end = time.monotonic_ns()
    if submit:
        if result.returncode:
            raise ValueError("Missing consumer tree or regular impact.txt")
        if not patch:
            with (episode / "impact.txt").open("xb") as answer:
                answer.write(result.stdout)
        with (episode / "submitted").open("x") as stamp:
            stamp.write(str(end))
        print("Submitted")
    else:
        with (episode / "commands.tsv").open("a") as out:
            out.write(f"{start}\t{end}\t{result.returncode}\t{len(command)}\t{len(result.stdout)}\n")
        sys.stdout.buffer.write(result.stdout)
    return result.returncode


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(required=True, dest="action")
    start = commands.add_parser("prepare")
    start.add_argument("--run", type=Path, required=True)
    start.add_argument("--case", required=True)
    start.add_argument("--arm", choices=[a.value for a in nf.Arm], required=True)
    start.add_argument("--model", required=True)
    participant = commands.add_parser("shell")
    participant.add_argument("episode", type=Path)
    participant.add_argument("--submit", action="store_true")
    args = parser.parse_args()
    if args.action == "shell":
        return shell(args.episode, args.submit)
    print(prepare(args.run.resolve(), args.case, nf.Arm(args.arm), args.model))
    return 0


if __name__ == "__main__":
    sys.exit(main())
