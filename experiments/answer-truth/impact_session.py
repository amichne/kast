"""Collect short, independent CI selection sessions. The agent never reads the compiler key."""

import argparse
import csv
import hashlib
import json
import subprocess
from collections import defaultdict
from dataclasses import asdict
from pathlib import Path
from typing import Protocol

import change_impact as impact
import ci_routes as routes
import compiler_access
import optional_cli
import package_review as reviews
import review_session as session
from name_frequency import Arm
from output_comparison import installed
from overload_session import write
from overload_workspaces import HTTP4K, POET, PROJECTS, Project, clean, stage


def split_invokes(raw: str, graph: Path, key: routes.Graph) -> dict[str, set[str]]:
    """Keep the extra operator edges out of the explicit-call oracle and all participant inputs."""
    implicit = defaultdict(set)
    with graph.open("x") as out:
        for line in raw.splitlines(keepends=True):
            if line.startswith("I\t"):
                _, caller, callee, site = line.split("\t")
                if caller not in key.names or key.names.get(callee) != "invoke" or int(site) < 1:
                    raise ValueError("Invalid implicit invoke")
                implicit[callee].add(caller)
            else:
                out.write(line)
    return implicit


def kotlin_graph(root: Path, build: Path, graph: Path, *, core: bool = False) -> None:
    cases = routes.core_catalog() if core else routes.catalog()
    key = next(iter(cases.values())).graph
    raw = subprocess.check_output(
        ["java", "-Xmx2600m", "-cp", (build / "compiler.cp").read_text(),
         str(Path(__file__).with_name("ImpactGraph.java").resolve()), str(build / "test.cp"),
         "--include-invokes", *(["--core"] if core else [])], cwd=root, text=True,
    )
    implicit = split_invokes(raw, graph, key)
    masks = [{"case": name, "excluded": " ".join(sorted(routes.through_invoke(case, implicit))) or "-"}
             for name, case in cases.items()]
    expected = routes.invoke_key(core)
    actual = graph.with_name(expected.name)
    write(masks, actual)
    if actual.read_bytes() != expected.read_bytes():
        raise ValueError("Implicit invoke paths differ from the frozen sensitivity check")


def rebuild(directory: Path) -> None:
    """Read only the original sources and Gradle's dependency jars, then compare the two keys."""
    root = directory / "work" / POET.module
    build = directory / "api" / POET.module / "build"
    clean(root, POET.tree)
    graph = directory / "calls.tsv"
    kotlin_graph(root, build, graph)
    key = directory / impact.KEY.name
    tests = directory / impact.TESTS.name
    impact.select(graph, key, tests)
    if key.read_bytes() != impact.KEY.read_bytes() or tests.read_bytes() != impact.TESTS.read_bytes():
        raise ValueError("Kotlin compiler output differs from the checked-in key")
    verify_routes(graph)
    print(f"Verified {len(impact.catalog())} matrices. Source screen: {', '.join(impact.screen())}")


def verify_routes(graph: Path) -> None:
    key = graph.with_name(routes.KEY.name)
    routes.freeze(graph, key)
    if key.read_bytes() != routes.KEY.read_bytes():
        raise ValueError("Kotlin compiler output differs from the frozen call graph")
    print(f"Verified {len(routes.catalog())} change sets. Source screen: {', '.join(routes.screen())}")


def rebuild_java(directory: Path) -> None:
    helper = Path(__file__).with_name("ApiBindings.java").resolve()
    for name in routes.JAVA:
        root = directory / "work" / name
        clean(root, PROJECTS[name].tree)
        graph = directory / f"{name}-calls.tsv"
        with graph.open("x") as out:
            subprocess.run(["java", "-Xmx2g", str(helper), "--graph"], cwd=root, stdout=out, check=True)
        key = routes.java_key(name)
        routes.freeze(graph, directory / key.name)
        if (directory / key.name).read_bytes() != key.read_bytes():
            raise ValueError(f"Unexpected javac call graph for {name}")
    print(f"Verified {len(routes.java_catalog())} sets. Source screen: {', '.join(routes.java_screen())}")


