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
import enum
import glob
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
from dataclasses import asdict, dataclass
from pathlib import Path

ARMS = ("source", "kast")
PUBLIC_FIELDS = ("id", "repository", "workspace_name", "base", "prompt", "java_version")
DEVICE_BOUND_FIELDS = ("java_home",)
DEFAULT_TOOLS = "git,rg,fd,jq,python3,node"
GITHUB_MATRIX_LIMIT = 256
CREDENTIAL_PROVIDER = "openai-codex"
PROVIDERS = (CREDENTIAL_PROVIDER, "anthropic")
MINIMUM_LIFETIME = 2 * 3600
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
        "id": lambda v: isinstance(v, str) and SAFE_NAME.match(v),
        "repository": lambda v: isinstance(v, str) and REPOSITORY.match(v),
        "workspace_name": lambda v: isinstance(v, str) and SAFE_NAME.match(v),
        "base": lambda v: isinstance(v, str) and COMMIT.match(v),
        "prompt": lambda v: isinstance(v, str) and v.strip(),
        "java_version": lambda v: isinstance(v, int) and not isinstance(v, bool) and v > 0,
    }
    for field, check in checks.items():
        if not check(task.get(field)):
            raise RunnerError(Failure.TASK_MALFORMED, task=task.get("id"), field=field)
    return {field: task[field] for field in PUBLIC_FIELDS}


def validate_task(task: dict) -> dict:
    validate_public(task)
    checks = {
        "hidden": lambda v: isinstance(v, dict) and v and all(isinstance(k, str) and isinstance(t, str) for k, t in v.items()),
        "hidden_classes": lambda v: isinstance(v, list) and v and all(isinstance(c, str) and c for c in v),
        "grade_command": lambda v: isinstance(v, list) and v and all(isinstance(c, str) for c in v),
        "test_results_glob": lambda v: isinstance(v, str) and v,
        "minimum_tests": lambda v: isinstance(v, int) and not isinstance(v, bool) and v >= 1,
    }
    for field, check in checks.items():
        if not check(task.get(field)):
            raise RunnerError(Failure.TASK_MALFORMED, task=task.get("id"), field=field)
    for target in task["hidden"].values():
        if os.path.isabs(target) or ".." in Path(target).parts:
            raise RunnerError(Failure.TASK_MALFORMED, task=task["id"], field="hidden", target=target)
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
         campaign: str) -> dict:
    include = plan_entries(tasks, receipts, select, arms, models, runs, campaign)
    if len(include) > GITHUB_MATRIX_LIMIT:
        raise RunnerError(Failure.MATRIX_TOO_LARGE, entries=len(include), limit=GITHUB_MATRIX_LIMIT)
    return {"include": include}


def plan_entries(tasks: dict[str, dict], receipts: Path, select: str, arms: list[str], models: list[str],
                 runs: int, campaign: str) -> list[dict]:
    """The full public plan, before any limit on an individual execution matrix."""
    if not SAFE_NAME.fullmatch(campaign):
        raise RunnerError(Failure.INVALID_ARGUMENT, field="campaign", value=campaign)
    if not arms or any(arm not in ARMS for arm in arms):
        raise RunnerError(Failure.INVALID_ARGUMENT, field="arms", value=arms)
    if not models or any(not SAFE_NAME.match(model) for model in models):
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
    return include


# Credential -----------------------------------------------------------------------------------------------


def admit(document: object, provider: str, now_seconds: float, budget_seconds: int) -> dict:
    """Check at planning and again before work. Return only this participant's credential."""
    if provider == CREDENTIAL_PROVIDER:
        return project_credential(document, now_seconds, max(MINIMUM_LIFETIME, budget_seconds))
    if provider != "anthropic":
        raise RunnerError(Failure.INVALID_ARGUMENT, field="provider")
    entry = document.get(provider) if isinstance(document, dict) else None
    if not isinstance(entry, dict) or entry.get("type") != "api_key":
        raise RunnerError(Failure.CREDENTIAL_MALFORMED)
    key = entry.get("key")
    if not isinstance(key, str) or not key.strip() or key.startswith("!") or key != key.strip():
        raise RunnerError(Failure.CREDENTIAL_MALFORMED)
    return {provider: {"type": "api_key", "key": key}}


