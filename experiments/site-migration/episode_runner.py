"""Prepare and run one episode of the site-migration study, and read its trace.

The harness is a parameter. `claude-code` runs the Claude Code command-line agent in print mode. `pi` runs the Pi
coding agent as the natural-task runner does. Both receive the same rendered prompt, the same checkout and the
same limits. The runner names no machine: tools come from the `--path` value, directories come from arguments,
and a missing value stops the command with a named error.

Usage:
  python episode_runner.py prepare --task-file tasks.json --task ID --source GIT_URL_OR_DIR --workspace DIR
  python episode_runner.py prompt --task-file tasks.json --task ID --arm source|kast [--kast-skill SKILL.md]
  python episode_runner.py episode --task-file tasks.json --protocol protocol.json --task ID --arm source|kast \\
      --harness claude-code|pi --model MODEL --workspace DIR --record DIR --path PATH --java-home DIR \\
      [--gradle-home DIR] [--kast-skill SKILL.md] [--thinking LEVEL]
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

from site_oracle import Declaration, TaskError, load_task

SCHEMA = "kast.eval.site-migration.episode.v1"
ACCOUNT_FILE = "site-account.json"
HERE = Path(__file__).resolve().parent
SHELL_STARTUP = frozenset({"BASH_ENV", "ENV"})
_KAST_WORD = re.compile(r"(?<![\w.-])kast(?![\w-])", re.IGNORECASE)
TOOLS = ("Bash", "Read", "Edit", "Write", "Grep", "Glob")


class Arm(Enum):
    SOURCE = "source"  # Arm A: ordinary source tools only.
    KAST = "kast"  # Arm B: Kast on the path, its skill text, and the instruction to account for each site.


class Harness(Enum):
    CLAUDE_CODE = "claude-code"
    PI = "pi"


class End(Enum):
    COMPLETED = "COMPLETED"
    TIME_LIMIT = "TIME_LIMIT"
    TOKEN_LIMIT = "TOKEN_LIMIT"
    HARNESS_ERROR = "HARNESS_ERROR"


@dataclass(frozen=True)
class Usage:
    """The tokens of one model response, as its receipt gives them."""

    input: int
    output: int
    cache_read: int
    cache_write: int

    @property
    def total(self) -> int:
        return self.input + self.output + self.cache_read + self.cache_write


@dataclass(frozen=True)
class Step:
    """What one trace line adds: at most one usage receipt, and the inputs of its tool calls."""

    usage: Usage | None
    tool_inputs: tuple[str, ...]


def read_step(harness: Harness, line: str) -> Step:
    """Read one line of a harness trace. A line that is not a model response adds nothing."""
    try:
        event = json.loads(line)
    except json.JSONDecodeError:
        return Step(None, ())
    if not isinstance(event, dict):
        return Step(None, ())
    match harness:
        case Harness.CLAUDE_CODE:
            if event.get("type") != "assistant":
                return Step(None, ())
            message = event.get("message") or {}
            raw = message.get("usage") or {}
            usage = Usage(int(raw.get("input_tokens", 0)), int(raw.get("output_tokens", 0)),
                          int(raw.get("cache_read_input_tokens", 0)), int(raw.get("cache_creation_input_tokens", 0)))
            calls = tuple(json.dumps(part.get("input", {})) for part in message.get("content") or []
                          if isinstance(part, dict) and part.get("type") == "tool_use")
            return Step(usage if raw else None, calls)
        case Harness.PI:
            message = event.get("message") or {}
            if event.get("type") != "message_end" or message.get("role") != "assistant":
                return Step(None, ())
            raw = message.get("usage")
            usage = None if raw is None else Usage(int(raw.get("input", 0)), int(raw.get("output", 0)),
                                                  int(raw.get("cacheRead", 0)), int(raw.get("cacheWrite", 0)))
            calls = tuple(json.dumps(part.get("arguments", {})) for part in message.get("content") or []
                          if isinstance(part, dict) and part.get("type") == "toolCall")
            return Step(usage, calls)


def summarize_trace(harness: Harness, trace: str) -> dict[str, object]:
    """Token totals and tool calls of a whole trace. Claude Code repeats a response's usage on each of its parts,
    so a receipt counts once per message id there; Pi gives one receipt per response."""
    usages: list[Usage] = []
    tool_calls = kast_calls = 0
    seen: set[str] = set()
    for line in trace.splitlines():
        step = read_step(harness, line)
        tool_calls += len(step.tool_inputs)
        kast_calls += sum(1 for text in step.tool_inputs if _KAST_WORD.search(text))
        if step.usage is None:
            continue
        match harness:
            case Harness.CLAUDE_CODE:
                identity = str((json.loads(line).get("message") or {}).get("id"))
                if identity in seen:
                    continue
                seen.add(identity)
            case Harness.PI:
                pass
        usages.append(step.usage)
    return {
        "responses": len(usages),
        "input_tokens": sum(usage.input for usage in usages),
        "output_tokens": sum(usage.output for usage in usages),
        "cache_read_tokens": sum(usage.cache_read for usage in usages),
        "cache_write_tokens": sum(usage.cache_write for usage in usages),
        "total_tokens": sum(usage.total for usage in usages),
        "tool_calls": tool_calls,
        "kast_tool_calls": kast_calls,
    }


def void_reason(arm: Arm, summary: Mapping[str, object], end: End) -> str | None:
    """Why an episode cannot enter the analysis, or None. A source-arm trace must hold no Kast call."""
    match end:
        case End.HARNESS_ERROR:
            return "HARNESS_ERROR"
        case End.COMPLETED | End.TIME_LIMIT | End.TOKEN_LIMIT:
            pass
    match arm:
        case Arm.SOURCE:
            return "KAST_IN_SOURCE_ARM" if int(str(summary["kast_tool_calls"])) > 0 else None
        case Arm.KAST:
            return None


def render_prompt(task: Mapping[str, object], arm: Arm, limits: Mapping[str, object], kast_skill: str | None) -> str:
    """The whole instruction of one arm. The source arm's text holds nothing about Kast."""
    declaration = Declaration.decode(task["declaration"])
    values = {
        "repository": str(task["repository"]),
        "change": str(task["change"]),
        "name": declaration.name,
        "file": declaration.file,
        "line": str(declaration.line),
        "header": declaration.header.strip(),
        "compile_command": "./gradlew --offline " + " ".join(list(task["compile_tasks"])),
        "minutes": str(int(str(limits["time_seconds"])) // 60),
        "account_file": ACCOUNT_FILE,
    }

    def fill(name: str) -> str:
        text = (HERE / "prompts" / name).read_text(encoding="utf-8")
        for key, value in values.items():
            text = text.replace("{" + key + "}", value)
        return text

    match arm:
        case Arm.SOURCE:
            return fill("task.md")
        case Arm.KAST:
            if kast_skill is None:
                raise TaskError("MISSING_KAST_SKILL", "the kast arm needs --kast-skill with the installed build's SKILL.md")
            return fill("task.md") + "\n" + fill("arm-kast.md") + "\n" + kast_skill


def check_path(arm: Arm, path: str) -> str | None:
    """The Kast executable that `path` resolves, after the arm's rule: none for source, one for kast."""
    kast = shutil.which("kast", path=path)
    match arm:
        case Arm.SOURCE:
            if kast is not None:
                raise TaskError("KAST_ON_SOURCE_PATH", f"--path resolves {kast}; the source arm must not see Kast")
            return None
        case Arm.KAST:
            if kast is None:
                raise TaskError("MISSING_KAST", "--path resolves no kast; add the directory of the Kast executable")
            return kast


def require_tool(name: str, path: str) -> str:
    found = shutil.which(name, path=path)
    if found is None:
        raise TaskError("MISSING_TOOL", f"{name} is not on --path")
    return found


def harness_command(harness: Harness, executable: str, model: str, prompt: str, thinking: str | None) -> list[str]:
    match harness:
        case Harness.CLAUDE_CODE:
            command = [executable, "--print", "--model", model, "--output-format", "stream-json", "--verbose",
                       "--tools", ",".join(TOOLS), "--strict-mcp-config", "--disable-slash-commands",
                       "--setting-sources", "", "--dangerously-skip-permissions", "--no-session-persistence"]
            if thinking is not None:
                command += ["--effort", thinking]
            return command + [prompt]
        case Harness.PI:
            command = [executable, "--print", "--mode", "json", "--model", model]
            if thinking is not None:
                command += ["--thinking", thinking]
            return command + [prompt]


def harness_executable(harness: Harness) -> str:
    match harness:
        case Harness.CLAUDE_CODE:
            return "claude"
        case Harness.PI:
            return "pi"


def run_bounded(command: Sequence[str], cwd: Path, env: Mapping[str, str], trace: Path, stderr: Path,
                harness: Harness, time_seconds: int, token_limit: int) -> tuple[End, int | None]:
    """Run the harness, write its trace, and stop it at the time limit or the token limit."""
    started = time.monotonic()
    total = 0
    seen: set[str] = set()
    with trace.open("w", encoding="utf-8") as out, stderr.open("w", encoding="utf-8") as err:
        process = subprocess.Popen(list(command), cwd=cwd, env=dict(env), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                   stderr=err, text=True, start_new_session=True)
        # A timer ends the harness process group at the time limit, also when no line arrives.
        def stop() -> None:
            try:
                os.killpg(process.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass

        watchdog = threading.Timer(time_seconds, stop)
        watchdog.start()
        end = End.COMPLETED
        assert process.stdout is not None
        try:
            for line in process.stdout:
                out.write(line)
                out.flush()
                step = read_step(harness, line)
                if step.usage is not None:
                    identity = line if harness is Harness.PI else str((json.loads(line).get("message") or {}).get("id"))
                    if identity not in seen:
                        seen.add(identity)
                        total += step.usage.total
                if total > token_limit:
                    end = End.TOKEN_LIMIT
                    os.killpg(process.pid, signal.SIGTERM)
                    break
            status = process.wait()
        finally:
            watchdog.cancel()
            process.stdout.close()
    if end is End.COMPLETED and time.monotonic() - started >= time_seconds:
        return End.TIME_LIMIT, status
    if end is End.COMPLETED and status != 0:
        return End.HARNESS_ERROR, status
    return end, status


def git(cwd: Path, *arguments: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(["git", *arguments], cwd=cwd, capture_output=True, text=True)


def prepare(source: str, base: str, workspace: Path) -> None:
    """Check out the base commit alone, with no remote, so that the real change is not on disk."""
    if workspace.exists() and any(workspace.iterdir()):
        raise TaskError("WORKSPACE_NOT_EMPTY", f"{workspace} must be absent or empty")
    workspace.mkdir(parents=True, exist_ok=True)
    for arguments in (("init", "-q"), ("fetch", "-q", "--depth", "1", source, base), ("checkout", "-q", "--detach", "FETCH_HEAD")):
        done = git(workspace, *arguments)
        if done.returncode != 0:
            raise TaskError("PREPARE_FAILED", f"git {' '.join(arguments)}: {done.stderr.strip()}")
    head = git(workspace, "rev-parse", "HEAD").stdout.strip()
    if head != base:
        raise TaskError("PREPARE_FAILED", f"the workspace is at {head}, not {base}")
    git(workspace, "update-ref", "-d", "FETCH_HEAD")


def participant_patch(workspace: Path, base: str) -> str:
    """Every change of the working tree against the base commit, new files included, without the account file."""
    git(workspace, "add", "-A", "-N")
    return git(workspace, "diff", "--binary", base, "--", ".", f":(exclude){ACCOUNT_FILE}", ":(exclude).gradle").stdout


def episode(arguments: argparse.Namespace) -> dict[str, object]:
    task = load_task(arguments.task_file, arguments.task)
    protocol = json.loads(arguments.protocol.read_text(encoding="utf-8"))
    limits = protocol["limits"]
    arm, harness = Arm(arguments.arm), Harness(arguments.harness)
    workspace, record = arguments.workspace.resolve(), arguments.record.resolve()
    kast = check_path(arm, arguments.path)
    executable = require_tool(harness_executable(harness), arguments.path)
    if not (arguments.java_home / "bin" / "java").is_file():
        raise TaskError("MISSING_JAVA_HOME", f"{arguments.java_home} has no bin/java")
    base = str(task["base_commit"])
    head = git(workspace, "rev-parse", "HEAD").stdout.strip()
    if head != base or git(workspace, "status", "--porcelain").stdout.strip():
        raise TaskError("WORKSPACE_NOT_AT_BASE", f"{workspace} must be a clean checkout of {base}; run prepare")
    record.mkdir(parents=True, exist_ok=True)
    # Gradle and Kast both read the JDK of the build from this untracked file. Each arm gets it.
    (workspace / ".gradle").mkdir(exist_ok=True)
    (workspace / ".gradle" / "config.properties").write_text(f"java.home={arguments.java_home}\n", encoding="utf-8")
    skill = arguments.kast_skill.read_text(encoding="utf-8") if arguments.kast_skill else None
    prompt = render_prompt(task, arm, limits, skill)
    (record / "prompt.md").write_text(prompt, encoding="utf-8")
    # A shell startup file can put other tools and another JDK in front of --path, so neither variable passes.
    env = {key: value for key, value in os.environ.items() if not key.startswith("KAST_") and key not in SHELL_STARTUP}
    env.update(PATH=arguments.path, JAVA_HOME=str(arguments.java_home))
    if arguments.gradle_home is not None:
        env["GRADLE_USER_HOME"] = str(arguments.gradle_home)
    phases: dict[str, object] = {}
    if kast is not None:
        mark = time.monotonic()
        warm = subprocess.run([kast, "workspace", "wait", "--workspace", str(workspace), "--wait",
                               str(int(limits["kast_ready_seconds"]) * 1000)], capture_output=True, text=True, env=env)
        phases["kast_ready_seconds"] = round(time.monotonic() - mark, 1)
        phases["kast_ready_exit"] = warm.returncode
        (record / "kast-ready.txt").write_text(warm.stdout + "\n--- stderr ---\n" + warm.stderr, encoding="utf-8")
        version = subprocess.run([kast, "--version"], capture_output=True, text=True, env=env)
        phases["kast_version"] = version.stdout.strip()
    command = harness_command(harness, executable, arguments.model, prompt, arguments.thinking)
    mark = time.monotonic()
    try:
        end, status = run_bounded(command, workspace, env, record / "events.jsonl", record / "harness-stderr.log", harness,
                                  int(limits["time_seconds"]), int(limits["total_tokens"]))
    finally:
        if kast is not None:
            subprocess.run([kast, "stop", "--workspace", str(workspace)], capture_output=True, env=env)
    phases["participant_seconds"] = round(time.monotonic() - mark, 1)
    account = workspace / ACCOUNT_FILE
    if account.is_file():
        shutil.copyfile(account, record / ACCOUNT_FILE)
    (record / "patch.diff").write_text(participant_patch(workspace, base), encoding="utf-8")
    trace = (record / "events.jsonl").read_bytes()
    summary = summarize_trace(harness, trace.decode("utf-8"))
    version = subprocess.run([executable, "--version"], capture_output=True, text=True, env=env)
    result: dict[str, object] = {
        "schema": SCHEMA, "task": task["id"], "arm": arm.value, "harness": harness.value,
        "harness_version": version.stdout.strip(), "model": arguments.model, "thinking": arguments.thinking,
        "end": end.value, "harness_exit": status, "phases": phases, "trace": summary,
        "trace_sha256": hashlib.sha256(trace).hexdigest(),
        "account_written": account.is_file(), "void": void_reason(arm, summary, end),
    }
    (record / "episode.json").write_text(json.dumps(result, indent=1, sort_keys=True) + "\n", encoding="utf-8")
    return result


def command_prepare(arguments: argparse.Namespace) -> None:
    task = load_task(arguments.task_file, arguments.task)
    prepare(arguments.source, str(task["base_commit"]), arguments.workspace.resolve())
    print(json.dumps({"task": task["id"], "workspace": str(arguments.workspace.resolve()), "base": task["base_commit"]}))


def command_prompt(arguments: argparse.Namespace) -> None:
    task = load_task(arguments.task_file, arguments.task)
    protocol = json.loads(arguments.protocol.read_text(encoding="utf-8"))
    skill = arguments.kast_skill.read_text(encoding="utf-8") if arguments.kast_skill else None
    print(render_prompt(task, Arm(arguments.arm), protocol["limits"], skill))


def command_episode(arguments: argparse.Namespace) -> None:
    print(json.dumps(episode(arguments), sort_keys=True))


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)

    def common(sub: argparse.ArgumentParser) -> None:
        sub.add_argument("--task-file", type=Path, default=HERE / "tasks.json")
        sub.add_argument("--task", required=True)

    prepare_parser = commands.add_parser("prepare")
    common(prepare_parser)
    prepare_parser.add_argument("--source", required=True)
    prepare_parser.add_argument("--workspace", type=Path, required=True)
    prepare_parser.set_defaults(run=command_prepare)

    prompt_parser = commands.add_parser("prompt")
    common(prompt_parser)
    prompt_parser.add_argument("--protocol", type=Path, default=HERE / "protocol.json")
    prompt_parser.add_argument("--arm", required=True, choices=[arm.value for arm in Arm])
    prompt_parser.add_argument("--kast-skill", type=Path)
    prompt_parser.set_defaults(run=command_prompt)

    episode_parser = commands.add_parser("episode")
    common(episode_parser)
    episode_parser.add_argument("--protocol", type=Path, default=HERE / "protocol.json")
    episode_parser.add_argument("--arm", required=True, choices=[arm.value for arm in Arm])
    episode_parser.add_argument("--harness", required=True, choices=[harness.value for harness in Harness])
    episode_parser.add_argument("--model", required=True)
    episode_parser.add_argument("--thinking")
    episode_parser.add_argument("--workspace", type=Path, required=True)
    episode_parser.add_argument("--record", type=Path, required=True)
    episode_parser.add_argument("--path", required=True)
    episode_parser.add_argument("--java-home", type=Path, required=True)
    episode_parser.add_argument("--gradle-home", type=Path)
    episode_parser.add_argument("--kast-skill", type=Path)
    episode_parser.set_defaults(run=command_episode)

    arguments = parser.parse_args(argv)
    arguments.run(arguments)


if __name__ == "__main__":
    main(sys.argv[1:])
