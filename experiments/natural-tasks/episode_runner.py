"""Natural-task episode runner: plan, run one episode, grade one patch, summarize records.

Nothing here names a machine. Every tool, Java home, credential and directory arrives as an argument or is
found on PATH, and a missing one stops the command with a typed failure on stderr and exit status 2.

  plan       tasks file + qualification receipts -> GitHub Actions matrix JSON (public task fields only)
  episode    one Pi episode in one arm, in a fresh root; writes the trace, the patch and the isolation manifest
  grade      one patch applied to a clean base checkout, hidden tests installed, the task's grade command run
  summarize  episode and grade records -> one JSON line per episode, optionally a Markdown table

Run each command as `python3 -I episode_runner.py COMMAND ...`.
"""

from __future__ import annotations

import argparse
import base64
import enum
import hashlib
import json
import os
import re
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ElementTree
from pathlib import Path
from typing import TypedDict

ARMS = ("source", "kast")
PUBLIC_FIELDS = ("id", "repository", "workspace_name", "base", "prompt", "java_version")
DEVICE_BOUND_FIELDS = ("java_home",)
DEFAULT_TOOLS = "git,rg,fd,jq,python3,node"
GITHUB_MATRIX_LIMIT = 256
CREDENTIAL_PROVIDER = "openai-codex"
PROVIDERS = (CREDENTIAL_PROVIDER, "anthropic")
MIN_LIFETIME_SECONDS = 2 * 3600
TEST_SOURCE_EXCLUSION = ":(exclude,glob)**/src/test/**"
SAFE_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*$")
REPOSITORY = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._-]*$")
COMMIT = re.compile(r"^[0-9a-f]{40}$")


class Failure(enum.Enum):
    INVALID_ARGUMENT = "INVALID_ARGUMENT"
    TASK_UNKNOWN = "TASK_UNKNOWN"
    TASK_MALFORMED = "TASK_MALFORMED"
    TASK_NOT_QUALIFIED = "TASK_NOT_QUALIFIED"
    MATRIX_EMPTY = "MATRIX_EMPTY"
    MATRIX_TOO_LARGE = "MATRIX_TOO_LARGE"
    TOOL_MISSING = "TOOL_MISSING"
    CREDENTIAL_MISSING = "CREDENTIAL_MISSING"
    CREDENTIAL_MALFORMED = "CREDENTIAL_MALFORMED"
    CREDENTIAL_EXPIRES_TOO_SOON = "CREDENTIAL_EXPIRES_TOO_SOON"
    CHECKOUT_FAILED = "CHECKOUT_FAILED"
    RECORD_EXISTS = "RECORD_EXISTS"
    RECORD_MALFORMED = "RECORD_MALFORMED"
    KAST_AGENT_INSTALL_FAILED = "KAST_AGENT_INSTALL_FAILED"
    PATCH_FAILED = "PATCH_FAILED"
    HIDDEN_TEST_MISSING = "HIDDEN_TEST_MISSING"
    INVALID_TRACE = "INVALID_TRACE"
    QUOTA_EXHAUSTED = "QUOTA_EXHAUSTED"
    PROVIDER_MISMATCH = "PROVIDER_MISMATCH"
    MODEL_MISMATCH = "MODEL_MISMATCH"
    THINKING_MISMATCH = "THINKING_MISMATCH"
    MISSING_USAGE = "MISSING_USAGE"
    SOURCE_LEAK = "SOURCE_LEAK"
    CREDENTIAL_LEAK = "CREDENTIAL_LEAK"
    PI_FAILED = "PI_FAILED"
    TIMEOUT = "TIMEOUT"


class RunnerError(Exception):
    def __init__(self, failure: Failure, **detail):
        super().__init__(failure.value)
        self.failure = failure
        self.detail = detail

    def as_json(self) -> str:
        return json.dumps({"type": self.failure.value, **self.detail}, sort_keys=True)


# Tasks and planning ---------------------------------------------------------------------------------------


def validate_public(task: dict) -> dict:
    """The fields an episode may see. Anything else (hidden tests, the fix, grading) stays with the grader."""
    for field in DEVICE_BOUND_FIELDS:
        if field in task:
            raise RunnerError(Failure.TASK_MALFORMED, task=task.get("id"), field=field,
                              reason="device-bound field; give java_version instead")
    checks = {
        "id": lambda v: isinstance(v, str) and SAFE_NAME.fullmatch(v),
        "repository": lambda v: isinstance(v, str) and REPOSITORY.fullmatch(v),
        "workspace_name": lambda v: isinstance(v, str) and SAFE_NAME.fullmatch(v),
        "base": lambda v: isinstance(v, str) and COMMIT.fullmatch(v),
        "prompt": lambda v: isinstance(v, str) and v.strip(),
        "java_version": lambda v: isinstance(v, int) and not isinstance(v, bool) and v > 0,
    }
    for field, check in checks.items():
        if not check(task.get(field)):
            raise RunnerError(Failure.TASK_MALFORMED, task=task.get("id"), field=field)
    return {field: task[field] for field in PUBLIC_FIELDS}


def inside_root(value: str) -> bool:
    path = Path(value)
    return bool(path.parts) and not path.is_absolute() and not {"..", ".git"}.intersection(path.parts) and "\0" not in value


def validate_task(task: dict) -> dict:
    validate_public(task)
    checks = {
        "hidden": lambda v: isinstance(v, dict) and v and all(isinstance(k, str) and isinstance(t, str) for k, t in v.items()),
        "hidden_classes": lambda v: isinstance(v, list) and v and all(isinstance(c, str) and c for c in v),
        "grade_command": lambda v: isinstance(v, list) and v and all(isinstance(c, str) for c in v),
        "test_results_glob": lambda v: isinstance(v, str) and inside_root(v),
        "minimum_tests": lambda v: isinstance(v, int) and not isinstance(v, bool) and v >= 1,
    }
    for field, check in checks.items():
        if not check(task.get(field)):
            raise RunnerError(Failure.TASK_MALFORMED, task=task.get("id"), field=field)
    for source, target in task["hidden"].items():
        if not inside_root(source) or not inside_root(target):
            raise RunnerError(Failure.TASK_MALFORMED, task=task["id"], field="hidden")
    return task