def project_credential(document: object, now_seconds: float, margin_seconds: int) -> dict:
    """Only what one episode needs to call the provider. The refresh token never leaves its owner."""
    entry = document.get(CREDENTIAL_PROVIDER) if isinstance(document, dict) else None
    if not isinstance(entry, dict):
        # Only recognize known file markers. Arbitrary keys can themselves contain secrets.
        markers = {"auth_mode", "tokens", "last_refresh"}
        keys = sorted(markers.intersection(document)) if isinstance(document, dict) else []
        raise RunnerError(Failure.CREDENTIAL_MALFORMED, reason=f"no {CREDENTIAL_PROVIDER} entry", top_level_keys=keys)
    for field, kind in (("type", str), ("access", str), ("accountId", str), ("expires", int)):
        value = entry.get(field)
        if not isinstance(value, kind) or isinstance(value, bool) or value == "":
            raise RunnerError(Failure.CREDENTIAL_MALFORMED, field=field)
    if entry["type"] != "oauth" or not entry["access"].strip() or not 0 < entry["expires"] < 10**15:
        raise RunnerError(Failure.CREDENTIAL_MALFORMED)
    remaining = entry["expires"] / 1000 - now_seconds
    if remaining < margin_seconds:
        raise RunnerError(Failure.CREDENTIAL_EXPIRES_TOO_SOON, remaining_seconds=int(remaining),
                          required_seconds=margin_seconds)
    projected = {field: entry[field] for field in ("type", "access", "accountId", "expires")}
    projected["refresh"] = ""
    return {CREDENTIAL_PROVIDER: projected}


