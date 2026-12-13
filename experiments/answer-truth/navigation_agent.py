"""Opt-in decision arm. A fresh Codex participant sees only a task, locations and source."""

import dataclasses
import functools
import json
import os
import re
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

import navigation as nav
import navigation_contract as contract
import navigation_report as report
import review_placement as review

SCHEMA = {
    "type": "object",
    "required": ["sites"],
    "additionalProperties": False,
    "properties": {"sites": {"type": "array", "items": {"type": "string"}}},
}
FORBIDDEN = re.compile(r"\bkast\b|\.\./|\.codex|answer[-_]truth|KAST_NAV_|promptfoo|/workspace/", re.I)


def receipt(events: str) -> dict[str, int]:
    """Retain only aggregate usage. Flag cross-arm access, outside tools and incomplete traces."""
    commands = 0
    usage = None
    for line in events.splitlines():
        event = json.loads(line)
        if event["type"] == "turn.completed":
            if usage is not None:
                raise ValueError("Unexpected additional turn")
            usage = event["usage"]
        if event["type"] == "item.completed":
            item = event["item"]
            if item["type"] == "command_execution":
                if FORBIDDEN.search(item["command"]):
                    raise ValueError("Command outside the source comparison")
                commands += 1
            elif item["type"] not in ("reasoning", "agent_message", "todo_list"):
                raise ValueError(f"Unexpected agent tool: {item['type']}")
        if event["type"] in ("error", "turn.failed"):
            raise ValueError("Agent execution failed")
    if not isinstance(usage, dict) or any(type(usage.get(k)) is not int or usage[k] < 0 for k in report.TOKENS):
        raise ValueError("Missing or invalid token receipt")
    return {"commands": commands, **{k: usage[k] for k in report.TOKENS}}


def copy_sources(checkout: Path, work: Path) -> None:
    """Allow git grep without any history, remote, answers, installed skill or build output."""
    work.mkdir()
    for path in nav.git(checkout, "ls-files", "--", *nav.SOURCES).splitlines():
        dest = work / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(checkout / path, dest)
    nav.git(work, "init", "--quiet")
    nav.git(work, "add", "--", nav.MODULE)


def decide(prompt: str, model: str) -> tuple[contract.Answer, contract.Usage]:
    cli = review._codex()
    version = subprocess.check_output([cli, "--version"], text=True, timeout=10).strip()
    # Codex refuses to create helper binaries under a shared temporary directory.
    with tempfile.TemporaryDirectory(prefix=".navigation-", dir=Path.home()) as tmp:
        directory = Path(tmp)
        work, home, codex = directory / "repo", directory / "home", directory / "codex"
        home.mkdir()
        codex.mkdir()
        (codex / "auth.json").symlink_to(review._codex_home() / "auth.json")
        copy_sources(nav.checkout(), work)
        schema, last = directory / "schema.json", directory / "last.json"
        schema.write_text(json.dumps(SCHEMA))
        start = time.monotonic()
        result = subprocess.run(
            [
                cli,
                "exec",
                "--ignore-user-config",
                "--ignore-rules",
                "--ephemeral",
                "--disable",
                "plugins",
                "--disable",
                "multi_agent",
                "--disable",
                "multi_agent_v2",
                "--sandbox",
                "read-only",
                "--skip-git-repo-check",
                "-C",
                str(work),
                "-m",
                model,
                "-c",
                'model_reasoning_effort="low"',
                "-c",
                'approval_policy="never"',
                "-c",
                'web_search="disabled"',
                "--output-schema",
                str(schema),
                "--json",
                "-o",
                str(last),
                "-",
            ],
            cwd=work,
            input=prompt,
            text=True,
            capture_output=True,
            timeout=900,
            env={"PATH": review._clean_path(), "HOME": str(home), "CODEX_HOME": str(codex), "LANG": "C.UTF-8"},
        )
        elapsed = time.monotonic() - start
        if result.returncode != 0 or not last.exists():
            raise ValueError(f"No usable answer from Codex (exit {result.returncode})")
        counters = receipt(result.stdout)
        usage = contract.Usage(model=model, effort="low", cli=version, decision_ms=round(1000 * elapsed, 3), **counters)
        return contract.Answer.decode(json.loads(last.read_text())), usage


@functools.cache
def evidence() -> report.Pairs:
    return report.load_evidence(Path(os.environ["KAST_NAV_EVIDENCE"]))


def call_api(prompt: str, options: nav.Record, context: nav.Record) -> nav.Record:
    model = os.environ["KAST_NAV_MODEL"].strip()
    if not model:
        raise ValueError("Select a model before running the agent comparison")
    arm = contract.Arm(options["config"]["arm"])
    observation = report.supplied(evidence(), nav.target(context)["id"], arm)
    task = report.packet(prompt, observation.sites, report.proven(arm, observation))
    answer, usage = decide(task, model)
    held = observation.meta.retrieval
    meta = contract.DecisionMeta(
        retrieval=dataclasses.replace(held, arm=arm, run=context["vars"]["__evalId"]),
        evidence_run=held.run,
        input_sha256=report.digest(task),
        usage=usage,
    )
    return contract.ProviderResponse(answer, meta).encode()
