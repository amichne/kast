"""Apply edits only in a dedicated pinned clone. Serialize builds and preserve one result per diff."""

import fcntl
import os
import re
import subprocess
import sys
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path

import agent_refactor as edits
import agent_selection as trials
from agent_navigation import oracle
from agent_selection import REVISION, SOURCE


class Result(StrEnum):
    PASS = "PASS"
    COMPILE_ERROR = "COMPILE_ERROR"
    TEST_FAILURE = "TEST_FAILURE"
    UNAPPLIED = "UNAPPLIED"


@dataclass(frozen=True)
class Feedback:
    status: Result
    message: str


@contextmanager
def applied(checkout: Path, patch: str) -> Iterator[None]:
    def apply(*args: str) -> None:
        subprocess.run(["git", "apply", *args, "-"], cwd=checkout, input=patch.encode(), check=True)

    apply("--check")
    apply()
    try:
        yield
    finally:
        apply("--reverse")


def diagnostic(checkout: Path, log: str) -> str:
    """Return compiler messages, never tooling failures, environment paths or the oracle."""
    prefix = f"e: file://{checkout}/{SOURCE}/"
    issues = [line.removeprefix(prefix) for line in log.splitlines() if line.startswith(prefix)]
    if not issues or not re.search(r"^> Task :relation:contract:compile(?:Test)?Kotlin FAILED$", log, re.M):
        raise ValueError("Unclassified compiler failure. Inspect the build log before grading.")
    return "\n".join(issues[:8])[:2000]


def execute(root: Path, checkout: Path, folder: Path) -> Feedback:
    env = os.environ.copy()
    env["JAVA_HOME"] = str((root / "jdk25").resolve(strict=True))
    env.pop("KAST_TRIAL", None)
    for key, directory in [("GRADLE_USER_HOME", "gradle-home"), ("GRADLE_RO_DEP_CACHE", "gradle-cache")]:
        path = root / "builds" / directory
        if path.is_dir():
            env[key] = str(path.resolve())
    argv = ["./gradlew", "--offline", "--max-workers=1",
            "-Dorg.gradle.jvmargs=-Xmx1540m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dfile.encoding=UTF-8",
            ":relation:contract:test", "--rerun"]
    log = folder / "build.log"
    with log.open("xb") as handle:
        run = subprocess.run(argv, cwd=checkout, env=env, stdin=subprocess.DEVNULL, stdout=handle,
                             stderr=subprocess.STDOUT)
    output = log.read_text()
    if run.returncode and not re.search(r"^> Task :relation:contract:test FAILED$", output, re.M):
        return Feedback(Result.COMPILE_ERROR, diagnostic(checkout, output))
    if not re.search(r"^> Task :relation:contract:test( FAILED)?$", output, re.M):
        raise ValueError("No fresh test execution")
    control = trials.read_suite(checkout, root / "builds" / "baseline")
    tested = trials.read_suite(checkout, checkout / SOURCE.parent / "build/test-results/test")
    if (len(control.executions) != 540 or tested.executions != control.executions or control.failures
            or bool(tested.failures) != bool(run.returncode)):
        raise ValueError("Incomplete or inconsistent JUnit outcome")
    with (folder / "methods.tsv").open("x") as report:
        for case in sorted(tested.executions):
            print(*case, "fail" if case in tested.failures else "pass", sep="\t", file=report)
    if tested.failures:
        examples = [" ".join(case) for case in sorted(tested.failures)[:8]]
        return Feedback(Result.TEST_FAILURE, "\n".join(examples)[:2000])
    return Feedback(Result.PASS, "All 540 tests passed.")


def check(root: Path, candidate: edits.Change | edits.Rejected) -> Feedback:
    if isinstance(candidate, edits.Rejected):
        return Feedback(Result.UNAPPLIED, candidate.problem)
    checkout = (root / "compiler").resolve(strict=True)
    if checkout == (root / "kast-target").resolve(strict=True):
        raise ValueError("Use a separate compiler checkout")
    store = root / "builds"
    with (store / "lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        folder = store / candidate.digest
        saved = folder / "grade"
        patch = folder / "change.diff"
        if saved.is_file():
            if patch.read_text() != candidate.diff or (folder / "version").read_text().strip() != REVISION:
                raise ValueError("Stored build differs from proposed change")
            name, info = saved.read_text().split("\n", 1)
            return Feedback(Result(name), info)
        oracle._require_revision(checkout, REVISION)
        folder.mkdir()
        patch.write_text(candidate.diff)
        (folder / "version").write_text(REVISION + "\n")
        with applied(checkout, candidate.diff):
            result = execute(root, checkout, folder)
        oracle._require_revision(checkout, REVISION)
        saved.write_text(f"{result.status}\n{result.message}")
        return result


def receive(session: Path, command: str) -> int:
    packet = next(p for p in edits.study.plan(edits.TASKS) if p.name == session.name.split("-")[0])
    root = session.parent.parent
    answer = session / "answer"
    first = session / "candidate"
    feedback = session / "feedback"
    if answer.exists():
        raise ValueError("Session already submitted")
    if command == "submit":
        if not feedback.exists() or feedback.read_text().startswith("PASS\n"):
            raise ValueError("Use look check for the first candidate")
        with answer.open("x") as dest:
            dest.write(sys.stdin.read())
        print("Received.")
        return 0
    if command != "check" or not (session / "events").is_file():
        raise ValueError("Inspect the original source before checking a candidate")
    with first.open("x") as dest:
        dest.write(sys.stdin.read())
    (session / "initial-events").write_bytes((session / "events").read_bytes())
    result = check(root, edits.change(root / "kast-target", packet, first.read_text()))
    receipt = f"{result.status}\n{result.message}\n"
    if result.status == Result.PASS:
        with answer.open("x") as dest:
            dest.write(first.read_text())
        receipt += "Received. This passing check is final.\n"
    else:
        receipt += "Send one complete replacement via look submit against the original source.\n"
    feedback.write_text(receipt)
    print(receipt, end="")
    return 0