def load_tasks(path: Path) -> dict[str, dict]:
    document = json.loads(path.read_text())
    if not isinstance(document, dict):
        raise RunnerError(Failure.TASK_MALFORMED, reason="tasks file must map task id to task")
    tasks = {}
    for task_id, task in document.items():
        if not isinstance(task, dict):
            raise RunnerError(Failure.TASK_MALFORMED, task=task_id)
        tasks[task_id] = validate_task({**task, "id": task_id})
    return tasks


def qualified(receipts: Path, task_id: str) -> bool:
    receipt = receipts / f"{task_id}.json"
    if not receipt.is_file():
        return False
    return json.loads(receipt.read_text()).get("qualified") is True


def split_list(value: str) -> list[str]:
    items = [item.strip() for item in value.split(",") if item.strip()]
    if len(items) != len(set(items)):
        raise RunnerError(Failure.INVALID_ARGUMENT, reason="duplicate list entry", value=value)
    return items


def plan(tasks: dict[str, dict], receipts: Path, select: str, arms: list[str], models: list[str], runs: int,
         campaign: str, *, matrix_limit: int | None = GITHUB_MATRIX_LIMIT) -> dict:
    if not SAFE_NAME.fullmatch(campaign):
        raise RunnerError(Failure.INVALID_ARGUMENT, field="campaign", value=campaign)
    if not arms or any(arm not in ARMS for arm in arms):
        raise RunnerError(Failure.INVALID_ARGUMENT, field="arms", value=arms)
    if not models or any(not SAFE_NAME.fullmatch(model) for model in models):
        raise RunnerError(Failure.INVALID_ARGUMENT, field="models", value=models)
    if runs < 1:
        raise RunnerError(Failure.INVALID_ARGUMENT, field="runs", value=runs)
    if select == "all":
        selected = [task_id for task_id in tasks if qualified(receipts, task_id)]
    else:
        selected = split_list(select)
        for task_id in selected:
            if task_id not in tasks:
                raise RunnerError(Failure.TASK_UNKNOWN, task=task_id)
            if not qualified(receipts, task_id):
                raise RunnerError(Failure.TASK_NOT_QUALIFIED, task=task_id)
    include = []
    for run in range(1, runs + 1):
        for task_index, task_id in enumerate(selected):
            for model in models:
                # Both arms of one task, run and model sit next to each other; their order alternates.
                ordered = arms if (run + task_index) % 2 else list(reversed(arms))
                for arm in ordered:
                    include.append({
                        "id": f"{campaign}-r{run}-{task_id}-{arm}-{model}",
                        "task": validate_public(tasks[task_id]),
                        "arm": arm, "model": model, "run": f"{campaign}-r{run}",
                    })
    if not include:
        raise RunnerError(Failure.MATRIX_EMPTY, select=select)
    if matrix_limit is not None and len(include) > matrix_limit:
        raise RunnerError(Failure.MATRIX_TOO_LARGE, entries=len(include), limit=matrix_limit)
    return {"include": include}


# Credential -----------------------------------------------------------------------------------------------


def project_credential(document: object, now_seconds: float, margin_seconds: int) -> dict:
    """Only what one episode needs to call the provider. The refresh token never leaves its owner."""
    entry = document.get(CREDENTIAL_PROVIDER) if isinstance(document, dict) else None
    if not isinstance(entry, dict):
        # Key names only, never values: they tell a Codex CLI auth file from a Pi one.
        keys = sorted({"auth_mode", "tokens", "last_refresh"}.intersection(document)) if isinstance(document, dict) else []
        raise RunnerError(Failure.CREDENTIAL_MALFORMED, reason=f"no {CREDENTIAL_PROVIDER} entry", top_level_keys=keys)
    if entry.get("type") != "oauth":
        raise RunnerError(Failure.CREDENTIAL_MALFORMED, field="type")
    for field in ("access", "accountId"):
        value = entry.get(field)
        if not isinstance(value, str) or not value.strip():
            raise RunnerError(Failure.CREDENTIAL_MALFORMED, field=field)
    if type(entry.get("expires")) is not int or abs(entry["expires"]) >= 2**53:
        raise RunnerError(Failure.CREDENTIAL_MALFORMED, field="expires")
    remaining = entry["expires"] / 1000 - now_seconds
    if remaining < margin_seconds:
        raise RunnerError(Failure.CREDENTIAL_EXPIRES_TOO_SOON, remaining_seconds=int(remaining),
                          required_seconds=margin_seconds)
    projected = {field: entry[field] for field in ("type", "access", "accountId", "expires")}
    projected["refresh"] = ""
    return {CREDENTIAL_PROVIDER: projected}


def project_provider(document: object, provider: str, now_seconds: float, timeout_seconds: int) -> dict:
    """Shared preflight and admission policy. Neither provider falls back to another billing mode."""
    if provider not in PROVIDERS or type(timeout_seconds) is not int or timeout_seconds <= 0:
        raise RunnerError(Failure.INVALID_ARGUMENT, field="provider or timeout")
    if document is None or document == "":
        raise RunnerError(Failure.CREDENTIAL_MISSING)
    if provider == CREDENTIAL_PROVIDER:
        return project_credential(document, now_seconds, max(MIN_LIFETIME_SECONDS, timeout_seconds))
    # Pi interprets an auth value starting with ! as a shell command. Require a literal key.
    if not isinstance(document, str) or not re.fullmatch(r"[A-Za-z0-9_.-]+", document):
        raise RunnerError(Failure.CREDENTIAL_MALFORMED)
    return {provider: {"type": "api_key", "key": document}}


