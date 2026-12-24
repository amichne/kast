"""Screen one task draft with a real build, and write its task record with the compiler's site list.

The steps follow the campaign rule "cheapest rejection first": check out the base commit, compile once with the
network (the only online step), probe the declaration offline, and apply the admission rules to the site list.
Only an admitted draft pays for the probe of the real change, which decides the sites that the real change
migrated. Kast is never asked for a site; `--kast` only measures if the workspace becomes ready in time.

Usage:
  python task_builder.py build --draft DRAFT.json --clone GIT_DIR --work DIR --java-home DIR \\
      [--gradle-home DIR] [--kast KAST] [--kast-ready-seconds N] --out RECORD.json

DRAFT.json holds one draft: id, repository, base_commit, fix_commit, change, declaration and compile_tasks.
RECORD.json holds `state` (ADMITTED or REJECTED with `reason`), the measurements and, when admitted, `task`.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
from collections.abc import Mapping, Sequence
from pathlib import Path

import grader
import site_oracle
from site_oracle import Compiled, CompileFailed, Declaration, NotAnnotatable, TaskError

MIN_SITES = 10
MIN_FILES = 3
MIN_INDIRECT = 1
MAX_PER_REPOSITORY = 2
# Each JDK that a build of the task list runs on or requests as a toolchain. pilot.py warm proves the set.
TOOLCHAINS = ("8", "11", "17", "21", "25")


def git(cwd: Path, *arguments: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(["git", *arguments], cwd=cwd, capture_output=True, text=True)


def checkout(clone: Path, work: Path, commit: str) -> None:
    """A clean checkout of `commit` in `work`, made from the local clone."""
    if not (work / ".git").exists():
        work.mkdir(parents=True, exist_ok=True)
        done = git(work.parent, "clone", "-q", "--no-checkout", str(clone), str(work))
        if done.returncode != 0:
            raise TaskError("CLONE_FAILED", done.stderr.strip())
    for arguments in (("reset", "-q", "--hard"), ("clean", "-fdq"), ("checkout", "-q", "--detach", commit)):
        done = git(work, *arguments)
        if done.returncode != 0:
            raise TaskError("CHECKOUT_FAILED", f"git {' '.join(arguments)}: {done.stderr.strip()}")


def admission(site_list: Sequence[str], indirect: Mapping[str, Sequence[str]]) -> str | None:
    """The reason that a site list fails the frozen admission rules, or None."""
    files = {site.rpartition(":")[0] for site in site_list}
    if len(site_list) < MIN_SITES:
        return f"FEWER_THAN_{MIN_SITES}_SITES: the compiler lists {len(site_list)}"
    if len(files) < MIN_FILES:
        return f"FEWER_THAN_{MIN_FILES}_FILES: the sites are in {len(files)}"
    if len(indirect) < MIN_INDIRECT:
        return "NO_INDIRECT_SITE: each site is a Kotlin use that holds the name; none is a callable reference or in Java"
    return None


def warm(work: Path, tasks: Sequence[str], env: Mapping[str, str], attempts: int) -> tuple[bool, float, str]:
    """Compile with the network, so that later offline builds have their dependencies."""
    started = time.monotonic()
    output = ""
    for _ in range(attempts):
        done = subprocess.run(["./gradlew", "--console=plain", *tasks], cwd=work, capture_output=True, text=True, env=dict(env))
        output = done.stdout + done.stderr
        if done.returncode == 0:
            return True, round(time.monotonic() - started, 1), output
    return False, round(time.monotonic() - started, 1), output


def failure_line(output: str) -> str:
    """The first compiler errors, else the text that Gradle gives under 'What went wrong', else the end of the output."""
    lines = output.splitlines()
    errors = [line.strip() for line in lines if line.startswith("e: ")]
    if errors:
        return " | ".join(errors[:3])[:600]
    starts = [index for index, line in enumerate(lines) if line.startswith("* What went wrong")]
    if starts:
        return " | ".join(line.strip() for line in lines[starts[0] + 1:starts[0] + 6] if line.strip())[:600]
    return output[-300:]


def build(draft: Mapping[str, object], clone: Path, work: Path, env: Mapping[str, str], kast: str | None,
          kast_ready_seconds: int, logs: Path | None = None, development: bool = False) -> dict[str, object]:
    declaration = Declaration.decode(draft["declaration"])
    tasks = [str(task) for task in draft["compile_tasks"]]  # type: ignore[union-attr]
    base, fix = str(draft["base_commit"]), str(draft["fix_commit"])
    record: dict[str, object] = {"id": draft["id"], "repository": draft["repository"], "base_commit": base, "fix_commit": fix}

    def rejected(reason: str) -> dict[str, object]:
        record.update(state="REJECTED", reason=reason)
        return record

    checkout(clone, work, base)
    java_home = work / ".gradle" / "config.properties"
    java_home.parent.mkdir(exist_ok=True)
    java_home.write_text(f"java.home={env['JAVA_HOME']}\n", encoding="utf-8")
    text = (work / declaration.file).read_text(encoding="utf-8") if (work / declaration.file).is_file() else ""
    if site_oracle.locate(text, declaration) != declaration.line:
        return rejected("DECLARATION_NOT_AT_LINE: the header is not at the named line of the base commit")
    def keep(name: str, text: str) -> None:
        if logs is not None:
            logs.mkdir(parents=True, exist_ok=True)
            (logs / f"{draft['id']}.{name}.log").write_text(text, encoding="utf-8")

    ok, seconds, output = warm(work, tasks, env, attempts=2)
    keep("base-build", output)
    record["warm_seconds"] = seconds
    if not ok:
        return rejected(f"BASE_DOES_NOT_BUILD: {failure_line(output)}")
    command = site_oracle.gradle_command(tasks)
    result, seconds, output = site_oracle.probe(work, declaration, command, env)
    keep("base-probe", output)
    record["probe_seconds"] = seconds
    match result:
        case CompileFailed(reason=reason):
            return rejected(f"PROBE_DOES_NOT_COMPILE: {reason}")
        case NotAnnotatable():
            return rejected(f"NOT_ANNOTATABLE: {output}")
        case Compiled(uses=uses):
            site_list = site_oracle.sites(uses)
    hidden = site_oracle.hidden(site_list, declaration.name, site_oracle.reader(work))
    indirect = site_oracle.indirect(uses, declaration.name, site_oracle.reader(work))
    record.update(sites=len(site_list), files=len({site.rpartition(":")[0] for site in site_list}), hidden=len(hidden),
                  indirect=len(indirect))
    reason = admission(site_list, indirect)
    if reason is not None and not development:
        return rejected(reason)
    if kast is not None:
        started = time.monotonic()
        ready = subprocess.run([kast, "workspace", "wait", "--workspace", str(work), "--wait", str(kast_ready_seconds * 1000)],
                               capture_output=True, text=True, env=dict(env))
        record["kast_ready_seconds"] = round(time.monotonic() - started, 1)
        subprocess.run([kast, "stop", "--workspace", str(work)], capture_output=True, env=dict(env))
        if '"type":"ready"' not in ready.stdout.replace(" ", ""):
            return rejected(f"KAST_NOT_READY_IN_{kast_ready_seconds}_SECONDS: {ready.stdout.strip()[-300:]}")
    # The real change decides which sites a correct migration changes.
    lines = grader.LineMap.parse(git(work, "diff", "-U0", "-M", base, fix).stdout)
    fix_text = {site: text for site in site_list if (text := lines.replacement(*site_oracle.site_key(site))) is not None}
    checkout(clone, work, fix)
    java_home.parent.mkdir(exist_ok=True)
    java_home.write_text(f"java.home={env['JAVA_HOME']}\n", encoding="utf-8")
    fixed = (work / declaration.file).read_text(encoding="utf-8") if (work / declaration.file).is_file() else ""
    if site_oracle.locate(fixed, declaration) is None:
        must, basis = list(site_list), "The real change removes or changes the declaration, so it migrates each site."
    else:
        ok, _, output = warm(work, tasks, env, attempts=2)
        keep("fix-build", output)
        if not ok:
            return rejected(f"FIX_DOES_NOT_BUILD: {failure_line(output)}")
        result, _, output = site_oracle.probe(work, declaration, command, env)
        keep("fix-probe", output)
        match result:
            case Compiled(uses=uses):
                outcomes, _ = grader.classify(site_list, site_oracle.sites(uses), lines)
                must = [site for site in site_list if outcomes[site] is grader.Outcome.MIGRATED]
                basis = "The real change keeps the declaration. A site is must-migrate when the compiler no longer binds it there."
            case CompileFailed(reason=reason):
                return rejected(f"FIX_PROBE_DOES_NOT_COMPILE: {reason}")
            case NotAnnotatable():
                return rejected(f"FIX_NOT_ANNOTATABLE: {output}")
    checkout(clone, work, base)
    if len(must) < MIN_SITES and not development:
        return rejected(f"FEWER_THAN_{MIN_SITES}_MIGRATED_SITES: the real change migrates {len(must)} of {len(site_list)}")
    task = {
        "id": draft["id"], "repository": draft["repository"], "base_commit": base, "fix_commit": fix,
        "change": draft["change"], "declaration": draft["declaration"], "compile_tasks": tasks,
        "java_version": draft["java_version"],
        "oracle": {"sites": site_list, "hidden": hidden, "indirect": indirect, "must_migrate": must, "must_migrate_basis": basis, "fix_text": fix_text},
    }
    # A development task checks the harness. It may fail the count rules and never enters the analysis.
    record.update(state="DEVELOPMENT_ONLY" if development else "ADMITTED", must_migrate=len(must), task=task)
    if development:
        record["admission"] = reason or "passes the count rules"
    return record


def collect(records: Sequence[Mapping[str, object]], drafts: Mapping[str, Mapping[str, object]]) -> dict[str, object]:
    """The task file from builder records. A draft's instruction text may be edited after the build: the draft wins.

    A repository gives at most MAX_PER_REPOSITORY pilot tasks: those with the most indirect sites, then by id.
    """
    def task(record: Mapping[str, object]) -> dict[str, object]:
        found = dict(record["task"])  # type: ignore[call-overload]
        found["change"] = drafts[str(found["id"])]["change"]
        return found

    def of(state: str) -> list[dict[str, object]]:
        return sorted((task(record) for record in records if record["state"] == state), key=lambda item: str(item["id"]))

    def rank(item: Mapping[str, object]) -> tuple[int, str]:
        return -len(item["oracle"]["indirect"]), str(item["id"])  # type: ignore[index]

    kept: list[dict[str, object]] = []
    dropped: list[dict[str, object]] = []
    admitted = of("ADMITTED")
    for repository in sorted({str(item["repository"]) for item in admitted}):
        ranked = sorted((item for item in admitted if item["repository"] == repository), key=rank)
        kept += ranked[:MAX_PER_REPOSITORY]
        dropped += [{"id": item["id"], "repository": repository,
                     "reason": f"REPOSITORY_LIMIT: the repository has {MAX_PER_REPOSITORY} tasks with as many or more indirect sites"}
                    for item in ranked[MAX_PER_REPOSITORY:]]
    return {"schema": "kast.eval.site-migration.tasks.v1", "toolchains": list(TOOLCHAINS), "tasks": sorted(kept, key=lambda item: str(item["id"])),
            "development": of("DEVELOPMENT_ONLY"), "not_selected": dropped}


def command_collect(arguments: argparse.Namespace) -> None:
    records = [json.loads(path.read_text(encoding="utf-8")) for path in sorted(arguments.records.glob("*.json"))]
    drafts = {path.stem: json.loads(path.read_text(encoding="utf-8")) for path in sorted(arguments.drafts.glob("*.json"))}
    document = collect(records, drafts)
    arguments.out.write_text(json.dumps(document, indent=1, sort_keys=True) + "\n", encoding="utf-8")
    print(json.dumps({"tasks": len(document["tasks"]), "development": len(document["development"])}))  # type: ignore[arg-type]


def command_build(arguments: argparse.Namespace) -> None:
    draft = json.loads(arguments.draft.read_text(encoding="utf-8"))
    env = site_oracle.build_environment(arguments.java_home, arguments.gradle_home)
    record = build(draft, arguments.clone.resolve(), arguments.work.resolve(), env, arguments.kast, arguments.kast_ready_seconds,
                   arguments.logs, arguments.development)
    arguments.out.write_text(json.dumps(record, indent=1, sort_keys=True) + "\n", encoding="utf-8")
    print(json.dumps({key: value for key, value in record.items() if key != "task"}, sort_keys=True))


def main(argv: Sequence[str]) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    build_parser = commands.add_parser("build")
    build_parser.add_argument("--draft", type=Path, required=True)
    build_parser.add_argument("--clone", type=Path, required=True)
    build_parser.add_argument("--work", type=Path, required=True)
    build_parser.add_argument("--java-home", type=Path, required=True)
    build_parser.add_argument("--gradle-home", type=Path)
    build_parser.add_argument("--kast")
    build_parser.add_argument("--kast-ready-seconds", type=int, default=900)
    build_parser.add_argument("--development", action="store_true",
                              help="Build a harness-check task: the count rules do not reject it and its state is DEVELOPMENT_ONLY.")
    build_parser.add_argument("--logs", type=Path, help="A directory for the full Gradle output of each build step.")
    build_parser.add_argument("--out", type=Path, required=True)
    build_parser.set_defaults(run=command_build)
    collect_parser = commands.add_parser("collect")
    collect_parser.add_argument("--records", type=Path, required=True)
    collect_parser.add_argument("--drafts", type=Path, required=True)
    collect_parser.add_argument("--out", type=Path, required=True)
    collect_parser.set_defaults(run=command_collect)
    arguments = parser.parse_args(argv)
    arguments.run(arguments)


if __name__ == "__main__":
    main(sys.argv[1:])