def rebuild_core(directory: Path, sources: Path | None) -> None:
    root = directory / "work/core"
    stage(root, "core", sources)
    subprocess.run(["./gradlew", "--no-daemon", "testClasses", "classPath"], cwd=root, check=True)
    graph = directory / "core-calls.tsv"
    kotlin_graph(root, root / "build", graph, core=True)
    key = directory / routes.CORE_KEY.name
    routes.freeze(graph, key)
    clean(root, HTTP4K.tree)
    if key.read_bytes() != routes.CORE_KEY.read_bytes():
        raise ValueError("Unexpected http4k call graph")
    print(f"Verified {len(routes.core_catalog())} sets. Source screen: {', '.join(routes.core_screen())}")


def workspace(case: impact.Case | routes.Case) -> tuple[str, Project]:
    if isinstance(case, routes.Case) and case.project == "core":
        return "core", HTTP4K
    if isinstance(case, routes.Case) and case.project in routes.JAVA:
        return case.project, PROJECTS[case.project]
    return POET.module, POET


class Study[C: impact.Case | routes.Case, G](Protocol):
    """A study's chosen case, task and scoring rules must always go together."""

    @property
    def DEPTH(self) -> int: ...

    def lookup(self, name: str) -> C: ...
    def instructions(self, case: C, arm: Arm) -> str: ...
    def fingerprint(self, case: C, arm: Arm) -> str: ...
    def score(self, case: C, answer: str) -> G: ...


def inventory(case: impact.Case | routes.Case) -> bytes:
    return routes.inventory(case) if isinstance(case, routes.Case) else impact.TESTS.read_bytes()


def prepare(run: Path, case: impact.Case | routes.Case, arm: Arm, model: str, libraries: Path | None = None) -> Path:
    main, version = installed("kast")
    name, project = workspace(case)
    root = reviews.checkout(name)
    clean(root, project.tree)
    if case.name.startswith("ready-") != (libraries is not None):
        raise ValueError("Provide the verified libraries only for compiler-access cases")
    episode = run / case.name / arm.value
    episode.mkdir(parents=True, mode=0o700)
    if libraries is not None:
        compiler_access.verify(libraries)
        (episode / "libraries").symlink_to(libraries.resolve(strict=True), target_is_directory=True)
    if isinstance(case, routes.Case) and case.project in routes.JAVA:
        (episode / "system-jdk").mkdir()
    if isinstance(case, routes.Case):
        (episode / "files.tsv").write_text(case.graph.file_inventory())
        prompt, depth = routes.instructions(case, arm), routes.DEPTH
    else:
        prompt, depth = impact.instructions(case, arm), impact.DEPTH
    (episode / "task.txt").write_text(prompt)
    (episode / "changes.tsv").write_text(impact.declarations(case))
    (episode / "tests.tsv").write_bytes(inventory(case))
    write([{"case": case.name, "arm": arm.value, "model": model, "main": main, "kast": version,
            "revision": project.revision, "tree": project.tree}], episode / "session.tsv")
    if arm is Arm.KAST and case.name.startswith("choice-"):
        optional_cli.enable(episode)
    elif arm is Arm.KAST:
        commands = [
            (label, ["kast", "walk", "--name", r.name, "--file", r.file, "--line", str(r.line),
                     "--relation", "callers", "--depth", str(depth), "--json"])
            for label, r in case.labelled
        ]
        session.reports(commands, root, episode)
    session.isolate(episode, root / "src", ".")
    return session.launcher(episode)


def walk_receipt(episode: Path, row: dict, depth: int, case: routes.Case | None = None) -> dict:
    raw = (episode / "evidence" / (row["label"] + ".json")).read_bytes()
    data = json.loads(raw)
    state = data["completeness"]["state"]
    if (hashlib.sha256(raw).hexdigest() != row["sha256"] or len(raw) != int(row["bytes"])
            or int(row["milliseconds"]) < 0 or state != row["state"]
            or int(row["exit"]) != (0 if state == "COMPLETE" else 10)
            or data["walk"]["relation"] != "CALLERS" or data["walk"]["depth"] != depth):
        raise ValueError("Changed evidence or inconsistent query receipt")
    receipt = {**row, "records": len(data["records"]),
               "gaps": ",".join(data["completeness"].get("gaps", ())) or "-",
               "limitations": ",".join((data.get("unproven") or {}).get("limitations", ())) or "-"}
    if case is not None:
        receipt["record_sha256"] = routes.record_digest(data)
        receipt["shortest_tests"] = " ".join(sorted(routes.walk_support(case, row["label"], data))) or "-"
    return receipt


