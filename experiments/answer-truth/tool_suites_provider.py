"""The two agent programs that can run a session of the tool suites: Claude Code and Codex.

Each program has its command line, its variables, its credential and its trace. The rest of the harness sees a `Launch` and a `Session`.

Settings, all from the environment:
  TOOL_SUITES_PROVIDER  `claude` or `codex`.
  TOOL_SUITES_MODEL     The model of each session, such as `claude-sonnet-5-6`, `gpt-6.2-sol` or `gpt-6-luna`.
  TOOL_SUITES_EFFORT    The effort level; `low` when it is not set.

Claude Code uses its own login or ANTHROPIC_API_KEY. A separate Codex process needs CODEX_API_KEY.
Use `tool_suites_run.py session` to answer in an existing session without starting a second agent.
"""

from __future__ import annotations

import json
import os
import re
import shlex
import shutil
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from enum import Enum
from pathlib import Path


class SetupError(Exception):
    """The run cannot start. The message starts with the name of the reason."""


class NoAnswer(Exception):
    """The harness ended without a result, so the session says nothing about its arm."""


def setting(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise SetupError(f"MISSING_ENV: set {name}")
    return value


class Provider(Enum):
    CLAUDE = "claude"
    CODEX = "codex"


class Delivery(Enum):
    """How the text of Kast reaches a session. It changes the cost of a session, so results of the two forms do not compare."""

    # As after an installation: each request holds the session text and the description, and the agent loads the skill when it chooses to.
    PLUGIN = "plugin"
    # The prompt holds the whole `SKILL.md`, and each request pays for it.
    PROMPT = "prompt"


def delivery(provider: Provider) -> Delivery:
    match provider:
        case Provider.CLAUDE:
            return Delivery.PLUGIN
        case Provider.CODEX:
            # `launch` turns the plugins of Codex off, and no run has tried the other form there.
            return Delivery.PROMPT


@dataclass(frozen=True)
class Prices:
    """US dollars for one million tokens."""

    fresh: float
    cached: float
    cache_write: float
    output: float


# https://developers.openai.com/api/docs/pricing on 30 December 2026: standard service, short context, 30 minutes of cache.
# Codex reports tokens. The budget and report use the same list prices to estimate cost.
CODEX_PRICES: Mapping[str, Prices] = {
    "gpt-6.2-sol": Prices(2.00, 0.10, 2.50, 10.00),
    "gpt-6-luna": Prices(0.10, 0.01, 0.125, 0.50),
}
# A request with more input than this costs more, and the trace does not show single requests. So no session gets a larger context.
SHORT_CONTEXT = 272_000


@dataclass(frozen=True)
class Subject:
    """What answers the questions in all sessions of a run."""

    provider: Provider
    model: str
    effort: str

    @staticmethod
    def chosen() -> Subject:
        name = setting("TOOL_SUITES_PROVIDER")
        if name not in {provider.value for provider in Provider}:
            raise SetupError(f"UNKNOWN_PROVIDER: {name}; set TOOL_SUITES_PROVIDER to {' or '.join(p.value for p in Provider)}")
        subject = Subject(Provider(name), setting("TOOL_SUITES_MODEL"), os.environ.get("TOOL_SUITES_EFFORT", "low"))
        match subject.provider:
            case Provider.CLAUDE:
                pass
            case Provider.CODEX:
                # Without a price, the spending limit could not stop the run.
                if subject.model not in CODEX_PRICES:
                    raise SetupError(f"UNKNOWN_PRICE: add {subject.model} to CODEX_PRICES; it has {', '.join(CODEX_PRICES)}")
        return subject


def codex_home() -> Path:
    return Path(os.environ.get("CODEX_HOME") or Path.home() / ".codex")


def codex_key() -> str:
    key = os.environ.get("CODEX_API_KEY", "").strip()
    if not key:
        raise SetupError("MISSING_CREDENTIAL: use `tool_suites_run.py session` in the current session or set CODEX_API_KEY for a separate CLI")
    return key


def described(subject: Subject) -> dict[str, str]:
    """What the record of a run says about its subject."""
    said = {"provider": subject.provider.value, "model": subject.model, "effort": subject.effort,
            "kast_delivery": delivery(subject.provider).value}
    match subject.provider:
        case Provider.CLAUDE:
            return said | {"cost": "reported by Claude Code"}
        case Provider.CODEX:
            codex_key()
            return said | {"login": "api-key", "cost": f"list price: {CODEX_PRICES[subject.model]}"}


# Starting a session.

# A session gets these variables and no other one, so that no token or setting of the operator enters it.
_PASSED = ("HOME", "PATH", "LANG", "HTTPS_PROXY", "HTTP_PROXY", "NO_PROXY", "SSL_CERT_FILE", "JAVA_HOME", "JAVA_TOOL_OPTIONS", "GRADLE_USER_HOME")
_PASSED_TO_CLAUDE = ("ANTHROPIC_BASE_URL", "ANTHROPIC_API_KEY", "NODE_EXTRA_CA_CERTS")
_PASSED_TO_CODEX = ("CODEX_CA_CERTIFICATE", "OPENAI_BASE_URL")
TOOLS = "Bash,Read,Grep,Glob,Skill"
# The name that Claude Code gives to the skill of the plugin.
_PLUGIN_SKILL = "kast:kast"


@dataclass(frozen=True)
class Launch:
    command: Sequence[str]
    environment: Mapping[str, str]
    # What the program itself must change, besides the directory of the session.
    writable: Sequence[Path]


def own_state(home: Path) -> tuple[Path, ...]:
    """Where the programs keep transcripts and skills of other sessions. No session can read them."""
    return (home / ".claude" / "projects", home / ".codex", home / ".agents", codex_home())


def launch(subject: Subject, work: Path, session: Path, temporary: Path, plugin: Path | None) -> Launch:
    """The program for one session. `session` is a new directory of this session, and `temporary` is where the agent can write.

    `plugin` is the Kast plugin of the session, if its arm has one. All else is equal in each arm.
    """
    # zsh, the usual shell on macOS, writes each here-document below TMPPREFIX, which is in /tmp by default.
    common = _present(_PASSED) | {"TMPDIR": str(temporary), "TMPPREFIX": str(temporary / "zsh")}
    match subject.provider:
        case Provider.CLAUDE:
            home = Path.home()
            return Launch(
                [_tool("claude"), "--print", "--model", subject.model, "--effort", subject.effort, "--output-format", "stream-json", "--verbose",
                 "--tools", TOOLS, "--strict-mcp-config", "--setting-sources", "",
                 "--allowed-tools", TOOLS, "--no-session-persistence", *([] if plugin is None else ["--plugin-dir", str(plugin)])],
                common | _present(_PASSED_TO_CLAUDE) | {"CLAUDE_CODE_TMPDIR": str(temporary)}, (home / ".claude", home / ".claude.json"),
            )
        case Provider.CODEX:
            key = codex_key()
            own = session / "codex"
            own.mkdir()
            return Launch(
                [_tool("codex"), "exec", "--json", "--ephemeral", "--ignore-user-config", "--ignore-rules", "--skip-git-repo-check",
                 "--disable", "plugins", "--disable", "apps", "--no-subagents", "--web-search", "disabled",
                 # The sandbox of the harness is around the program. The one of Codex would stop the Kast client.
                 "--dangerously-bypass-approvals-and-sandbox",
                 # A login shell can replace PATH. Claude Code reads no instructions of the checkout either.
                 "-c", "allow_login_shell=false", "-c", "project_doc_max_bytes=0", "-c", f"model_context_window={SHORT_CONTEXT}",
                 "--model", subject.model, "--effort", subject.effort, "--cd", str(work), "-"],
                common | _present(_PASSED_TO_CODEX) | {"CODEX_HOME": str(own), "CODEX_API_KEY": key}, (own,),
            )


def program_version(subject: Subject) -> list[str]:
    return [_tool(subject.provider.value), "--version"]


def _present(names: Iterable[str]) -> dict[str, str]:
    return {name: os.environ[name] for name in names if name in os.environ}


def _tool(name: str) -> str:
    found = shutil.which(name)
    if found is None:
        raise SetupError(f"MISSING_TOOL: {name} is not on PATH")
    return found


# Reading a trace.


@dataclass(frozen=True)
class Stamped:
    """One line of the trace, and the seconds from the start of the session until it arrived."""

    at: float
    text: str


@dataclass(frozen=True)
class Session:
    reply: str
    usd: float
    seconds: float
    tool_calls: int
    kast_calls: int
    # How often the agent loaded the skill of the plugin. It is 0 for a session that got the text in its prompt.
    skill_loads: int
    # The time in which at least one shell call that contains `kast` ran.
    kast_seconds: float
    tokens: Tokens


@dataclass(frozen=True)
class Tokens:
    """No token is in two of these."""

    fresh: int
    cached: int
    cache_write: int
    output: int

    def usd(self, prices: Prices) -> float:
        return (self.fresh * prices.fresh + self.cached * prices.cached + self.cache_write * prices.cache_write + self.output * prices.output) / 1e6


# `kast` where a shell starts a command, so that a search for the word is no call.
_KAST_CALL = re.compile(r"(?:^|[;&|(`\n]|\b(?:do|then|else|time|xargs|timeout \S+)\s)\s*(?:\w+=\S*\s+)*kast(?=\s)")


def covered(spans: Iterable[tuple[float, float]]) -> float:
    """The length of the union of the spans, because an agent can run calls beside each other."""
    total, reached = 0.0, 0.0
    for start, end in sorted(spans):
        total += max(0.0, end - max(start, reached))
        reached = max(reached, end)
    return round(total, 1)


def check_delivery(subject: Subject, trace: Sequence[Stamped], with_kast: bool) -> None:
    """Refuse a session that did not get what its arm names. Claude Code starts also when a plugin or its hook fails."""
    match delivery(subject.provider):
        case Delivery.PROMPT:
            return
        case Delivery.PLUGIN:
            system = [event for _, event in _events(trace) if event.get("type") == "system"]
            skill = any(_PLUGIN_SKILL in event.get("skills", ()) for event in system if event.get("subtype") == "init")
            text = any("additionalContext" in str(event.get("output")) for event in system
                       if event.get("subtype") == "hook_response" and event.get("outcome") == "success")
            if (skill, text) != (with_kast, with_kast):
                raise NoAnswer(f"WRONG_DELIVERY: the session has {'the' if skill else 'no'} Kast skill and {'a' if text else 'no'} session text, "
                               f"and its arm has {'both' if with_kast else 'neither'}")


def read_trace(subject: Subject, trace: Sequence[Stamped], seconds: float) -> Session:
    match subject.provider:
        case Provider.CLAUDE:
            return _read_claude(trace, seconds)
        case Provider.CODEX:
            return _read_codex(trace, seconds, CODEX_PRICES[subject.model])


def _events(trace: Sequence[Stamped]) -> Iterable[tuple[float, dict]]:
    for line in trace:
        try:
            event = json.loads(line.text)
        except json.JSONDecodeError:
            continue
        if isinstance(event, dict):
            yield line.at, event


def _kast_time(begun: Mapping[str, float], ended: Mapping[str, float], seconds: float) -> float:
    return covered((at, ended.get(call, seconds)) for call, at in begun.items())


def _read_claude(trace: Sequence[Stamped], seconds: float) -> Session:
    result, first, calls, loads = None, None, 0, 0
    begun: dict[str, float] = {}
    ended: dict[str, float] = {}
    for at, event in _events(trace):
        if event.get("type") == "assistant":
            for part in event["message"]["content"]:
                if part.get("type") == "tool_use":
                    calls += 1
                    loads += part.get("name") == "Skill" and part["input"].get("skill") in {_PLUGIN_SKILL, "kast"}
                    if _KAST_CALL.search(str(part["input"].get("command", ""))):
                        begun[part["id"]] = at
        if event.get("type") == "user" and isinstance(event["message"]["content"], list):
            ended |= {part["tool_use_id"]: at for part in event["message"]["content"] if part.get("type") == "tool_result"}
        if event.get("type") == "result":
            result = event
            first = first or event
    if result is None or first is None or first.get("is_error"):
        raise NoAnswer(f"HARNESS_ERROR: {(result or {}).get('result', [line.text for line in trace[-3:]])}")
    usage = result["usage"]
    tokens = Tokens(*(int(usage[k]) for k in ("input_tokens", "cache_read_input_tokens", "cache_creation_input_tokens", "output_tokens")))
    return Session(str(first["result"]), float(result["total_cost_usd"]), round(seconds, 1), calls, len(begun), loads, _kast_time(begun, ended, seconds), tokens)


# The items of a Codex trace that are no use of a tool.
_NO_TOOL = frozenset({"agent_message", "reasoning", "todo_list", "error"})


def _uses_a_tool(item: Mapping[str, object]) -> bool:
    # Codex starts its shell calls from one script. The trace lists the script and each call, and only the calls count.
    return item["type"] not in _NO_TOOL and not (item["type"] == "tool_call" and item.get("tool") == "exec")


def shell_text(command: str) -> str:
    """What the shell runs. Codex prints the shell too, such as `/bin/bash -c 'kast find X'`."""
    try:
        words = shlex.split(command)
    except ValueError:
        return command
    return words[2] if len(words) == 3 and words[1] in ("-c", "-lc") else command


def _read_codex(trace: Sequence[Stamped], seconds: float, prices: Prices) -> Session:
    reply, usage, calls = None, None, set()
    begun: dict[str, float] = {}
    ended: dict[str, float] = {}
    for at, event in _events(trace):
        match event.get("type"):
            case "item.started" | "item.completed" as moment:
                item = event["item"]
                if item["type"] == "agent_message":
                    reply = str(item["text"])
                if _uses_a_tool(item):
                    calls.add(item["id"])
                if item["type"] == "command_execution" and _KAST_CALL.search(shell_text(item["command"])):
                    begun.setdefault(item["id"], at)
                    if moment == "item.completed":
                        ended[item["id"]] = at
            case "turn.completed":
                usage = event["usage"]
            case "turn.failed":
                raise NoAnswer(f"HARNESS_ERROR: {event.get('error')}")
    if reply is None or usage is None:
        raise NoAnswer(f"HARNESS_ERROR: {[line.text for line in trace[-3:]]}")
    # `input_tokens` holds the cached and the written ones, and `output_tokens` holds the reasoning.
    cached, written = int(usage["cached_input_tokens"]), int(usage.get("cache_write_input_tokens", 0))
    tokens = Tokens(int(usage["input_tokens"]) - cached - written, cached, written, int(usage["output_tokens"]))
    return Session(reply, tokens.usd(prices), round(seconds, 1), len(calls), len(begun), 0, _kast_time(begun, ended, seconds), tokens)
