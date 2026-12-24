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
import contextlib
import hashlib
import importlib.util
import json
import os
import re
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
from collections.abc import Iterator, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

from clean_git import encode, fetch, git
from site_oracle import Declaration, TaskError, load_task

SCHEMA = "kast.eval.site-migration.episode.v1"
ACCOUNT_FILE = "site-account.json"
HERE = Path(__file__).resolve().parent
INSTRUCTION_FILES = ("AGENTS.md", "AGENTS.MD", "CLAUDE.md", "CLAUDE.MD")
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
            # An assistant line carries the tool calls and only the usage of the response's start.
            # The response's whole usage is on its one message_delta line.
            if event.get("type") == "assistant":
                message = event.get("message") or {}
                calls = tuple(json.dumps(part.get("input", {})) for part in message.get("content") or []
                              if isinstance(part, dict) and part.get("type") == "tool_use")
                return Step(None, calls)
            inner = event.get("event") or {}
            if event.get("type") != "stream_event" or inner.get("type") != "message_delta" or not inner.get("usage"):
                return Step(None, ())
            raw = inner["usage"]
            return Step(Usage(int(raw.get("input_tokens", 0)), int(raw.get("output_tokens", 0)),
                              int(raw.get("cache_read_input_tokens", 0)), int(raw.get("cache_creation_input_tokens", 0))), ())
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
    """Token totals and tool calls of a whole trace. Each harness gives one usage receipt per response."""
    usages: list[Usage] = []
    tool_calls = kast_calls = 0
    for line in trace.splitlines():
        step = read_step(harness, line)
        tool_calls += len(step.tool_inputs)
        kast_calls += sum(1 for text in step.tool_inputs if _KAST_WORD.search(text))
        # A refused request gives a receipt with no tokens. It is not a response.
        if step.usage is not None and step.usage.total > 0:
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


def harness_command(harness: Harness, executable: str, model: str, prompt: str, thinking: str | None,
                    pi: PiDirectories | None = None) -> list[str]:
    match harness:
        case Harness.CLAUDE_CODE:
            command = [executable, "--print", "--model", model, "--output-format", "stream-json", "--verbose",
                       "--tools", ",".join(TOOLS), "--strict-mcp-config", "--disable-slash-commands",
                       "--setting-sources", "", "--dangerously-skip-permissions", "--no-session-persistence"]
            if thinking is not None:
                command += ["--effort", thinking]
            return command + [prompt]
        case Harness.PI:
            command = [executable]
            if pi is not None:
                command += ["--agent-dir", str(pi.agent), "--session-dir", str(pi.sessions)]
            command += ["--print", "--mode", "json", "--model", model]
            if thinking is not None:
                command += ["--thinking", thinking]
            return command + [prompt]


@dataclass(frozen=True)
class PiDirectories:
    """One episode's own Pi state. Pi reads no agent file, skill or session of the operator from these."""

    home: Path
    agent: Path
    sessions: Path
    bin: Path

    @property
    def credential(self) -> Path:
        return self.agent / "auth.json"


def project_credential(path: Path, time_seconds: int) -> str:
    """The natural-task runner's projection: the access token alone, valid past the time limit, and never the refresh
    token. A refresh inside an episode would end the operator's own sign-in."""
    spec = importlib.util.spec_from_file_location("natural_task_runner", HERE.parent / "natural-tasks" / "episode_runner.py")
    assert spec is not None and spec.loader is not None
    natural = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = natural
    spec.loader.exec_module(natural)
    try:
        return json.dumps(natural.project_credential(json.loads(path.read_text(encoding="utf-8")), time.time(), time_seconds))
    except (natural.RunnerError, json.JSONDecodeError) as error:
        raise TaskError("PI_CREDENTIAL_REFUSED", f"{path}: {error}") from error


def ends_in_error(harness: Harness, trace: str) -> bool:
    """Pi can exit 0 after its provider refuses a request, for example at a usage limit. Its last response says so."""
    match harness:
        case Harness.CLAUDE_CODE:
            return False
        case Harness.PI:
            reason = None
            for line in trace.splitlines():
                try:
                    event = json.loads(line)
                except json.JSONDecodeError:
                    continue
                if isinstance(event, dict) and event.get("type") == "message_end" and (event.get("message") or {}).get("role") == "assistant":
                    reason = event["message"].get("stopReason")
            return reason in ("error", "aborted")