def observation[C: impact.Case | routes.Case, G](
    episode: Path, study: Study[C, G], reports: list[dict] | None = None
) -> dict:
    case = study.lookup(episode.parent.name)
    libraries = episode / "libraries"
    if case.name.startswith("ready-"):
        compiler_access.verify(libraries.resolve(strict=True))
    elif libraries.exists():
        raise ValueError("Unexpected compiler access in a source-tools comparison")
    arm = Arm(episode.name)
    name, project = workspace(case)
    root = reviews.checkout(name)
    clean(root, project.tree)
    with (episode / "session.tsv").open() as stream:
        [record] = csv.DictReader(stream, delimiter="\t")
    if ((record["case"], record["arm"], record["revision"], record["tree"])
            != (case.name, arm.value, project.revision, project.tree)
            or (episode / "task.txt").read_text() != study.instructions(case, arm)
            or (isinstance(case, routes.Case) and (episode / "files.tsv").read_text() != case.graph.file_inventory())
            or (episode / "changes.tsv").read_text() != impact.declarations(case)
            or (episode / "tests.tsv").read_bytes() != inventory(case)
            or (episode / "source").resolve(strict=True) != root / "src"):
        raise ValueError(f"Episode inputs changed: {episode}")
    choice = case.name.startswith("choice-")
    supplied = arm is Arm.KAST and not choice
    if (any((episode / file).is_file() != (choice and arm is Arm.KAST)
            for file in ("navigation.jsonl", "navigation-env.json")) or (choice and (episode / "evidence").exists())):
        raise ValueError("Unexpected access to Kast")
    work, timeout = session.timed_work(episode, len(case.roots) if supplied else 0)
    if choice:
        if arm is Arm.KAST:
            optional_cli.verify_skill(episode / "navigation")
        calls = optional_cli.audit(episode) if arm is Arm.KAST else []
        record["navigation"] = json.dumps(calls, separators=(",", ":"))
    complete = 0
    if supplied:
        with (episode / "queries.tsv").open() as stream:
            for row in csv.DictReader(stream, delimiter="\t"):
                receipt = walk_receipt(episode, row, study.DEPTH, case if isinstance(case, routes.Case) else None)
                if reports is not None:
                    reports.append({"case": case.name, "main": record["main"], "kast": record["kast"], **receipt})
                complete += row["state"] == "COMPLETE"
    return {**record, **asdict(work), "total_ms": work.total_ms, "complete_reports": complete,
            "timed_out": int(timeout), "task_sha256": study.fingerprint(case, arm),
            "answer": "" if timeout else (episode / "impact.txt").read_text()}


def controls() -> list[dict]:
    rows = []
    for name, defect in zip(impact.screen()[:3], ("omit", "extra", "distance"), strict=True):
        case = impact.catalog()[name]
        answer = [f"{f} {t} {d}" for (f, t), d in sorted(case.expected.items())]
        wrong = list(answer)
        if defect == "omit":
            wrong.pop()
        elif defect == "extra":
            test = next(f"T{i:03}" for i in range(1, 826) if f"T{i:03}" not in case.roots[0].tests)
            wrong.append(f"F01 {test} 1")
        else:
            wrong[0] = wrong[0][:-1] + str(int(wrong[0][-1]) % 3 + 1)
        for arm, body in ((Arm.SOURCE, answer), (Arm.KAST, wrong)):
            rows.append({"case": name, "arm": arm.value, "task_sha256": impact.fingerprint(case, arm),
                         "answer": "\n".join(body) + "\n"})
    return rows


def longer_proof(case: routes.Case) -> str:
    expected = case.expected
    for label, node in case.targets.items():
        single = routes.make_case(case.graph, "control", [node])
        for row in routes.example(single).splitlines():
            test, _, *steps = row.split()
            if expected[test] < len(steps):
                return " ".join([test, label, *steps])
    raise ValueError("No non-minimal proof found")


