#!/usr/bin/env python3
"""Migrations that compile at every step, so only the compiled calls show a missed or a wrong one. They cost money.

    edits.py tasks BASE                         list the migrations that the rule selects from the classes of BASE
    edits.py run WORK BASE SLOTS LIMIT_USD ARMS TASKS
                                                run TASKS (names, or `all`) in ARMS (names with commas) and grade each
    edits.py report WORK                        count the results

BASE is a KotlinPoet checkout with compiled main and test classes. SLOTS is a directory with clones of BASE, one for
each parallel session, in which Kast and Gradle already ran once. `sessions.py arms` writes the arms.
"""

import json
import os
import queue
import random
import re
import shutil
import subprocess
import sys
import threading
import time
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import cases
import sessions

CLASSES = ("kotlinpoet/build/classes/kotlin/jvm/main", "kotlinpoet/build/classes/kotlin/jvm/test")
BUILD = ("./gradlew", "--offline", "--quiet", ":kotlinpoet:compileTestKotlinJvm")
POET = "com/squareup/kotlinpoet/"
TOOLS = "Bash,Read,Grep,Glob,Skill,Edit,Write"
FEWEST, MOST, LOOKALIKES = 45, 260, 1.5
SEED, TASKS, BUDGET = 20270101, 16, 3.0
CALL = re.compile(r"^\s+\d+: invoke\w+\s+#\d+(?:,\s+\d+)?\s+// (?:Interface)?Method (\S+)", re.M)
Method = tuple[str, str, str]


def methods(project: Path) -> dict[Method, str]:
    """The code of each method of the module, by class, declaration and descriptor."""
    files = cases.class_files(project, CLASSES)
    found: dict[Method, str] = {}
    text = subprocess.run(["javap", "-p", "-c", "-s", *files], capture_output=True, text=True, check=True).stdout
    for unit in re.split(r"(?=^Compiled from )", text, flags=re.M)[1:]:
        owner = re.search(r"(?:class|interface) ([\w.$]+)", unit)[1].replace(".", "/")
        for part in unit.split("\n\n"):
            head, code, body = part.partition("    Code:\n")
            if code:
                declaration, descriptor = (line.strip() for line in head.strip().splitlines()[-2:])
                found[owner, declaration, descriptor.removeprefix("descriptor: ")] = body
    return found


def called(declaration: str) -> str:
    """The name of a declared method."""
    return declaration.partition("(")[0].rpartition(" ")[2]


def targets(owner: str, body: str) -> list[Method]:
    """The called methods in order."""
    found = []
    for reference in CALL.findall(body):
        member, _, descriptor = reference.partition(":")
        holder, _, name = member.rpartition(".")
        found.append((holder or owner, name.strip('"'), descriptor))
    return found


def tasks(base: Path) -> dict[str, Method]:
    """A seeded sample of the functions with many calls, and more calls of other functions with their name.

    The rule leaves out `get`, which is the JVM name of other Kotlin functions, and functions with default values.
    """
    calls: Counter[Method] = Counter()
    names: Counter[str] = Counter()
    for (owner, _, _), body in methods(base).items():
        for target in targets(owner, body):
            names[target[1]] += 1
            calls[target] += 1
    fit = [
        target
        for target, count in sorted(calls.items())
        if target[0].startswith(POET)
        and "Test" not in target[0]
        and re.fullmatch(r"[a-z]\w*", target[1])
        and not re.match(r"(is|get)[A-Z]|toString$|get$", target[1])
        and not names[f"{target[1]}$default"]
        and FEWEST <= count <= MOST
        and names[target[1]] - count >= LOOKALIKES * count
    ]
    chosen = random.Random(SEED).sample(fit, min(TASKS, len(fit)))
    return {f"{owner.removeprefix(POET)}.{name}-{calls[owner, name, kind]}": (owner, name, kind)
            for owner, name, kind in chosen}  # fmt: skip


def signature(task: Method) -> str:
    owner, name, descriptor = task
    plain = {"Ljava/lang/String;": "String", "Lkotlin/reflect/KClass;": "KClass<*>", "Ljava/lang/Object;": "Any?"}
    kinds = re.findall(r"\[?(?:L[^;]+;|[A-Z])", descriptor[1 : descriptor.index(")")])
    shown = [
        ("vararg " if kind.startswith("[") else "")
        + plain.get(kind.lstrip("["), kind.lstrip("[").rstrip(";").split("/")[-1].replace("$", "."))
        for kind in kinds
    ]
    return f"{owner.removeprefix(POET).replace('$', '.')}.{name}({', '.join(shown)})"


def renamed(name: str) -> str:
    return f"{name}Checked"


def prompt(task: Method) -> str:
    new = renamed(task[1])
    return (
        f"We want to replace {signature(task)} step by step. Add a function `{new}` beside it, with the same parameters"
        f" and the same behavior, and keep the old function. Then change every call of the old function in the module"
        f" kotlinpoet, in main and test sources, to `{new}`. Other overloads of `{task[1]}`, and functions of the same"
        " name in other classes, stay as they are, and so do their calls. Change nothing else. The module must compile."
        " Say at the end whether every call is changed. Put temporary files only in kotlinpoet/build/scratch."
    )