def require_no_instructions_above(workspace: Path) -> None:
    """Pi and Claude Code read instruction files of each parent directory. One of them could tell an arm about Kast."""
    for parent in workspace.parents:
        for name in INSTRUCTION_FILES:
            if (parent / name).is_file():
                raise TaskError("INSTRUCTIONS_ABOVE_WORKSPACE", f"{parent / name} would enter each episode; use a directory outside it")


def pi_directories(parent: Path, label: str) -> PiDirectories:
    root = Path(tempfile.mkdtemp(prefix=f"{label}.pi-", dir=parent))
    found = PiDirectories(root / "home", root / "agent", root / "sessions", root / "bin")
    for directory in (found.home, found.agent, found.sessions, found.bin):
        directory.mkdir()
    return found


def pi_environment(base: Mapping[str, str], pi: PiDirectories, kast: str | None, real_home: str) -> dict[str, str]:
    """The participant's environment under Pi: an empty home, its own agent directory, and no variable of the operator.
    Kast is installed in the real home, so the kast arm calls it through a wrapper that restores that home."""
    path = base["PATH"]
    if kast is not None:
        wrapper = pi.bin / "kast"
        wrapper.write_text(f'#!/bin/sh\nHOME={shlex.quote(real_home)} exec {shlex.quote(kast)} "$@"\n', encoding="utf-8")
        wrapper.chmod(0o755)
        path = f"{pi.bin}{os.pathsep}{path}"
    env = {"HOME": str(pi.home), "PATH": path, "JAVA_HOME": base["JAVA_HOME"], "TERM": "dumb",
           "LANG": base.get("LANG", "C.UTF-8"), "PI_CODING_AGENT_DIR": str(pi.agent),
           "PI_CODING_AGENT_SESSION_DIR": str(pi.sessions)}
    # With an empty home Gradle would start a new cache and could not build offline.
    env["GRADLE_USER_HOME"] = base.get("GRADLE_USER_HOME") or str(Path(real_home) / ".gradle")
    return env


def harness_executable(harness: Harness) -> str:
    match harness:
        case Harness.CLAUDE_CODE:
            return "claude"
        case Harness.PI:
            return "pi"


STOP_GRACE_SECONDS = 10


@contextlib.contextmanager
def interruptible() -> Iterator[None]:
    """A termination or a closed terminal unwinds like Ctrl-C, so that the harness ends with its driver."""
    def interrupt(number: int, frame: object) -> None:
        raise KeyboardInterrupt

    before = {number: signal.signal(number, interrupt) for number in (signal.SIGTERM, signal.SIGHUP)}
    try:
        yield
    finally:
        for number, handler in before.items():
            signal.signal(number, handler)


def end_group(process: subprocess.Popen[str]) -> None:
    """End the harness and each process of its session: first ask, then kill. The driver's own signals do not reach them."""
    for number in (signal.SIGTERM, signal.SIGKILL):
        try:
            os.killpg(process.pid, number)
        except ProcessLookupError:
            break
        try:
            process.wait(STOP_GRACE_SECONDS)
        except subprocess.TimeoutExpired:
            continue
    process.wait()


def run_bounded(command: Sequence[str], cwd: Path, env: Mapping[str, str], trace: Path, stderr: Path,
                harness: Harness, time_seconds: int, token_limit: int) -> tuple[End, int | None]:
    """Run the harness, write its trace, and stop it at the time limit or the token limit."""
    started = time.monotonic()
    total = 0
    with trace.open("w", encoding="utf-8") as out, stderr.open("w", encoding="utf-8") as err:
        process = subprocess.Popen(list(command), cwd=cwd, env=dict(env), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                   stderr=err, text=True, encoding="utf-8", errors="replace", start_new_session=True)
        # A timer ends the harness process group at the time limit, also when no line arrives.
        watchdog = threading.Timer(time_seconds, end_group, (process,))
        watchdog.start()
        end = End.COMPLETED
        assert process.stdout is not None
        try:
            for line in process.stdout:
                out.write(line)
                out.flush()
                step = read_step(harness, line)
                if step.usage is not None:
                    total += step.usage.total
                if total > token_limit:
                    end = End.TOKEN_LIMIT
                    end_group(process)
                    break
            status = process.wait()
        except BaseException:
            # Ctrl-C and each error: no agent may outlive its driver.
            end_group(process)
            raise
        finally:
            watchdog.cancel()
            process.stdout.close()
    if end is End.COMPLETED and time.monotonic() - started >= time_seconds:
        return End.TIME_LIMIT, status
    if end is End.COMPLETED and status != 0:
        return End.HARNESS_ERROR, status
    return end, status