def route_controls(java: bool = False, core: bool = False, ready: bool = False, choice: bool = False) -> list[dict]:
    rows = []
    faults = ("omit", "extra", "wrong_file", "long", "repeat", "wrong_site")
    names = routes.java_screen() if java else routes.core_screen() if core else routes.screen()
    if ready:
        names = routes.ready_screen()
    if choice:
        names = [n.replace("routes-", "choice-") for n in routes.screen()]
    for name, fault in zip(names, faults, strict=True):
        case = routes.lookup(name)
        answer = routes.example(case)
        wrong = answer.splitlines()
        if fault == "omit":
            wrong.pop()
        elif fault == "extra":
            absent = min(case.graph.tests.keys() - case.expected.keys())
            wrong.append(f"{absent} F01 K001:1")
        elif fault == "long":
            proof = longer_proof(case)
            wrong = [proof if line.split()[0] == proof.split()[0] else line for line in wrong]
        elif fault == "repeat":
            wrong.append(wrong[0])
        else:
            items = wrong[0].split()
            file, line = items[2].split(":")
            items[2] = f"K999:{line}" if fault == "wrong_file" else f"{file}:999999"
            wrong[0] = " ".join(items)
        for arm, body in ((Arm.SOURCE, answer), (Arm.KAST, "\n".join(wrong) + "\n")):
            rows.append({"case": name, "arm": arm.value, "task_sha256": routes.fingerprint(case, arm),
                         "answer": body})
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--routes", action="store_true", help="Require a shortest proof per selected test")
    commands = parser.add_subparsers(required=True, dest="action")
    commands.add_parser("rebuild").add_argument("directory", type=Path)
    commands.add_parser("rebuild-java").add_argument("directory", type=Path)
    core = commands.add_parser("rebuild-core")
    core.add_argument("directory", type=Path)
    core.add_argument("--sources", type=Path, help="Directory containing a local http4k clone")
    start = commands.add_parser("prepare")
    start.add_argument("--run", type=Path, required=True)
    start.add_argument("--case", required=True)
    start.add_argument("--arm", choices=[a.value for a in Arm], required=True)
    start.add_argument("--model", required=True)
    start.add_argument("--libraries", type=Path, help="Pinned stock jars for the compiler-access check")
    finish = commands.add_parser("collect")
    finish.add_argument("--run", type=Path, required=True)
    finish.add_argument("--out", type=Path, required=True)
    finish.add_argument("--reports", type=Path, help="Also write an audit row per Kast query")
    control = commands.add_parser("controls")
    control.add_argument("--out", type=Path, required=True)
    family = control.add_mutually_exclusive_group()
    family.add_argument("--java", action="store_true")
    family.add_argument("--core", action="store_true")
    family.add_argument("--ready", action="store_true")
    family.add_argument("--choice", action="store_true")
    args = parser.parse_args()
    study = routes if args.routes else impact
    if args.action == "rebuild":
        rebuild(args.directory.resolve())
    elif args.action == "rebuild-java":
        rebuild_java(args.directory.resolve())
    elif args.action == "rebuild-core":
        rebuild_core(args.directory.resolve(), args.sources)
    elif args.action == "prepare":
        print(prepare(args.run.resolve(), study.lookup(args.case), Arm(args.arm), args.model, args.libraries))
    elif args.action == "collect":
        reports = []
        sessions = [f.parent for f in sorted(args.run.glob("*/*/session.tsv"))]
        if args.routes:
            rows = [observation(s, routes, reports) for s in sessions]
        else:
            rows = [observation(s, impact, reports) for s in sessions]
        if args.reports and not reports:
            parser.error("--reports needs Kast sessions")
        write(rows, args.out)
        if args.reports:
            write(reports, args.reports)
    else:
        if (args.java or args.core or args.ready or args.choice) and not args.routes:
            parser.error("Project-specific controls require --routes")
        write(route_controls(args.java, args.core, args.ready, args.choice) if args.routes else controls(), args.out)


if __name__ == "__main__":
    main()