def write_private(path: Path, text: str) -> None:
    with open(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as handle:
        handle.write(text)


def read_credential(args: argparse.Namespace) -> tuple[dict, tuple[bytes, ...]]:
    path = Path(args.credential)
    if not path.is_file() or path.is_symlink():
        raise RunnerError(Failure.CREDENTIAL_MISSING)
    try:
        raw = path.read_text().strip()
        document = json.loads(raw) if args.provider == CREDENTIAL_PROVIDER else raw
    except (ValueError, RecursionError):
        raise RunnerError(Failure.CREDENTIAL_MALFORMED) from None
    finally:
        if args.consume_credential:
            path.unlink()
    credential = project_provider(document, args.provider, time.time(),
                                  max(args.timeout_seconds, args.credential_margin_seconds))
    entry = document[args.provider] if isinstance(document, dict) else {"key": document}
    secrets = []
    for field in ("key", "access", "refresh"):
        value = entry.get(field)
        if isinstance(value, str) and value:
            token = value.encode()
            secrets.extend((token, base64.b64encode(token).rstrip(b"="), base64.urlsafe_b64encode(token).rstrip(b"=")))
    return credential, tuple(set(secrets))


def redact(data: bytes, secrets: tuple[bytes, ...]) -> bytes:
    for secret in secrets:
        # Tiny synthetic tokens may be individual letters of the JSON field names.
        if len(secret) < 4:
            data = data.replace(b'"' + secret + b'"', b'"[redacted]"')
        else:
            data = data.replace(secret, b"[redacted]")
    return data


def export_directory(directory: str, record: Path) -> Path:
    export = Path(directory)
    if (export.is_symlink() or export.resolve().is_relative_to(record.resolve())
            or record.resolve().is_relative_to(export.resolve()) or export.exists() and any(export.iterdir())):
        raise RunnerError(Failure.RECORD_EXISTS)
    export.mkdir(parents=True, exist_ok=True)
    return export


def export_record(directory: str, record: Path, filename: str, result: dict, diff: bytes | None = None) -> None:
    export = export_directory(directory, record)
    if diff is not None:
        with (export / "patch.diff").open("xb") as patch:
            patch.write(diff)
    with (export / filename).open("x") as handle:
        json.dump(result, handle, sort_keys=True)


# Git ------------------------------------------------------------------------------------------------------


def git(*arguments: str, cwd: Path | None = None, check: bool = True, text: bool = True) -> subprocess.CompletedProcess:
    result = subprocess.run(["git", *arguments], cwd=cwd, capture_output=True, text=text,
                            env={"PATH": os.environ["PATH"], "GIT_CONFIG_GLOBAL": os.devnull,
                                 "GIT_CONFIG_NOSYSTEM": "1", "GIT_TERMINAL_PROMPT": "0"})
    if check and result.returncode != 0:
        raise RunnerError(Failure.CHECKOUT_FAILED, command=arguments[0], exit=result.returncode)
    return result


def fetch_base(repository_url: str, sha: str, path: Path) -> None:
    """A checkout holding the base commit alone: no remote, no later history, so the fix is not on disk."""
    if path.exists():
        raise RunnerError(Failure.CHECKOUT_FAILED, reason="path exists", path=str(path))
    git("init", "-q", str(path))
    git("fetch", "-q", "--depth", "1", "--no-tags", repository_url, sha, cwd=path)
    git("checkout", "-q", "--detach", "FETCH_HEAD", cwd=path)
    head = git("rev-parse", "HEAD", cwd=path).stdout.strip()
    if head != sha:
        raise RunnerError(Failure.CHECKOUT_FAILED, reason="head differs from base", head=head, base=sha)


def repository_url(base_url: str, repository: str) -> str:
    return f"{base_url.rstrip('/')}/{repository}.git"


def participant_patch(workspace: Path, base: str) -> tuple[bytes, str]:
    """Every change against the base, untracked files included, test sources excluded."""
    git("add", "-A", cwd=workspace)
    diff = git("diff", "--no-ext-diff", "--no-textconv", "--no-color", "--binary", "--cached", base, "--", ".",
               TEST_SOURCE_EXCLUSION, cwd=workspace, text=False).stdout
    stat = git("diff", "--no-ext-diff", "--no-textconv", "--cached", "--stat", base, cwd=workspace).stdout
    return diff, stat


# Episode --------------------------------------------------------------------------------------------------


def require_tool(name: str, search_path: str | None = None) -> str:
    found = shutil.which(name, path=search_path)
    if found is None:
        raise RunnerError(Failure.TOOL_MISSING, tool=name)
    return os.path.realpath(found)


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def manifest(root: Path, episode_path: str) -> dict:
    entries = {}
    for area in ("bin", "home"):
        for item in sorted((root / area).iterdir()):
            entries[f"{area}/{item.name}"] = (f"link:{os.readlink(item)}" if item.is_symlink()
                                              else f"sha256:{sha256(item)}")
    agent = {str(item.relative_to(root)): sha256(item)
             for item in sorted((root / "agent").rglob("*")) if item.is_file() and item.name != "auth.json"}
    return {"PATH": episode_path, "entries": entries, "agent": agent}


WARM_START_WAIT_MS = 3_600_000
WARM_START_ATTEMPTS = 3
KAST_LOG_FILES = 8
KAST_LOG_TAIL_BYTES = 65_536


# Directories under the Kast root that hold caches, indexes and runtimes rather than logs.
KAST_LOG_PRUNED = frozenset({"shared", "runtimes", "system", "tmp", "jbr", "lib", "plugins", "share"})


def kast_logs(real_home: Path, record: Path, since: float) -> list[str]:
    """Copies the tails of Kast logs written during the episode: the service's typed stage observations and the
    Host's own logs in each container, which say why a launch or an import failed. The installation keeps its state
    under kast/ and the workspace containers under kast-workspaces/."""
    share = real_home / ".local" / "share"
    found = []
    for root in (share / "kast", share / "kast-workspaces"):
        for directory, children, files in os.walk(root):
            children[:] = [child for child in children if child not in KAST_LOG_PRUNED]
            found += [Path(directory) / file for file in files if file.endswith(".log")]
    logs = sorted((path for path in found if path.is_file() and path.stat().st_mtime >= since),
                  key=lambda path: path.stat().st_mtime, reverse=True)[:KAST_LOG_FILES]
    copied = []
    for path in logs:
        name = "kast-log-" + "-".join(path.relative_to(share).parts)
        with path.open("rb") as source:
            source.seek(max(0, path.stat().st_size - KAST_LOG_TAIL_BYTES))
            (record / name).write_bytes(source.read(KAST_LOG_TAIL_BYTES))
        copied.append(name)
    return copied


def host_facts() -> dict:
    memory = None
    if hasattr(os, "sysconf") and "SC_PHYS_PAGES" in os.sysconf_names:
        memory = os.sysconf("SC_PHYS_PAGES") * os.sysconf("SC_PAGE_SIZE")
    return {"platform": sys.platform, "machine": os.uname().machine, "cpus": os.cpu_count(), "memory_bytes": memory}


def run_bounded(command: list[str], cwd: Path, env: dict, stdout: Path, stderr: Path, timeout: int) -> tuple[int | None, bool]:
    with open(stdout, "wb") as out, open(stderr, "wb") as err:
        process = subprocess.Popen(command, cwd=cwd, env=env, stdout=out, stderr=err, start_new_session=True)
        try:
            return process.wait(timeout=timeout), False
        except subprocess.TimeoutExpired:
            for sig, grace in ((signal.SIGTERM, 15), (signal.SIGKILL, 15)):
                try:
                    os.killpg(process.pid, sig)
                except ProcessLookupError:
                    break
                try:
                    process.wait(timeout=grace)
                    break
                except subprocess.TimeoutExpired:
                    continue
            return process.returncode, True


def configure_campaign(agent: Path) -> None:
    """Keep installed Pi packages and tool selection. No retries or extra paid cache-warming requests."""
    path = agent / "settings.json"
    if path.is_symlink():
        raise RunnerError(Failure.RECORD_MALFORMED)
    try:
        settings = json.loads(path.read_text()) if path.exists() else {}
    except (ValueError, RecursionError):
        raise RunnerError(Failure.RECORD_MALFORMED) from None
    if not isinstance(settings, dict):
        raise RunnerError(Failure.RECORD_MALFORMED)
    # Pi 1.7 retries a truncated response after overflow compaction independently of retry.enabled.
    # Its automatic WebSocket fallback also retries requests before the first streamed event.
    settings.update(retry={"enabled": False, "maxRetries": 0, "provider": {"maxRetries": 0}},
                    cacheWarming="off", compaction={"enabled": False}, transport="sse")
    path.write_text(json.dumps(settings))


def episode(args: argparse.Namespace) -> dict:
    task = validate_public(json.loads(Path(args.task_json).read_text()))
    if args.arm not in ARMS:
        raise RunnerError(Failure.INVALID_ARGUMENT, field="arm", value=args.arm)
    if not all(SAFE_NAME.fullmatch(value) for value in (args.model, args.run, args.thinking)) or args.timeout_seconds < 1:
        raise RunnerError(Failure.INVALID_ARGUMENT, field="model, run, thinking or timeout")
    record = Path(args.record)
    if record.exists() and any(record.iterdir()):
        raise RunnerError(Failure.RECORD_EXISTS, record=str(record))
    credential, secrets = read_credential(args)
    java_home = Path(args.java_home)
    if not (java_home / "bin" / "java").is_file():
        raise RunnerError(Failure.TOOL_MISSING, tool="java", java_home=str(java_home))
    tools = {name: require_tool(name) for name in split_list(args.tools)}
    pi = require_tool(args.pi)
    kast = require_tool(args.kast) if args.arm == "kast" else None

    real_home = Path.home()
    record.mkdir(mode=0o700, parents=True, exist_ok=True)
    phases = {}
    started = time.monotonic()
    wall_started = time.time()
    root = Path(tempfile.mkdtemp(prefix="ep-", dir=args.root_parent))
    for area in ("home", "agent", "sessions", "bin"):
        (root / area).mkdir()
    workspace = root / task["workspace_name"]
    fetch_base(repository_url(args.git_base_url, task["repository"]), task["base"], workspace)

    for name, target in tools.items():
        (root / "bin" / name).symlink_to(target)
    (root / "bin" / "pi").symlink_to(pi)
    for name in split_list(args.share_home) if args.share_home else []:
        if (real_home / name).exists():
            (root / "home" / name).symlink_to(real_home / name)
    if kast is not None:
        wrapper = root / "bin" / "kast"
        # Pi runs with an empty home; Kast keeps the real one, where it is installed.
        wrapper.write_text(f'#!/bin/sh\nHOME={shlex.quote(str(real_home))} exec {shlex.quote(kast)} "$@"\n')
        wrapper.chmod(0o755)
    episode_path = os.pathsep.join([str(root / "bin"), str(java_home / "bin"), "/usr/bin", "/bin", "/usr/sbin", "/sbin"])
    gradle_home = args.gradle_user_home or os.environ.get("GRADLE_USER_HOME") or str(real_home / ".gradle")
    # A developer's machine already has its Gradle home; a fresh VM gets it only from the first Gradle run, and Kast
    # rejects a configured Gradle home that does not exist (c5149b lost every query to that).
    Path(gradle_home).mkdir(parents=True, exist_ok=True)
    auth = root / "agent" / "auth.json"
    phases["preparation_seconds"] = round(time.monotonic() - started, 1)

    status, timed_out = None, False
    try:
        version = subprocess.run([pi, "--version"], capture_output=True, text=True,
                                 env={"PATH": episode_path, "HOME": str(root / "home")})
        if version.returncode or not re.fullmatch(r"\d+\.\d+\.\d+(?:-test)?", version.stdout.strip()):
            raise RunnerError(Failure.TOOL_MISSING, tool="pi")
        if kast is not None:
            mark = time.monotonic()
            # The arms differ only by the kast command: Kast ships no MCP server and no codemode tool.
            install = subprocess.run([kast, "agent", "install", "pi"], capture_output=True, text=True,
                                     env={"HOME": str(real_home), "PATH": episode_path, "PI_CODING_AGENT_DIR": str(root / "agent")})
            (record / "kast-agent-install.log").write_text(install.stdout + "\n--- stderr ---\n" + install.stderr)
            phases["kast_agent_install_seconds"] = round(time.monotonic() - mark, 1)
            if install.returncode != 0:
                raise RunnerError(Failure.KAST_AGENT_INSTALL_FAILED, exit=install.returncode)
            # Warm start: one query trusts and prepares the Host before the agent starts, as a developer's IDE already
            # has. Its time is recorded apart from the episode and costs the agent no tokens; its outcome is recorded.
            # The Host abandons an import after a fixed 17 minutes, which spring and kestra exceed on a 2-CPU runner
            # (c5150b, c5151). A failed attempt is retried: the dependencies it downloaded stay in the Gradle home.
            # Exit 3 is a typed refusal, such as a Maven build out of scope, so it is not retried.
            mark = time.monotonic()
            attempts = []
            for _ in range(WARM_START_ATTEMPTS):
                warm = subprocess.run([kast, "query", "--name", "WarmStartProbe", "--kind", "class", "--fields",
                                       "name", "--json"], cwd=workspace, capture_output=True, text=True,
                                      env={"HOME": str(real_home), "PATH": episode_path, "JAVA_HOME": str(java_home),
                                           "GRADLE_USER_HOME": gradle_home,
                                           "KAST_WORKSPACE_PREPARATION_WAIT": str(WARM_START_WAIT_MS)})
                attempts.append(warm.returncode)
                with (record / "kast-prewarm.json").open("a") as log:
                    log.write(warm.stdout + "\n--- stderr ---\n" + warm.stderr + "\n")
                if warm.returncode in (0, 3):
                    break
            phases["kast_prewarm_seconds"] = round(time.monotonic() - mark, 1)
            phases["kast_prewarm_exit"] = warm.returncode
            phases["kast_prewarm_attempts"] = attempts
        if args.export:
            configure_campaign(root / "agent")
        listing = subprocess.run([pi, "--agent-dir", str(root / "agent"), "list"], capture_output=True, text=True,
                                 env={"HOME": str(root / "home"), "PATH": episode_path})
        (record / "pi-list.txt").write_text(listing.stdout + listing.stderr)
        (record / "manifest.json").write_text(json.dumps(manifest(root, episode_path), indent=1, sort_keys=True))

        env = {"HOME": str(root / "home"), "PATH": episode_path, "JAVA_HOME": str(java_home),
               "GRADLE_USER_HOME": gradle_home, "TERM": "dumb", "LANG": args.lang,
               "PI_CODING_AGENT_DIR": str(root / "agent"), "PI_CODING_AGENT_SESSION_DIR": str(root / "sessions")}
        # Ignore trust-gated project .pi settings. Pi still loads repository AGENTS.md and CLAUDE.md.
        isolation = ["--no-approve", "--offline"] if args.export else []
        command = [pi, *isolation, "--agent-dir", str(root / "agent"), "--session-dir", str(root / "sessions"),
                   "--print", "--mode", "json", "--model", f"{args.provider}/{args.model}",
                   "--thinking", args.thinking, task["prompt"]]
        # An import may have consumed the remaining lifetime. Recheck before exposing even the access token.
        if args.provider == CREDENTIAL_PROVIDER:
            project_provider(credential, args.provider, time.time(),
                             max(args.timeout_seconds, args.credential_margin_seconds))
        write_private(auth, json.dumps(credential))
        mark = time.monotonic()
        status, timed_out = run_bounded(command, workspace, env, record / "events.jsonl", record / "pi-stderr.log",
                                        args.timeout_seconds)
        phases["participant_seconds"] = round(time.monotonic() - mark, 1)
    finally:
        auth.unlink(missing_ok=True)
        if kast is not None:
            subprocess.run([kast, "stop", "--workspace", str(workspace)], capture_output=True,
                           env={"HOME": str(real_home), "PATH": episode_path})
            phases["kast_logs"] = kast_logs(real_home, record, wall_started - 1)

    diff, stat = participant_patch(workspace, task["base"])
    unsafe = redact(diff, secrets) != diff
    binary = b"\nGIT binary patch\n" in diff
    if unsafe or binary:
        diff = b""
    (record / "patch.diff").write_bytes(diff)
    (record / "patch-stat.txt").write_bytes(redact(stat.encode(), secrets))
    trace, stderr = (record / "events.jsonl"), (record / "pi-stderr.log")
    for path in (trace, stderr):
        path.write_bytes(redact(path.read_bytes(), secrets))
    evidence = summarize_trace(trace.read_text(errors="replace"), args.arm, provider=args.provider,
                               model=args.model, thinking=args.thinking, stderr=stderr.read_text(errors="replace"),
                               levels=session_levels(root / "sessions"), campaign=bool(args.export))
    if unsafe or binary:
        evidence["failure_reason"] = (Failure.CREDENTIAL_LEAK if unsafe else Failure.PATCH_FAILED).value
    elif not evidence["quota_exhausted"] and (timed_out or status != 0):
        evidence["failure_reason"] = (Failure.TIMEOUT if timed_out else Failure.PI_FAILED).value
    if args.kast_install_receipt and Path(args.kast_install_receipt).is_file():
        shutil.copyfile(args.kast_install_receipt, record / "kast-install.json")
    result = EpisodeRecord(task=task["id"], arm=args.arm, provider=args.provider, model=args.model,
                           thinking=args.thinking, run=args.run, pi_exit=status, timed_out=timed_out,
                           pi_version=version.stdout.strip(), patch_bytes=len(diff), **evidence,
                           participant_seconds=phases["participant_seconds"], patch_sha256=sha256(record / "patch.diff"))
    local = {**result, "phases": phases, "host": host_facts()}
    (record / "episode.json").write_text(json.dumps(local, indent=1, sort_keys=True))
    if not args.keep_root:
        shutil.rmtree(root, ignore_errors=True)
    if args.export:
        export_record(args.export, record, "episode.json", result, diff)
        return result
    return local


# Grade ----------------------------------------------------------------------------------------------------


class GradeRecord(TypedDict):
    task: str
    exit: int | None
    patch_bytes: int
    patch_sha256: str
    patch_applied: bool
    timed_out: bool
    ran: int
    failed: int
    verified: bool


def checked_path(root: Path, relative: str) -> Path:
    """Reject even links into the checkout. A patch cannot choose where the verifier writes."""
    if not inside_root(relative):
        raise RunnerError(Failure.RECORD_MALFORMED)
    path = root
    for part in Path(relative).parts:
        path /= part
        if path.is_symlink():
            raise RunnerError(Failure.RECORD_MALFORMED)
    return path


def reports(root: Path, pattern: str) -> list[Path]:
    if not inside_root(pattern):
        raise RunnerError(Failure.RECORD_MALFORMED)
    paths = sorted(root.glob(pattern))
    for report in paths:
        checked_path(root, str(report.relative_to(root)))
        if not report.is_file() or report.stat().st_nlink != 1:
            raise RunnerError(Failure.RECORD_MALFORMED)
    return paths


def junit_cases(root: Path, pattern: str) -> dict[str, str]:
    cases = {}
    for report in reports(root, pattern):
        try:
            suite = ElementTree.parse(report).getroot()
        except ElementTree.ParseError:
            raise RunnerError(Failure.RECORD_MALFORMED) from None
        for case in suite.iter("testcase"):
            name = f'{case.get("classname")}.{case.get("name")}'
            if any(child.tag == "skipped" for child in case):
                cases[name] = "skipped"
            elif any(child.tag in ("failure", "error") for child in case):
                cases[name] = "failed"
            else:
                cases[name] = "passed"
    return cases


def verdict(task: dict, applied: bool, cases: dict[str, str], timed_out: bool) -> dict:
    hidden = {name: outcome for name, outcome in cases.items()
              if any(name.startswith((prefix + ".", prefix + "$")) for prefix in task["hidden_classes"])}
    ran = sum(1 for outcome in hidden.values() if outcome != "skipped")
    failed = sum(1 for outcome in hidden.values() if outcome == "failed")
    verified = applied and not timed_out and ran >= task["minimum_tests"] and failed == 0
    return {"patch_applied": applied, "timed_out": timed_out, "ran": ran, "failed": failed,
            "verified": verified, "hidden_cases": hidden}


def grade(args: argparse.Namespace) -> dict:
    tasks = load_tasks(Path(args.tasks))
    if args.task_id not in tasks:
        raise RunnerError(Failure.TASK_UNKNOWN, task=args.task_id)
    task = tasks[args.task_id]
    record = Path(args.record)
    if record.exists() and any(record.iterdir()):
        raise RunnerError(Failure.RECORD_EXISTS, record=str(record))
    record.mkdir(parents=True, exist_ok=True)
    patch = Path(args.patch)
    if not patch.is_file() or patch.is_symlink():
        raise RunnerError(Failure.RECORD_MALFORMED, reason="patch missing", path=str(patch))
    java_home = Path(args.java_home)
    if not (java_home / "bin" / "java").is_file():
        raise RunnerError(Failure.TOOL_MISSING, tool="java", java_home=str(java_home))
    digest, size = sha256(patch), patch.stat().st_size
    hidden_root = Path(args.hidden_root)
    sources = {}
    for source, target in task["hidden"].items():
        if not checked_path(hidden_root, source).is_file():
            raise RunnerError(Failure.HIDDEN_TEST_MISSING, source=source)
        sources[source] = target

    checkout = Path(args.work) / task["workspace_name"]
    fetch_base(repository_url(args.git_base_url, task["repository"]), task["base"], checkout)
    applied = True
    if size:
        applied = git("apply", "--index", str(patch.resolve()), cwd=checkout, check=False).returncode == 0
        if applied:
            changed = git("diff", "--cached", "--no-renames", "--name-only", "-z", cwd=checkout).stdout.split("\0")
            launcher = str(Path(task["grade_command"][0]))
            if any(name == launcher or "/src/test/" in "/" + name for name in changed):
                raise RunnerError(Failure.PATCH_FAILED)
    cases, timed_out, exit_status = {}, False, None
    if applied:
        # Only the new command's evidence counts, even if a patch added a convincing report.
        for report in reports(checkout, task["test_results_glob"]):
            report.unlink()
        for source, target in sources.items():
            destination = checked_path(checkout, target)
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(hidden_root / source, destination)
        # A Gradle daemon can still write here after the command ends. A leftover file must not lose the grade.
        with tempfile.TemporaryDirectory(prefix="grader-", dir=args.work, ignore_cleanup_errors=True) as home:
            env = {"HOME": str(Path(home).resolve()), "JAVA_HOME": str(java_home), "LANG": "C.UTF-8",
                   "PATH": os.pathsep.join((str(java_home / "bin"), "/usr/local/bin", "/usr/bin", "/bin"))}
            exit_status, timed_out = run_bounded(task["grade_command"], checkout, env, record / "grade.log",
                                                 record / "grade-stderr.log", task.get("timeout_seconds", args.timeout_seconds))
        cases = junit_cases(checkout, task["test_results_glob"])
    score = verdict(task, applied, cases, timed_out)
    cases = score.pop("hidden_cases")
    result = GradeRecord(task=task["id"], exit=exit_status, patch_bytes=size, patch_sha256=digest, **score)
    local = {**result, "hidden_cases": cases}
    (record / "grade.json").write_text(json.dumps(local, indent=1, sort_keys=True))
    if getattr(args, "export", None):
        export_record(args.export, record, "grade.json", result)
        return result
    return local


# Summary --------------------------------------------------------------------------------------------------

KAST_SEMANTIC = re.compile(
    r"\bkast (find|recipe|query|diagnostic|source|symbols|callers|callees|uses|implementations|references|diagnostics|walk|affected|impact|check)\b")


QUOTA = re.compile(
    r"\b429\b|rate[ _-]?limit|quota[ _-]?(?:exceeded|exhausted)|insufficient_quota|usage[ _-]?limit"
    r"|usage_not_included|too many requests|out of budget|credit balance is too low|rate increased too quickly",
    re.IGNORECASE,
)


class TraceEvidence(TypedDict):
    calls: int
    missing_usage: int
    total_tokens: int
    input_tokens: int
    output_tokens: int
    input_plus_output: int
    cache_read: int
    cache_write: int
    reasoning_tokens: int | None
    tool_calls: int
    kast_tool_calls: int
    kast_semantic_calls: int
    kast_hook: bool
    source_leak: bool
    provider_ok: bool
    observed_provider: str | None
    model_ok: bool | None
    observed_model: str | None
    thinking_ok: bool | None
    thinking_source: str | None
    quota_exhausted: bool
    failure_reason: str | None


class EpisodeRecord(TraceEvidence):
    task: str
    arm: str
    provider: str
    model: str
    thinking: str
    run: str
    pi_exit: int | None
    timed_out: bool
    pi_version: str
    patch_bytes: int
    patch_sha256: str
    participant_seconds: float


def session_levels(sessions: Path) -> tuple[str, ...]:
    """Pi may record a thinking-level change only in the session journal."""
    levels = []
    for path in sessions.rglob("*.jsonl"):
        if not path.is_file() or path.is_symlink():
            continue
        with path.open(errors="replace") as journal:
            for line in journal:
                try:
                    entry = json.loads(line)
                except (ValueError, RecursionError):
                    raise RunnerError(Failure.INVALID_TRACE) from None
                if isinstance(entry, dict) and entry.get("type") == "thinking_level_change":
                    levels.append(entry.get("thinkingLevel"))
    return tuple(levels)


def valid_usage(usage: object) -> bool:
    if not isinstance(usage, dict):
        return False
    fields = ("input", "output", "totalTokens", "cacheRead", "cacheWrite", "reasoning", "reasoningTokens")
    return (all(type(usage.get(key, 0)) is int and 0 <= usage.get(key, 0) < 2**53 for key in fields)
            and usage.get("totalTokens", 0) > 0)


def summarize_trace(trace: str, arm: str, *, provider: str = CREDENTIAL_PROVIDER, model: str | None = None,
                    thinking: str | None = None, stderr: str = "", levels: tuple[str, ...] = (),
                    campaign: bool = False) -> TraceEvidence:
    """Only expose matches against trusted inputs. Pi text, errors and arbitrary model names stay local."""
    usage, missing, tool_calls, kast_calls, semantic = [], 0, 0, 0, 0
    providers, models, observed_levels = [], [], list(levels)
    quota = bool(QUOTA.search(stderr))
    malformed = failed = settled = False
    last_stop = None
    # Pi frames its stream with LF. Unicode paragraph separators are legal in message text.
    for line in trace.split("\n"):
        if not line.strip():
            continue
        try:
            event = json.loads(line)
        except (ValueError, RecursionError):
            malformed = True
            continue
        if not isinstance(event, dict):
            malformed = True
            continue
        kind = event.get("type")
        if kind == "thinking_level_change":
            observed_levels.append(event.get("thinkingLevel"))
        if kind == "thinking_level_changed":
            observed_levels.append(event.get("level"))
        if kind in ("error", "auto_retry_start", "auto_retry_end", "compaction_end", "summarization_retry_scheduled"):
            quota |= any(QUOTA.search(str(event.get(key, ""))) for key in ("errorMessage", "error", "finalError"))
            failed |= kind == "error" or campaign
        if kind == "agent_settled":
            settled = event.get("aborted") is False
            failed |= not settled
        if kind in ("agent_start", "message_start", "message_end"):
            settled = False
        if kind == "agent_end" and event.get("willRetry") is True and campaign:
            failed = True
        if kind != "message_end":
            continue
        message = event.get("message")
        if not isinstance(message, dict):
            malformed = True
            continue
        if message.get("role") != "assistant":
            continue
        providers.append(message.get("provider"))
        models.append(message.get("model"))
        if "responseModel" in message:
            models.append(message["responseModel"])
        for key in ("thinkingLevel", "providerThinkingLevel", "reasoningEffort"):
            if key in message:
                observed_levels.append(message[key])
        quota |= bool(QUOTA.search(str(message.get("errorMessage", ""))))
        last_stop = message.get("stopReason")
        failed |= last_stop in ("error", "aborted") or campaign and last_stop not in ("stop", "toolUse")
        receipt = message.get("usage")
        if not valid_usage(receipt) or (model and not {"input", "output", "totalTokens"}.issubset(receipt)):
            missing += 1
        else:
            usage.append(receipt)
        content = message.get("content", [])
        if not isinstance(content, list):
            malformed = True
            continue
        for part in content:
            if isinstance(part, dict) and part.get("type") == "toolCall":
                tool_calls += 1
                arguments = json.dumps(part.get("arguments", {}))
                if re.search(r"\bkast\b", arguments) or str(part.get("name", "")).startswith("mcp__kast"):
                    kast_calls += 1
                if KAST_SEMANTIC.search(arguments) or str(part.get("name", "")).startswith("mcp__kast__"):
                    semantic += 1
    provider_ok = bool(providers) and all(value == provider for value in providers)
    model_ok = (bool(models) and all(value == model for value in models)) if model else None
    thinking_ok = all(value == thinking for value in observed_levels) if thinking else None
    if campaign:
        # Print mode can return zero even after a truncated, aborted or incomplete response.
        failed |= not settled or last_stop != "stop"
        thinking_ok = bool(observed_levels) and thinking_ok
    source_leak = arm == "source" and re.search(r"kast", trace, re.IGNORECASE) is not None
    failures = (
        (quota, Failure.QUOTA_EXHAUSTED), (malformed, Failure.INVALID_TRACE),
        (failed, Failure.PI_FAILED), (not provider_ok, Failure.PROVIDER_MISMATCH),
        (model_ok is False, Failure.MODEL_MISMATCH), (thinking_ok is False, Failure.THINKING_MISMATCH),
        (missing or not usage, Failure.MISSING_USAGE), (source_leak, Failure.SOURCE_LEAK),
    )
    inputs = sum(u.get("input", 0) for u in usage)
    outputs = sum(u.get("output", 0) for u in usage)
    # Pi 1.7 includes reasoning in output. Never add this breakdown back into the total.
    reasoning = [u.get("reasoning", u.get("reasoningTokens")) for u in usage
                 if "reasoning" in u or "reasoningTokens" in u]
    return TraceEvidence(
        calls=len(usage), missing_usage=missing, total_tokens=sum(u.get("totalTokens", 0) for u in usage),
        input_tokens=inputs, output_tokens=outputs, input_plus_output=inputs + outputs,
        cache_read=sum(u.get("cacheRead", 0) for u in usage), cache_write=sum(u.get("cacheWrite", 0) for u in usage),
        reasoning_tokens=sum(reasoning) if reasoning else None,
        tool_calls=tool_calls, kast_tool_calls=kast_calls, kast_semantic_calls=semantic,
        provider_ok=provider_ok, observed_provider=provider if provider_ok else None,
        model_ok=model_ok, observed_model=model if model_ok else None, thinking_ok=thinking_ok,
        thinking_source=("trace" if observed_levels else "argument") if thinking else None,
        kast_hook='"kast-session-start"' in trace, source_leak=source_leak, quota_exhausted=quota,
        failure_reason=next((failure.value for condition, failure in failures if condition), None),
    )


def summarize(episodes: Path, grades: Path) -> list[dict]:
    rows = []
    for record in sorted(path for path in episodes.iterdir() if path.is_dir()):
        identity = record.name.removeprefix("episode-")
        episode_file = record / "episode.json"
        if not episode_file.is_file():
            rows.append({"id": identity, "status": Failure.RECORD_MALFORMED.value, "reason": "episode.json missing"})
            continue
        result = json.loads(episode_file.read_text())
        provider = result.get("provider", CREDENTIAL_PROVIDER)
        if TraceEvidence.__required_keys__.issubset(result):
            evidence = {key: result[key] for key in TraceEvidence.__required_keys__}
        else:
            trace = (record / "events.jsonl").read_text() if (record / "events.jsonl").is_file() else ""
            evidence = summarize_trace(trace, result["arm"], provider=provider, model=result["model"],
                                       thinking=result.get("thinking"))
        grade_file = grades / f"grade-{identity}" / "grade.json"
        graded = json.loads(grade_file.read_text()) if grade_file.is_file() else {}
        if not evidence["failure_reason"]:
            if result["timed_out"] or result["pi_exit"] != 0:
                evidence["failure_reason"] = (Failure.TIMEOUT if result["timed_out"] else Failure.PI_FAILED).value
            elif (graded.get("task") != result["task"] or graded.get("patch_sha256") != result.get("patch_sha256")
                  or type(graded.get("verified")) is not bool):
                evidence["failure_reason"] = Failure.RECORD_MALFORMED.value
        duration = result.get("participant_seconds", result.get("phases", {}).get("participant_seconds"))
        rows.append({"id": identity, "task": result["task"], "arm": result["arm"], "model": result["model"],
                     "run": result["run"], "pi_exit": result["pi_exit"], "timed_out": result["timed_out"],
                     "provider": provider, "thinking": result.get("thinking"), "participant_seconds": duration,
                     "verified": None if evidence["failure_reason"] else graded["verified"],
                     "ran": graded.get("ran"), "failed": graded.get("failed"), **evidence})
    return rows


def markdown(rows: list[dict]) -> str:
    columns = ("task", "arm", "provider", "model", "run", "verified", "total_tokens", "participant_seconds",
               "kast_semantic_calls", "provider_ok", "model_ok", "source_leak", "failure_reason")
    lines = ["| " + " | ".join(columns) + " |", "|" + "---|" * len(columns)]
    for row in rows:
        lines.append("| " + " | ".join(str(row.get(column, row.get("status", ""))) for column in columns) + " |")
    return "\n".join(lines) + "\n"


# Command line ---------------------------------------------------------------------------------------------


def parser() -> argparse.ArgumentParser:
    top = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = top.add_subparsers(dest="command", required=True)

    p = commands.add_parser("plan")
    p.add_argument("--tasks", required=True)
    p.add_argument("--receipts", required=True)
    p.add_argument("--select", default="all")
    p.add_argument("--arms", default="source,kast")
    p.add_argument("--models", required=True)
    p.add_argument("--runs", type=int, default=1)
    p.add_argument("--campaign", required=True)

    e = commands.add_parser("episode")
    e.add_argument("--task-json", required=True)
    e.add_argument("--arm", required=True)
    e.add_argument("--model", required=True)
    e.add_argument("--provider", choices=PROVIDERS, default=CREDENTIAL_PROVIDER)
    e.add_argument("--export", help="separate upload directory for episode.json and patch.diff")
    e.add_argument("--run", required=True)
    e.add_argument("--record", required=True)
    e.add_argument("--java-home", required=True)
    e.add_argument("--credential", required=True)
    e.add_argument("--consume-credential", action="store_true")
    e.add_argument("--credential-margin-seconds", type=int, default=MIN_LIFETIME_SECONDS)
    e.add_argument("--pi", default="pi")
    e.add_argument("--kast", default="kast")
    e.add_argument("--kast-install-receipt")
    e.add_argument("--tools", default=DEFAULT_TOOLS)
    e.add_argument("--share-home", default=".m2")
    e.add_argument("--gradle-user-home")
    e.add_argument("--root-parent")
    e.add_argument("--git-base-url", default="https://github.com")
    e.add_argument("--thinking", default="low")
    e.add_argument("--lang", default="C.UTF-8")
    e.add_argument("--timeout-seconds", type=int, default=2400)
    e.add_argument("--keep-root", action="store_true")

    g = commands.add_parser("grade")
    g.add_argument("--tasks", required=True)
    g.add_argument("--task-id", required=True)
    g.add_argument("--hidden-root", required=True)
    g.add_argument("--patch", required=True)
    g.add_argument("--java-home", required=True)
    g.add_argument("--work", required=True)
    g.add_argument("--record", required=True)
    g.add_argument("--export", help="separate upload directory for grade.json without hidden test names")
    g.add_argument("--git-base-url", default="https://github.com")
    g.add_argument("--timeout-seconds", type=int, default=3600)

    s = commands.add_parser("summarize")
    s.add_argument("--episodes", required=True)
    s.add_argument("--grades", required=True)
    s.add_argument("--markdown")
    return top


def main(argv: list[str] | None = None) -> int:
    args = parser().parse_args(argv)
    try:
        if args.command == "plan":
            output = plan(load_tasks(Path(args.tasks)), Path(args.receipts), args.select, split_list(args.arms),
                          split_list(args.models), args.runs, args.campaign)
            print(json.dumps(output, separators=(",", ":")))
        elif args.command == "episode":
            print(json.dumps(episode(args), sort_keys=True))
        elif args.command == "grade":
            result = grade(args)
            print(json.dumps({key: value for key, value in result.items() if key != "hidden_cases"}, sort_keys=True))
        else:
            rows = summarize(Path(args.episodes), Path(args.grades))
            for row in rows:
                print(json.dumps(row, sort_keys=True))
            if args.markdown:
                Path(args.markdown).write_text(markdown(rows))
    except RunnerError as error:
        print(error.as_json(), file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
