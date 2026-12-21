#!/usr/bin/env python3
"""Cooperative measurement interface. Run through a session-local symlink called look."""

import fcntl
import os
import signal
import subprocess
import sys
from contextlib import suppress
from pathlib import Path

import navigation_report
from agent_navigation import (
    DATA, OUTPUT_LIMIT, REVIEW_PASSES, SESSION_LIMIT, STAGES, TOKENIZED, Arm, Inspection, Packet, Workspace,
    inspection, plan, stage_packets,
)


def limited_output(code: int, output: bytes, spent: int) -> tuple[int, bytes]:
    available = min(OUTPUT_LIMIT, SESSION_LIMIT - spent)
    return (125, output[:available]) if len(output) > available else (code, output)


def command_label(request: Inspection, packet: Packet) -> str:
    """Keep only the target label for a direct scoped lookup. Never export a shell command."""
    for label, target in zip(packet.labels, packet.targets, strict=True):
        path, line, name = target.rsplit(":", 2)
        if request.argv == ("kast", "uses", "--name", name, "--file", path, "--line", line,
                            "--relation-in", "core/core"):
            return f"uses.{label}"
    return request.kind


def run_inspection(request: Inspection, checkout: Path, env: dict[str, str]) -> subprocess.CompletedProcess[bytes]:
    with subprocess.Popen(request.argv, cwd=checkout, env=env, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, start_new_session=True) as child:
        try:
            output, _ = child.communicate(timeout=180)
        except subprocess.TimeoutExpired as exc:
            # The launcher can have a child CLI holding the pipe. Stop this inspection's whole group.
            with suppress(ProcessLookupError):
                os.killpg(child.pid, signal.SIGKILL)
            output = (exc.output or b"") + b"\nInspection timed out. Output may be incomplete.\n"
            return subprocess.CompletedProcess(request.argv, 124, output)
        code = child.returncode
        return subprocess.CompletedProcess(request.argv, code if code >= 0 else 128 - code, output)


def host_settings(root: Path, workspace: Workspace) -> dict[str, str]:
    """Match warm-up paths exactly. The Host compares the literal JDK and Gradle settings."""
    settings = {}
    jdk = root / workspace.jdk
    if jdk.is_dir():
        home = str(jdk.resolve() if workspace == Workspace.KAST else jdk)
        settings.update(JAVA_HOME=home, KAST_GRADLE_JAVA_HOME=home)
    if workspace == Workspace.KAST:
        for key, name in (("GRADLE_USER_HOME", "gradle-home"), ("GRADLE_RO_DEP_CACHE", "gradle-cache")):
            path = root / name
            if path.is_dir():
                settings[key] = str(path.resolve())
    return settings


def main(session: Path, command: str) -> int:
    if session.name.startswith("refactor") and command in {"check", "submit"}:
        from agent_refactor_check import receive

        return receive(session, command)
    answer = session / "answer"
    if command == "submit":
        with answer.open("x") as dest:
            dest.write(sys.stdin.read())
        print("Received.")
        return 0
    if answer.exists():
        raise ValueError("Session already submitted")
    name, _, condition = session.name.rsplit("-", 2)
    if name.startswith("discover"):
        from agent_discovery import session_request

        request = session_request(session.parent.parent / "views", name, condition, command)
    else:
        request = inspection(command, Arm(condition))
    env = (dict(HOME=str(session / "home"), PATH="/usr/local/bin:/usr/bin:/bin", LANG="C.UTF-8", LC_ALL="C.UTF-8")
           if request.kind == "source" else os.environ.copy())
    workspace = Workspace.for_packet(name)
    checkout = session.parent.parent / workspace.directory
    if request.kind != "source":
        env.update(host_settings(checkout.parent, workspace))
    label = request.kind
    if request.kind == "uses" and workspace == Workspace.HTTP4K:
        choices = (plan(DATA / "review-packets.tsv") if name.startswith(REVIEW_PASSES)
                   else (p for stage in STAGES for p in stage_packets(stage)))
        for packet in choices:
            if packet.name == name.replace("clear", "review"):
                label = command_label(request, packet)
                break
    limited = name.startswith("budget")
    with (session / "events").open("a+") as log:
        if limited or condition in {"previous", "revised"}:
            # Serialize concurrent inspections for the byte allowance or the first-query measurement.
            fcntl.flock(log, fcntl.LOCK_EX)
        if limited:
            log.seek(0)
            spent = sum(int(row.split("\t")[2]) for row in log)
            if spent >= SESSION_LIMIT:
                print("0 bytes remaining. Submit your answer.", file=sys.stderr)
                return 125
        result = run_inspection(request, checkout, env)
        code, output = result.returncode, result.stdout
        if limited:
            code, output = limited_output(code, output, spent)
            if code == 125:
                print("Output truncated.", file=sys.stderr)
            print(f"{SESSION_LIMIT - spent - len(output)} bytes remaining.", file=sys.stderr)
        counts = navigation_report.o200k([output.decode("utf-8")]) if name.startswith(TOKENIZED) else []
        print(label, code, len(output), *counts, file=log, sep="\t")
    sys.stdout.buffer.write(output)
    return code


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("Usage: look 'command' or look submit < answers")
    try:
        sys.exit(main(Path(sys.argv[0]).absolute().parent, sys.argv[1]))
    except (FileExistsError, ValueError) as error:
        sys.exit(str(error))
