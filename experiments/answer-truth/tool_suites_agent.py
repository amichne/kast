"""The Promptfoo provider that runs one Claude Code session for one case and one arm.

Each arm gets the same prompt, the same read-only checkout and the same tools. Arm `source` cannot reach Kast. Arm `kast` also
gets the installed `kast` command and the Kast skill of this checkout, and its use is optional. Arm `guided` is arm `kast` and one line that names
the section of the skill for the task. Arm `kast-before` is arm `kast` with the Kast and the skill of the comparison of 29 December 2026.

One Kast can be installed at a time. A session of a Kast arm stops before the model if the installed version is not the one of its arm.

A private mount namespace keeps the answers away from every arm: this repository, the build output of the checkout, the
result files, the transcripts of other sessions and `/tmp` are empty there. This needs Linux and root.

Settings, all from the environment:
  TOOL_SUITES_MODEL        The model of each session.
  TOOL_SUITES_HTTP4K       The clean http4k checkout at the revision of the cases.
  TOOL_SUITES_KONSIST      The clean Konsist checkout at the revision of the cases.
  TOOL_SUITES_REPLACEMENT  The project that `replacement_workspace.py write` made.
  TOOL_SUITES_RECORDS      A directory for the trace of each session. No session can read it.
  TOOL_SUITES_KAST_VERSION The version that arms `kast` and `guided` measure, as `kast --version` prints it.
  TOOL_SUITES_EFFORT       The effort level; `low` when it is not set.
"""

from __future__ import annotations

import contextlib
import json
import os
import re
import shlex
import shutil
import signal
import subprocess
import tempfile
import threading
import time
import uuid
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import IO, cast

from tool_suites import TIME_LIMIT, TIME_LIMIT_SECONDS, Case, Record, Suite, Workspace, by_id

REPOSITORY = Path(__file__).resolve().parents[2]
# The sessions read this skill in the place of the installed one, so that a run can measure a change before its release.
SKILL = REPOSITORY / "agent-tools" / "skills" / "kast"
# What arm `kast-before` measures: the Kast of the first comparison, and the skill that #2034 put on main for it.
BEFORE_VERSION = "0.0.6305"
BEFORE_SKILL_COMMIT = "d5ba3cb6a"
TOOLS = "Bash,Read,Grep,Glob"
# `kast` where a shell starts a command, so that a search for the word is no call.
_KAST_CALL = re.compile(r"(?:^|[;&|(`\n]|\b(?:do|then|else|time|xargs|timeout \S+)\s)\s*(?:\w+=\S*\s+)*kast(?=\s)")
# The name of the directory of one installation's sockets: `HostedEndpointPaths.root` in the distribution contract.
_SOCKETS = re.compile(r"kast-[0-9a-f]{32}")
# The recovery text of a coordinator that cannot read the directory of the request.
_UNREACHABLE = "Run the command from a readable directory of the project."
# A session gets these variables and no other one, so that no token or setting of the operator enters it.
PASSED = ("HOME", "PATH", "LANG", "ANTHROPIC_BASE_URL", "ANTHROPIC_API_KEY", "HTTPS_PROXY", "HTTP_PROXY", "NO_PROXY",
          "SSL_CERT_FILE", "NODE_EXTRA_CA_CERTS", "JAVA_HOME", "JAVA_TOOL_OPTIONS", "GRADLE_USER_HOME")


class Arm(Enum):
    SOURCE = "source"
    # Kast with its skill, as an agent gets it after an installation.
    KAST = "kast"
    # The same, and the name of the section that documents the command. The difference from KAST is the cost of finding the command.
    GUIDED = "guided"
    # An older Kast with its own skill. The difference from KAST is the effect of the changes between them.
    BEFORE = "kast-before"


@dataclass(frozen=True)
class Section:
    """A heading in a file that the skill ships."""

    file: str
    heading: str


def guide(suite: Suite) -> Section:
    match suite:
        case Suite.TYPE_FACTS:
            return Section("recipes.md", "Find declarations by annotation, modifier or type")
        case Suite.LIBRARY_USES:
            return Section("recipes.md", "Find uses of a library declaration")
        case Suite.UNTESTED:
            return Section("recipes.md", "Find public functions without direct test calls")
        case Suite.RULE_BASELINE:
            return Section("public-cli.md", "Check a committed rule")
        case Suite.CALL_REPLACEMENT:
            return Section("public-cli.md", "Preview a call replacement")


class SetupError(Exception):
    """The run cannot start. The message starts with the name of the reason."""