def write_private(path: Path, text: str) -> None:
    with open(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as handle:
        handle.write(text)


# Git ------------------------------------------------------------------------------------------------------


def git(*arguments: str, cwd: Path | None = None, check: bool = True, text: bool = True) -> subprocess.CompletedProcess:
    result = subprocess.run(["git", *arguments], cwd=cwd, capture_output=True, text=text)
    if check and result.returncode != 0:
        stderr = result.stderr if text else result.stderr.decode(errors="replace")
        raise RunnerError(Failure.CHECKOUT_FAILED, command=["git", *arguments[:2]], stderr=stderr[-2000:])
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
    diff = git("diff", "--no-ext-diff", "--no-color", "--binary", "--cached", base, "--", ".",
               TEST_SOURCE_EXCLUSION, cwd=workspace, text=False).stdout
    stat = git("diff", "--no-ext-diff", "--cached", "--stat", base, cwd=workspace).stdout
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


def episode(args: argparse.Namespace) -> dict:
    task = validate_public(json.loads(Path(args.task_json).read_text()))
    if args.arm not in ARMS:
        raise RunnerError(Failure.INVALID_ARGUMENT, field="arm", value=args.arm)
    if not SAFE_NAME.match(args.model) or not SAFE_NAME.match(args.run):
        raise RunnerError(Failure.INVALID_ARGUMENT, field="model or run")
    record = Path(args.record)
    if record.exists() and any(record.iterdir()):
        raise RunnerError(Failure.RECORD_EXISTS, record=str(record))
    java_home = Path(args.java_home)
    if not (java_home / "bin" / "java").is_file():
        raise RunnerError(Failure.TOOL_MISSING, tool="java", java_home=str(java_home))
    tools = {name: require_tool(name) for name in split_list(args.tools)}
    pi = require_tool(args.pi)
    kast = require_tool(args.kast) if args.arm == "kast" else None
    credential_source = Path(args.credential)
    if not credential_source.is_file():
        raise RunnerError(Failure.CREDENTIAL_MISSING, path=str(credential_source))
    try:
        credential = admit(json.loads(credential_source.read_text()), args.provider, time.time(),
                           max(args.credential_margin_seconds, args.timeout_seconds))
    except json.JSONDecodeError:
        raise RunnerError(Failure.CREDENTIAL_MALFORMED, reason="not JSON") from None
    if args.consume_credential:
        credential_source.unlink()

    real_home = Path.home()
    record.mkdir(parents=True, exist_ok=True)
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
    # Avoid resubmitting a failed inference through either Pi retry layer.
    write_private(root / "agent" / "settings.json",
                  json.dumps({"retry": {"enabled": False, "provider": {"maxRetries": 0}}}))
    phases["preparation_seconds"] = round(time.monotonic() - started, 1)

    status, timed_out = None, False
    try:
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
        # An import can take much longer than the participant budget. Keep auth off disk until it finishes.
        credential = admit(credential, args.provider, time.time(), args.timeout_seconds)
        write_private(auth, json.dumps(credential))
        listing = subprocess.run([pi, "--agent-dir", str(root / "agent"), "list"], capture_output=True, text=True,
                                 env={"HOME": str(root / "home"), "PATH": episode_path})
        (record / "pi-list.txt").write_text(listing.stdout + listing.stderr)
        (record / "manifest.json").write_text(json.dumps(manifest(root, episode_path), indent=1, sort_keys=True))

        env = {"HOME": str(root / "home"), "PATH": episode_path, "JAVA_HOME": str(java_home),
               "GRADLE_USER_HOME": gradle_home, "TERM": "dumb", "LANG": args.lang,
               "PI_CODING_AGENT_DIR": str(root / "agent"), "PI_CODING_AGENT_SESSION_DIR": str(root / "sessions")}
        command = [pi, "--agent-dir", str(root / "agent"), "--session-dir", str(root / "sessions"),
                   "--print", "--mode", "json", "--model", f"{args.provider}/{args.model}",
                   "--thinking", args.thinking, task["prompt"]]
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
    (record / "patch.diff").write_bytes(diff)
    (record / "patch-stat.txt").write_text(stat)
    version = subprocess.run([pi, "--version"], capture_output=True, text=True, env={"PATH": episode_path, "HOME": str(root / "home")})
    if args.kast_install_receipt and Path(args.kast_install_receipt).is_file():
        shutil.copyfile(args.kast_install_receipt, record / "kast-install.json")
    reasoning = set()
    for session in (root / "sessions").glob("*.jsonl"):
        for line in session.read_text().splitlines():
            entry = json.loads(line)
            if entry.get("type") == "thinking_level_change":
                reasoning.add(entry.get("thinkingLevel"))
    result = {"task": task["id"], "arm": args.arm, "model": args.model, "run": args.run, "pi_exit": status,
              "provider": args.provider, "thinking": args.thinking, "thinking_ok": reasoning == {args.thinking},
              "timed_out": timed_out, "pi_version": version.stdout.strip(), "patch_bytes": len(diff),
              "phases": phases, "host": host_facts()}
    (record / "episode.json").write_text(json.dumps(result, indent=1, sort_keys=True))
    if not args.keep_root:
        shutil.rmtree(root, ignore_errors=True)
    return result


# Grade ----------------------------------------------------------------------------------------------------


def junit_cases(root: Path, pattern: str) -> dict[str, str]:
    cases = {}
    for report in sorted(glob.glob(str(root / pattern), recursive=True)):
        for case in ElementTree.parse(report).getroot().iter("testcase"):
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
              if any(name.startswith(prefix) for prefix in task["hidden_classes"])}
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
    if not patch.is_file():
        raise RunnerError(Failure.RECORD_MALFORMED, reason="patch missing", path=str(patch))
    java_home = Path(args.java_home)
    if not (java_home / "bin" / "java").is_file():
        raise RunnerError(Failure.TOOL_MISSING, tool="java", java_home=str(java_home))
    hidden_root = Path(args.hidden_root)
    sources = {}
    for source, target in task["hidden"].items():
        if not (hidden_root / source).is_file():
            raise RunnerError(Failure.HIDDEN_TEST_MISSING, source=source)
        sources[source] = target

    checkout = Path(args.work) / task["workspace_name"]
    fetch_base(repository_url(args.git_base_url, task["repository"]), task["base"], checkout)
    applied = True
    if patch.stat().st_size:
        applied = subprocess.run(["git", "apply", str(patch.resolve())], cwd=checkout, capture_output=True).returncode == 0
    cases, timed_out, exit_status = {}, False, None
    if applied:
        for source, target in sources.items():
            destination = checkout / target
            if not destination.resolve().is_relative_to(checkout.resolve()) or destination.is_symlink():
                raise RunnerError(Failure.PATCH_FAILED)
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(hidden_root / source, destination)
        env = {key: os.environ[key] for key in ("HOME", "LANG", "GRADLE_USER_HOME") if key in os.environ}
        env.update(JAVA_HOME=str(java_home), PATH=str(java_home / "bin") + os.pathsep + os.environ.get("PATH", ""))
        exit_status, timed_out = run_bounded(task["grade_command"], checkout, env, record / "grade.log",
                                             record / "grade-stderr.log", task.get("timeout_seconds", args.timeout_seconds))
        cases = junit_cases(checkout, task["test_results_glob"])
    result = {"task": task["id"], "exit": exit_status, "patch_bytes": patch.stat().st_size,
              **verdict(task, applied, cases, timed_out)}
    (record / "grade.json").write_text(json.dumps(result, indent=1, sort_keys=True))
    return result


# Summary --------------------------------------------------------------------------------------------------

KAST_SEMANTIC = re.compile(
    r"\bkast (find|recipe|query|diagnostic|source|symbols|callers|callees|uses|implementations|references|diagnostics|walk|affected|impact|check)\b")


@dataclass(frozen=True)
class TraceReceipt:
    calls: int
    missing_usage: int
    total_tokens: int
    input_tokens: int
    output_tokens: int
    input_plus_output: int
    cache_read: int
    cache_write: int
    tool_calls: int
    kast_tool_calls: int
    kast_semantic_calls: int
    provider_ok: bool
    model_ok: bool
    kast_hook: bool
    source_leak: bool
    quota_exhausted: bool
    inference_error: bool


