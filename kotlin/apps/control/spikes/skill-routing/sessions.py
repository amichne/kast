#!/usr/bin/env python3
"""Real Claude Code sessions that find out which arm leads an agent to the Kast command for its task. They cost money.

    sessions.py arms PLUGIN WORK              write the plugin of each arm; PLUGIN is an installed Kast plugin
    sessions.py run WORK PROJECT LIMIT_USD    run each case in each arm; a finished session does not run again
    sessions.py grade WORK PROJECT            compare the replies with the class files of PROJECT

PROJECT is the prepared KotlinPoet checkout that AGENTS.md describes. The model is Sonnet; SPIKE_JOBS sets the number of
parallel sessions.
"""

import json
import os
import random
import re
import shutil
import subprocess
import sys
import threading
import tomllib
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import cases

HERE = Path(__file__).resolve().parent
# Arm: the skill layout and the session text. A session without Kast has neither.
ARMS = {
    "none": None,
    "one": ("one", None),
    "one-trimmed": ("one", "trimmed"),
    "router-trimmed": ("router", "trimmed"),
    "split": ("split", None),
    "split-named": ("split", "names-skills"),
}
TOOLS = "Bash,Read,Grep,Glob,Skill"
PASSED = (
    "HOME PATH LANG HTTPS_PROXY HTTP_PROXY NO_PROXY NODE_EXTRA_CA_CERTS ANTHROPIC_BASE_URL JAVA_TOOL_OPTIONS JAVA_HOME"
).split()
KAST = re.compile(
    r"(?:^|[;&|(`\n]|\$\(|\b(?:do|then|else|time|xargs|timeout \S+)\s)\s*(?:\w+=\S*\s+)*kast\s+((?:recipe\s+)?[\w-]+)"
)


def head(name: str, description: str) -> str:
    return f"---\nname: {name}\ndescription: {description}\n---\n\n"


def write_arms(plugin: Path, work: Path) -> None:
    texts = tomllib.loads((HERE / "arms.toml").read_text())
    tasks, session = texts["task"], texts["session"]
    shipped = plugin / "skills/kast"
    for arm, parts in ARMS.items():
        home = work / "arms" / arm
        shutil.rmtree(home, ignore_errors=True)
        if parts is None:
            home.mkdir(parents=True)
            continue
        layout, text = parts
        shutil.copytree(plugin, home)

        def skill(name: str, description: str, body: str, home: Path = home) -> Path:
            at = home / "skills" / name
            at.mkdir(parents=True)
            for reference in ("recipes.md", "public-cli.md"):
                shutil.copy(shipped / reference, at)
            (at / "SKILL.md").write_text(head(name, description) + body)
            return at

        if layout != "one":
            shutil.rmtree(home / "skills/kast")
        if layout == "router":
            rows = "".join(f"| {task['row']} | [{name}.md]({name}.md) |\n" for name, task in tasks.items())
            at = skill(
                "kast",
                " ".join(task["description"] for task in tasks.values()),
                "# Kast\n\nKast answers questions about Kotlin and Java from compiler facts. Read the one guide for the"
                f" task before the first command:\n\n| Task | Guide |\n| --- | --- |\n{rows}\n"
                "Read another guide when the work moves to another row.\n",
            )
            for name, task in tasks.items():
                (at / f"{name}.md").write_text(task["guide"])
        if layout == "split":
            for name, task in tasks.items():
                skill(f"kast-{name}", task["description"], task["guide"])
        if text is not None:
            context = {"hookEventName": "SessionStart", "additionalContext": session["lead"] + session[text]}
            (home / "hooks/context.json").write_text(json.dumps({"hookSpecificOutput": context}))
            command = {"type": "command", "command": 'cat "${CLAUDE_PLUGIN_ROOT}/hooks/context.json"', "timeout": 30}
            (home / "hooks/hooks.json").write_text(json.dumps({"hooks": {"SessionStart": [{"hooks": [command]}]}}))


def events(path: Path) -> list[dict]:
    return [json.loads(line) for line in path.read_text().splitlines() if line.startswith("{")]