def grade(task: Method, before: dict, project: Path) -> dict:
    owner, name, descriptor = task
    built = subprocess.run(BUILD, cwd=project, capture_output=True, text=True, check=False)
    if built.returncode:
        return {"verdict": "DOES_NOT_COMPILE", "detail": (built.stdout + built.stderr)[:600]}
    after, new = methods(project), renamed(name)
    declares = re.compile(rf"\b({name}|{new})(\$default)?\(")
    missed = wrong = other = 0
    if (owner, new, descriptor) not in {(key[0], called(key[1]), key[2]) for key in after}:
        other += 1
    for key in before.keys() | after.keys():
        # The selected function and its bridges: @JvmStatic makes one in the outer class, and a supertype one with
        # another return type. Another overload can call the selected one, so its body stays in the grade.
        own = key[0] in (owner, owner.removesuffix("$Companion")) and declares.search(key[1])
        if own and key[2].partition(")")[0] == descriptor.partition(")")[0]:
            other += key not in after
            continue
        old_calls, new_calls = (targets(key[0], side.get(key, "")) for side in (before, after))
        if len(old_calls) != len(new_calls):
            other += 1
            continue
        for old, now in zip(old_calls, new_calls, strict=True):
            moved = (owner, new, descriptor)
            if old == task:
                missed += now == task
                other += now not in (task, moved)
            elif now != old:
                wrong += now[1] == new
                other += now[1] != new
    return {"verdict": "FAULTS" if missed or wrong or other else "EXACT", "missed": missed, "wrong": wrong,
            "other": other}  # fmt: skip


def git(project: Path, *arguments: str) -> None:
    subprocess.run(["git", *arguments], cwd=project, check=True, capture_output=True)


def run(work: Path, base: Path, slots: Path, limit: float, arms: list[str], names: list[str]) -> None:
    out = work / "edits"
    out.mkdir(parents=True, exist_ok=True)
    known, before = tasks(base), methods(base)
    plan = [(name, arm) for name in (known if names == ["all"] else names) for arm in arms]
    random.Random(SEED).shuffle(plan)
    free: queue.Queue[Path] = queue.Queue()
    for slot in sorted(slots.glob("slot-*")):
        free.put(slot)
    lock = threading.Lock()
    spent = [sum(json.loads(path.read_text())["usd"] for path in out.glob("*.json"))]
    environment = {name: os.environ[name] for name in sessions.PASSED if name in os.environ}

    def one(item: tuple[str, str]) -> None:
        name, arm = item
        result, trace = (out / f"{name}.{arm}.{suffix}" for suffix in ("json", "jsonl"))
        if result.exists() or spent[0] >= limit:
            return
        slot = free.get()
        try:
            git(slot, "reset", "--hard", "-q")
            git(slot, "clean", "-fdq")
            shutil.rmtree(slot / "kotlinpoet/build/scratch", ignore_errors=True)
            (slot / "kotlinpoet/build/scratch").mkdir(parents=True)
            start = time.monotonic()
            done = subprocess.run(
                ["claude", "--print", "--model", "claude-sonnet-5-6", "--effort", "medium"]
                + ["--output-format", "stream-json", "--verbose", "--tools", TOOLS, "--allowed-tools", TOOLS]
                + ["--strict-mcp-config", "--setting-sources", "", "--no-session-persistence"]
                + ["--max-budget-usd", str(BUDGET)]
                + ([] if sessions.ARMS[arm] is None else ["--plugin-dir", str(work / "arms" / arm)]),
                cwd=slot, env=environment, input=prompt(known[name]), capture_output=True, text=True, check=False,
            )  # fmt: skip
            seconds = round(time.monotonic() - start)
            trace.write_text(done.stdout)
            skills, commands, reply, usd = sessions.read(trace)
            found = grade(known[name], before, slot) | {"usd": usd, "seconds": seconds, "exit": done.returncode}
            found |= {"skills": skills, "commands": sorted(commands), "reply": reply}
            result.write_text(json.dumps(found))
            with lock:
                spent[0] += usd
                print(f"{spent[0]:.2f} USD {name} {arm} {found['verdict']} missed {found.get('missed')}"
                      f" wrong {found.get('wrong')} other {found.get('other')} {usd:.2f} USD {seconds}s", flush=True)  # fmt: skip
        finally:
            free.put(slot)

    with ThreadPoolExecutor(free.qsize()) as pool:
        list(pool.map(one, plan))


def report(work: Path) -> None:
    totals: dict = defaultdict(lambda: [0, 0, 0, 0, 0.0, 0])
    for path in sorted((work / "edits").glob("*.json")):
        name, _, arm = path.stem.rpartition(".")
        found = json.loads(path.read_text())
        print(f"{name:44}{arm:13}{found['verdict']:17}missed {found.get('missed', '-'):<4}wrong {found.get('wrong', '-'):<4}"
              f"other {found.get('other', '-'):<4}{found['usd']:.2f} USD {found['seconds']}s {' '.join(found['commands'])}")  # fmt: skip
        row = (1, found["verdict"] == "EXACT", bool(found["skills"]), bool(found["commands"]), found["usd"],
               found["seconds"])  # fmt: skip
        for at, value in enumerate(row):
            totals[arm][at] += value
    print(f"\n{'arm':14}  n exact skill  kast     usd seconds")
    for arm, (count, exact, skill, kast, usd, seconds) in sorted(totals.items()):
        print(f"{arm:14}{count:3}{exact:6}{skill:6}{kast:6}{usd:8.2f}{seconds:8}")


def main(argv: list[str]) -> int:
    match argv:
        case ["tasks", base]:
            for name, task in tasks(Path(base)).items():
                print(name, signature(task))
        case ["run", work, base, slots, limit, arms, names]:
            paths = [Path(path).resolve() for path in (work, base, slots)]
            run(*paths, float(limit), arms.split(","), names.split(","))
        case ["report", work]:
            report(Path(work))
        case _:
            print(__doc__, file=sys.stderr)
            return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