def summarize_trace(trace: str, arm: str, provider: str = CREDENTIAL_PROVIDER, model: str | None = None) -> dict:
    """Export bounded measurements only. Never echo model output, errors or unknown identities."""
    models = set()
    quota_exhausted = inference_error = False
    usage, missing, tool_calls, kast_calls, semantic = [], 0, 0, 0, 0
    providers = set()
    for line in trace.splitlines():
        if not line.strip():
            continue
        event = json.loads(line)
        if event.get("type") != "message_end" or event.get("message", {}).get("role") != "assistant":
            continue
        message = event["message"]
        providers.add(message.get("provider"))
        models.add(message.get("model"))
        if message.get("stopReason") in ("error", "aborted") or message.get("errorMessage"):
            inference_error = True
            quota_exhausted |= bool(re.search(r"quota|rate.?limit|usage.?limit|429|credit balance",
                                              str(message.get("errorMessage")), re.I))
        receipt = message.get("usage")
        if (not isinstance(receipt, dict) or any(type(receipt.get(key, 0)) is not int or receipt.get(key, 0) < 0
                for key in ("totalTokens", "input", "output", "cacheRead", "cacheWrite"))
                or not receipt.get("totalTokens") or (model and not {"input", "output"} <= receipt.keys())):
            missing += 1
        else:
            usage.append(receipt)
        for part in message.get("content") or []:
            if isinstance(part, dict) and part.get("type") == "toolCall":
                tool_calls += 1
                arguments = json.dumps(part.get("arguments", {}))
                if re.search(r"\bkast\b", arguments) or str(part.get("name", "")).startswith("mcp__kast"):
                    kast_calls += 1
                if KAST_SEMANTIC.search(arguments) or str(part.get("name", "")).startswith("mcp__kast__"):
                    semantic += 1
    inputs = sum(u.get("input", 0) for u in usage)
    outputs = sum(u.get("output", 0) for u in usage)
    return asdict(TraceReceipt(
        calls=len(usage), missing_usage=missing,
        total_tokens=sum(u["totalTokens"] for u in usage),
        input_tokens=inputs, output_tokens=outputs, input_plus_output=inputs + outputs,
        cache_read=sum(u.get("cacheRead", 0) for u in usage),
        cache_write=sum(u.get("cacheWrite", 0) for u in usage),
        tool_calls=tool_calls, kast_tool_calls=kast_calls, kast_semantic_calls=semantic,
        provider_ok=providers == {provider}, model_ok=model is not None and models == {model},
        kast_hook='"kast-session-start"' in trace,
        source_leak=arm == "source" and re.search(r"kast", trace, re.IGNORECASE) is not None,
        quota_exhausted=quota_exhausted, inference_error=inference_error,
    ))


def summarize(episodes: Path, grades: Path) -> list[dict]:
    rows = []
    for record in sorted(path for path in episodes.iterdir() if path.is_dir()):
        identity = record.name.removeprefix("episode-")
        episode_file = record / "episode.json"
        if not episode_file.is_file():
            rows.append({"id": identity, "status": Failure.RECORD_MALFORMED.value, "reason": "episode.json missing"})
            continue
        result = json.loads(episode_file.read_text())
        trace = (record / "events.jsonl").read_text() if (record / "events.jsonl").is_file() else ""
        grade_file = grades / f"grade-{identity}" / "grade.json"
        graded = json.loads(grade_file.read_text()) if grade_file.is_file() else {}
        provider = result.get("provider", CREDENTIAL_PROVIDER)
        rows.append({"id": identity, "task": result["task"], "arm": result["arm"], "model": result["model"],
                     "run": result["run"], "pi_exit": result["pi_exit"], "timed_out": result["timed_out"],
                     "participant_seconds": result["phases"].get("participant_seconds"),
                     "verified": graded.get("verified"), "ran": graded.get("ran"), "failed": graded.get("failed"),
                     **summarize_trace(trace, result["arm"], provider, result["model"])})
    return rows


def markdown(rows: list[dict]) -> str:
    columns = ("task", "arm", "model", "run", "verified", "total_tokens", "participant_seconds", "kast_semantic_calls",
               "provider_ok", "source_leak")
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
    e.add_argument("--provider", choices=PROVIDERS, default=CREDENTIAL_PROVIDER)
    e.add_argument("--model", required=True)
    e.add_argument("--run", required=True)
    e.add_argument("--record", required=True)
    e.add_argument("--java-home", required=True)
    e.add_argument("--credential", required=True)
    e.add_argument("--consume-credential", action="store_true")
    e.add_argument("--credential-margin-seconds", type=int, default=2 * 3600)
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