def setting(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise SetupError(f"MISSING_ENV: set {name}")
    return value


def checkout(workspace: Workspace) -> Path:
    match workspace:
        case Workspace.HTTP4K:
            return Path(setting("TOOL_SUITES_HTTP4K")).resolve()
        case Workspace.KONSIST:
            return Path(setting("TOOL_SUITES_KONSIST")).resolve()
        case Workspace.REPLACEMENT:
            return Path(setting("TOOL_SUITES_REPLACEMENT")).resolve()


@dataclass(frozen=True)
class Kast:
    """What arm `kast` can reach: the command, the installation with its skill, and the sockets of the Host."""

    command: Path
    installation: Path
    store: Path

    @staticmethod
    def find() -> Kast:
        found = shutil.which("kast")
        if found is None:
            raise SetupError("MISSING_TOOL: kast is not on PATH")
        # Kast resolves its installation from the home directory alone and ignores XDG_DATA_HOME.
        data = Path.home() / ".local" / "share"
        kast = Kast(Path(found), data / "kast", data / "kast-workspaces")
        for path in (kast.skill, kast.store):
            # A wrong path would leave the real installation visible to `source`.
            if not path.is_dir():
                raise SetupError(f"KAST_NOT_INSTALLED: {path} is absent")
        return kast

    @property
    def skill(self) -> Path:
        return self.installation / "installation/share/kast/agent-tools/plugins/kast/skills/kast"


def start_kast(kast: Kast, work: Path) -> None:
    """Start the coordinator and the Host outside every session.

    A session that finds no coordinator starts one in its own mount namespace. That one cannot read the checkout of another session.
    """
    asked = subprocess.run([str(kast.command), "query", "--name", "ToolSuitesReady", "--kind", "class", "--json"],
                           cwd=work, capture_output=True, text=True, check=False, start_new_session=True, timeout=TIME_LIMIT_SECONDS)
    if asked.returncode != 0:
        raise SetupError(f"KAST_NOT_READY: {asked.stdout[-300:]}")


def installed_version(kast: Kast) -> str:
    asked = subprocess.run([str(kast.command), "--version"], capture_output=True, text=True, check=False, timeout=60)
    lines = asked.stdout.split()
    if asked.returncode != 0 or not lines:
        raise SetupError(f"KAST_NOT_READY: {asked.stderr[-300:]}")
    return lines[-1]


def check_version(arm: Arm, kast: Kast) -> str:
    """The version that the session of this arm measures. A session with the wrong one would count for the wrong arm."""
    match arm:
        case Arm.SOURCE:
            return "none"
        case Arm.KAST | Arm.GUIDED:
            wanted = setting("TOOL_SUITES_KAST_VERSION")
        case Arm.BEFORE:
            wanted = BEFORE_VERSION
    found = installed_version(kast)
    if found != wanted:
        raise SetupError(f"WRONG_KAST: arm {arm.value} measures {wanted}, and {found} is installed")
    return found


def skill_of(arm: Arm, made: Path) -> Path:
    """The skill that the sessions of this arm read. An older one is written below `made`."""
    match arm:
        case Arm.SOURCE | Arm.KAST | Arm.GUIDED:
            return SKILL
        case Arm.BEFORE:
            path = SKILL.relative_to(REPOSITORY)
            packed = subprocess.run(["git", "archive", BEFORE_SKILL_COMMIT, str(path)], cwd=REPOSITORY, capture_output=True, check=False)
            if packed.returncode != 0:
                raise SetupError(f"MISSING_COMMIT: fetch {BEFORE_SKILL_COMMIT} into {REPOSITORY}")
            subprocess.run(["tar", "-x", "-C", str(made)], input=packed.stdout, check=True)
            return made / path


def isolation(arm: Arm, work: Path, inputs: Path, records: Path, kast: Kast, skill: Path = SKILL) -> str:
    """The shell commands that build the session's own view of the file system."""
    q = lambda path: shlex.quote(str(path))
    keep = [work, inputs]
    if arm is not Arm.SOURCE:
        # The Host listens in a directory that Kast makes below /tmp. Each other name there can hold anything.
        keep += sorted(path for path in Path("/tmp").iterdir() if _SOCKETS.fullmatch(path.name))
    secret = [REPOSITORY, records, Path.home() / ".claude" / "projects"]
    for path in secret:
        # A kept directory comes back after the hidden ones, with all that it holds.
        shown = next((kept for kept in keep if path.is_relative_to(kept)), None)
        if shown is not None:
            raise SetupError(f"ANSWERS_VISIBLE: {path} is in {shown}, which the sessions can read. Move it.")
    hold = "/run/tool-suites"
    lines = ["set -eu", "mount --make-rprivate /", f"mkdir -p {hold}", f"mount -t tmpfs tmpfs {hold}"]
    lines += [f"mkdir {hold}/{n}; mount --rbind {q(path)} {hold}/{n}" for n, path in enumerate(keep)]
    if arm is not Arm.SOURCE:
        lines.append(f"mount --bind {q(skill)} {q(kast.skill)}")
    hidden = [*secret, Path("/tmp")]
    if arm is Arm.SOURCE:
        hidden += [kast.installation, kast.store]
        lines.append(f"mount --bind /dev/null {q(kast.command)}")
    lines += [f"mkdir -p {q(path)}; mount -t tmpfs tmpfs {q(path)}" for path in hidden]
    lines += [f"mkdir -p {q(path)}; mount --rbind {hold}/{n} {q(path)}" for n, path in enumerate(keep)]
    lines.append(f"umount -R {hold}")
    # The class files would give the answer to a session that reads them.
    lines += [f"mount -t tmpfs tmpfs {q(path)}" for path in build_directories(work)]
    lines.append(f"mount -o remount,bind,ro {q(work)}")
    return "\n".join(lines)


def build_directories(work: Path) -> list[Path]:
    """The output directories of the build that Git ignores."""
    listed = subprocess.run(["git", "ls-files", "--others", "--ignored", "--exclude-standard", "--directory"],
                            cwd=work, capture_output=True, text=True, check=True).stdout
    return [work / path for path in listed.splitlines() if path.endswith("/")]


def arm_text(arm: Arm, suite: Suite, kast: Kast, skill: Path) -> str:
    match arm:
        case Arm.SOURCE:
            return ""
        case Arm.KAST | Arm.BEFORE:
            return skill_text(kast, skill)
        case Arm.GUIDED:
            section = guide(suite)
            return f"{skill_text(kast, skill)}\nThe section `{section.heading}` of {kast.skill / section.file} documents a command for this task.\n"


def skill_text(kast: Kast, source: Path) -> str:
    skill = (source / "SKILL.md").read_text(encoding="utf-8")
    return (
        f"\nThe command `kast` is installed, and this project is ready for it. You can use it or not. "
        f"Its skill is below. The files that it names are in {kast.skill}.\n\n{skill}"
    )


@dataclass(frozen=True)
class Session:
    reply: str
    usd: float
    turns: int
    seconds: float
    tool_calls: int
    kast_calls: int
    # The time in which at least one shell call that contains `kast` ran.
    kast_seconds: float
    tokens: Mapping[str, int]


@dataclass(frozen=True)
class TimedOut:
    """The agent gave no answer before the time limit. This is a result of its arm, and its cost is unknown."""


class NoAnswer(Exception):
    """The harness ended without a result, so the session says nothing about its arm."""


@dataclass(frozen=True)
class Stamped:
    """One line of the trace, and the seconds from the start of the session until it arrived."""

    at: float
    text: str


def stamp(stream: IO[str], started: float, into: list[Stamped]) -> None:
    for line in stream:
        into.append(Stamped(round(time.monotonic() - started, 3), line.rstrip("\n")))


def covered(spans: Iterable[tuple[float, float]]) -> float:
    """The length of the union of the spans, because an agent can run calls beside each other."""
    total, reached = 0.0, 0.0
    for start, end in sorted(spans):
        total += max(0.0, end - max(start, reached))
        reached = max(reached, end)
    return round(total, 1)


def read_trace(trace: Sequence[Stamped], seconds: float) -> Session:
    result, first, commands = None, None, []
    begun: dict[str, float] = {}
    ended: dict[str, float] = {}
    for line in trace:
        try:
            event = json.loads(line.text)
        except json.JSONDecodeError:
            continue
        if event.get("type") == "assistant":
            for part in event["message"]["content"]:
                if part.get("type") == "tool_use":
                    called = str(part["input"].get("command", ""))
                    commands.append(called)
                    if _KAST_CALL.search(called):
                        begun[part["id"]] = line.at
        if event.get("type") == "user" and isinstance(event["message"]["content"], list):
            ended |= {part["tool_use_id"]: line.at for part in event["message"]["content"] if part.get("type") == "tool_result"}
        if event.get("type") == "result":
            result = event
            first = first or event
    if result is None or first is None or first.get("is_error"):
        raise NoAnswer(f"HARNESS_ERROR: {(result or {}).get('result', [line.text for line in trace[-3:]])}")
    usage = result["usage"]
    tokens = {k: int(usage[k]) for k in ("input_tokens", "output_tokens", "cache_read_input_tokens", "cache_creation_input_tokens")}
    return Session(str(first["result"]), float(result["total_cost_usd"]), int(result["num_turns"]), round(seconds, 1),
                   len(commands), len(begun), covered((at, ended.get(call, seconds)) for call, at in begun.items()), tokens)


def command(model: str, effort: str) -> list[str]:
    return ["claude", "--print", "--model", model, "--effort", effort, "--output-format", "stream-json", "--verbose",
            "--tools", TOOLS, "--strict-mcp-config", "--disable-slash-commands", "--setting-sources", "",
            "--allowed-tools", TOOLS, "--no-session-persistence"]


def run(case: Case, arm: Arm, model: str, effort: str, prompt: str) -> Session | TimedOut:
    if shutil.which("unshare") is None or os.geteuid() != 0:
        raise SetupError("NO_ISOLATION: the sessions need unshare and root, so that no arm can read the answers")
    kast, work, records = Kast.find(), checkout(case.workspace), Path(setting("TOOL_SUITES_RECORDS")).resolve()
    check_version(arm, kast)
    records.mkdir(parents=True, exist_ok=True)
    if arm is not Arm.SOURCE:
        start_kast(kast, work)
    with tempfile.TemporaryDirectory(prefix="case-inputs-") as made, tempfile.TemporaryDirectory(prefix="case-skill-") as unpacked:
        inputs, skill = Path(made), skill_of(arm, Path(unpacked))
        for name, text in case.inputs.items():
            (inputs / name).write_text(text, encoding="utf-8")
        script = f"{isolation(arm, work, inputs, records, kast, skill)}\ncd {shlex.quote(str(work))}\nexec \"$@\"\n"
        question = prompt.replace("INPUTS", str(inputs)) + arm_text(arm, case.suite, kast, skill)
        environment = {name: os.environ[name] for name in PASSED if name in os.environ}
        trace, seconds, code, errors = _observe(["unshare", "--mount", "bash", "-c", script, "session", *command(model, effort)],
                                                environment, question)
    output = "\n".join(line.text for line in trace)
    name = f"{case.id}-{arm.value}-{uuid.uuid4().hex[:8]}"
    (records / f"{name}.jsonl").write_text("".join(json.dumps({"at": line.at, "line": line.text}) + "\n" for line in trace), encoding="utf-8")
    if code is None:
        return TimedOut()
    if code != 0 and not output:
        raise NoAnswer(f"HARNESS_ERROR: {errors[-300:]}")
    if _UNREACHABLE in output:
        raise NoAnswer("KAST_UNREACHABLE: the coordinator could not read the checkout")
    return read_trace(trace, seconds)


def _observe(arguments: Sequence[str], environment: Mapping[str, str], question: str) -> tuple[list[Stamped], float, int | None, str]:
    """The stamped output, the seconds, the exit code and the errors of one process. No exit code means that the time limit ended it."""
    trace: list[Stamped] = []
    with tempfile.TemporaryFile("w+", encoding="utf-8") as asked, tempfile.TemporaryFile("w+", encoding="utf-8") as errors:
        asked.write(question)
        asked.seek(0)
        started = time.monotonic()
        # The session gets its own process group, so that nothing that it started stays after the time limit.
        process = subprocess.Popen(arguments, env=dict(environment), stdin=asked, stdout=subprocess.PIPE, stderr=errors, text=True,
                                   start_new_session=True)
        output = cast(IO[str], process.stdout)
        reader = threading.Thread(target=stamp, args=(output, started, trace), daemon=True)
        reader.start()
        code: int | None = None
        try:
            with contextlib.suppress(subprocess.TimeoutExpired):
                code = process.wait(TIME_LIMIT_SECONDS)
            seconds = time.monotonic() - started
        finally:
            with contextlib.suppress(ProcessLookupError):
                os.killpg(process.pid, signal.SIGKILL)
            process.wait()
            reader.join()
            output.close()
        errors.seek(0)
        return trace, seconds, code, errors.read()


def call_session(prompt: str, options: Mapping[str, object], context: Mapping[str, object]) -> Record:
    arm = Arm(cast(Record, options["config"])["arm"])
    case = by_id(str(cast(Record, context["vars"])["case"]))
    try:
        session = run(case, arm, setting("TOOL_SUITES_MODEL"), os.environ.get("TOOL_SUITES_EFFORT", "low"), prompt)
    except (NoAnswer, SetupError) as error:
        return {"error": str(error)}
    match session:
        case TimedOut():
            return {"output": TIME_LIMIT, "metadata": {"end": TIME_LIMIT, "seconds": TIME_LIMIT_SECONDS}}
        case Session():
            return _response(session)


def _response(session: Session) -> Record:
    counted: Sequence[str] = ("input_tokens", "cache_read_input_tokens", "cache_creation_input_tokens")
    prompt_tokens, output_tokens = sum(session.tokens[k] for k in counted), session.tokens["output_tokens"]
    return {
        "output": session.reply,
        "cost": session.usd,
        "tokenUsage": {"total": prompt_tokens + output_tokens, "prompt": prompt_tokens, "completion": output_tokens},
        "metadata": {"turns": session.turns, "seconds": session.seconds, "tool_calls": session.tool_calls,
                     "kast_calls": session.kast_calls, "kast_seconds": session.kast_seconds},
    }