def cost(path: Path) -> float:
    """A session without a result counts as its whole budget."""
    return next((e["total_cost_usd"] for e in events(path) if e.get("type") == "result"), 1.5)


def run(work: Path, project: Path, limit: float) -> None:
    out = work / "sessions"
    out.mkdir(exist_ok=True)
    plan = [(case, arm) for case in cases.CASES for arm in ARMS]
    random.Random(20270101).shuffle(plan)
    lock, spent = threading.Lock(), [sum(cost(path) for path in out.glob("*.jsonl"))]
    environment = {name: os.environ[name] for name in PASSED if name in os.environ}

    def one(item: tuple) -> None:
        (case, _, prompt, _), arm = item
        path = out / f"{case}.{arm}.jsonl"
        if path.exists() or spent[0] >= limit:
            return
        done = subprocess.run(
            ["claude", "--print", "--model", "claude-sonnet-5-6", "--effort", "medium"]
            + ["--output-format", "stream-json", "--verbose", "--tools", TOOLS, "--allowed-tools", TOOLS]
            + ["--strict-mcp-config", "--setting-sources", "", "--no-session-persistence", "--max-budget-usd", "1.5"]
            + ([] if ARMS[arm] is None else ["--plugin-dir", str(work / "arms" / arm)]),
            cwd=project, env=environment, input=prompt + cases.SUFFIX, capture_output=True, text=True, check=False,
        )  # fmt: skip
        path.write_text(done.stdout)
        with lock:
            spent[0] += cost(path)
            print(f"{spent[0]:.2f} USD {case} {arm} exit {done.returncode}", flush=True)

    with ThreadPoolExecutor(int(os.environ.get("SPIKE_JOBS", "3"))) as pool:
        list(pool.map(one, plan))


def read(path: Path) -> tuple[list[str], set[str], str, float]:
    """The Kast skills that the session loaded, its Kast commands, its reply and its cost."""
    skills: list[str] = []
    commands: set[str] = set()
    reply = ""
    for event in events(path):
        if event.get("type") == "result":
            reply = event.get("result") or ""
        for part in event["message"]["content"] if event.get("type") == "assistant" else []:
            if part.get("type") != "tool_use":
                continue
            if part["name"] == "Skill":
                skills.append(part["input"].get("skill", "").split(":")[-1])
            if part["name"] == "Bash":
                found = KAST.findall(part["input"].get("command", ""))
                commands |= {re.sub(r"^recipe\s+", "recipe-", name) for name in found}
    return [name for name in skills if name.startswith("kast")], commands, reply, cost(path)


def grade(work: Path, project: Path) -> None:
    keys = cases.keys(project)
    totals: dict = defaultdict(lambda: [0, 0, 0, 0, 0, 0.0])
    for case, family, _, direct in cases.CASES:
        for arm in ARMS:
            path = work / "sessions" / f"{case}.{arm}.jsonl"
            if not path.exists():
                continue
            skills, commands, reply, usd = read(path)
            verdict, missed, extra = cases.graded(reply, case, keys) if case in keys else ("-", set(), set())
            print(f"{case:18}{arm:15}{verdict:11}missed {len(missed)} extra {len(extra)} {' '.join(sorted(commands))}")
            row = (1, bool(skills), bool(commands), bool(commands & direct), verdict == "TRUSTED", usd)
            total = totals[("control" if family == "control" else "task", arm)]
            for at, value in enumerate(row):
                total[at] += value
    print(f"\n{'group':9}{'arm':15}   n  skill  kast direct  exact    usd")
    for (group, arm), total in sorted(totals.items()):
        print(f"{group:9}{arm:15}" + "".join(f"{n:4}   " for n in total[:5]) + f"{total[5]:.2f}")


def main(argv: list[str]) -> int:
    match argv:
        case ["arms", plugin, work]:
            write_arms(Path(plugin).resolve(), Path(work).resolve())
        case ["run", work, project, limit]:
            run(Path(work).resolve(), Path(project).resolve(), float(limit))
        case ["grade", work, project]:
            grade(Path(work).resolve(), Path(project).resolve())
        case _:
            print(__doc__, file=sys.stderr)
            return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