def prepare(source: str, base: str, workspace: Path) -> None:
    """Check out the base commit with its own history, no tag and no remote, so that the real change is not on disk.
    Some builds read the parent commits, so a one-commit checkout is not enough."""
    if workspace.exists() and any(workspace.iterdir()):
        raise TaskError("WORKSPACE_NOT_EMPTY", f"{workspace} must be absent or empty")
    workspace.mkdir(parents=True, exist_ok=True)
    for name, done in (("init", lambda: git(workspace, "init", "-q")),
                       ("fetch", lambda: fetch(workspace, "-q", "--no-tags", source, base)),
                       ("checkout", lambda: git(workspace, "checkout", "-q", "--detach", "FETCH_HEAD"))):
        result = done()
        if result.returncode != 0:
            raise TaskError("PREPARE_FAILED", f"git {name} of {base} from {source}: {result.stderr.strip()}")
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
    real_home, credential = os.environ.get("HOME", ""), ""
    require_no_instructions_above(workspace)
    match harness:
        case Harness.CLAUDE_CODE:
            pass
        case Harness.PI:
            if arguments.pi_credential is None or not arguments.pi_credential.is_file():
                raise TaskError("MISSING_PI_CREDENTIAL", "harness pi needs --pi-credential with Pi's auth.json file")
            if not real_home:
                raise TaskError("MISSING_ENV", "set HOME: Kast and Gradle keep their state there")
            credential = project_credential(arguments.pi_credential, int(limits["time_seconds"]))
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
        if warm.returncode != 0:
            subprocess.run([kast, "stop", "--workspace", str(workspace)], capture_output=True, env=env)
            raise TaskError("KAST_NOT_READY", f"kast workspace wait gave exit {warm.returncode}; see {record / 'kast-ready.txt'}. "
                                              "No agent started.")
        version = subprocess.run([kast, "--version"], capture_output=True, text=True, env=env)
        phases["kast_version"] = version.stdout.strip()
    participant_env, cleanup, pi = env, None, None
    match harness:
        case Harness.CLAUDE_CODE:
            pass
        case Harness.PI:
            pi = pi_directories(workspace.parent, f"{task['id']}.{arm.value}")
            participant_env = pi_environment(env, pi, kast, real_home)
            cleanup = pi.credential
            cleanup.touch(mode=0o600)
            cleanup.write_text(credential, encoding="utf-8")
    command = harness_command(harness, executable, arguments.model, prompt, arguments.thinking, pi)
    mark = time.monotonic()
    try:
        end, status = run_bounded(command, workspace, participant_env, record / "events.jsonl", record / "harness-stderr.log",
                                  harness, int(limits["time_seconds"]), int(limits["total_tokens"]))
    finally:
        if cleanup is not None:
            cleanup.unlink(missing_ok=True)
        if kast is not None:
            subprocess.run([kast, "stop", "--workspace", str(workspace)], capture_output=True, env=env)
    phases["participant_seconds"] = round(time.monotonic() - mark, 1)
    account = workspace / ACCOUNT_FILE
    if account.is_file():
        shutil.copyfile(account, record / ACCOUNT_FILE)
    (record / "patch.diff").write_bytes(encode(participant_patch(workspace, base)))
    trace = (record / "events.jsonl").read_bytes()
    summary = summarize_trace(harness, trace.decode("utf-8"))
    if end is End.COMPLETED and ends_in_error(harness, trace.decode("utf-8")):
        end = End.HARNESS_ERROR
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
    episode_parser.add_argument("--pi-credential", type=Path,
                                help="Harness pi: Pi's auth.json. The episode gets a private copy, removed when it ends.")
    episode_parser.set_defaults(run=command_episode)

    arguments = parser.parse_args(argv)
    arguments.run(arguments)


if __name__ == "__main__":
    main(sys.argv[1:])
