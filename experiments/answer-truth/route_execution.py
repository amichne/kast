"""Check which submitted test omissions correspond to observed KotlinPoet method entries."""

import argparse
import csv
import json
import os
import shutil
import subprocess
from collections import defaultdict
from pathlib import Path

import ci_routes as routes
import route_report
from change_impact import TESTS
from overload_workspaces import POET, clean

HERE = Path(__file__).resolve().parent


def instrument(text: str, spans: list[tuple[str, str, int, int]]) -> str:
    # Kotlin PSI counts UTF-16 code units. Insert no new lines or implicit receivers.
    data = text.encode("utf-16-le")
    boundary = len(data) // 2
    for tag, kind, start, end in sorted(spans, key=lambda s: -s[2]):
        if not 0 <= start < end <= boundary:
            raise ValueError("Overlapping or invalid body range")
        boundary = start
        body = data[2 * start:2 * end].decode("utf-16-le")
        call = f'probe.Trace.hit("{tag}"); '
        if kind == "expression":
            replacement = "kotlin.run { " + call + body + " }"
        elif kind == "block" and body.startswith("{") and body.endswith("}"):
            replacement = "{ " + call + body[1:]
        else:
            raise ValueError("Expected a block or expression body")
        data = data[:2 * start] + replacement.encode("utf-16-le") + data[2 * end:]
    return data.decode("utf-16-le")


def targets() -> dict[str, str]:
    return {node: f"{case.name}/{label}" for case in routes.catalog().values()
            for label, node in case.targets.items()}


def prepare(root: Path, src: Path, build: Path) -> set[str]:
    pending = targets()
    abstract = set()
    raw = subprocess.check_output(["java", "-Xmx1200m", "-cp", (build / "compiler.cp").read_text(),
                                   str(HERE / "ImpactGraph.java"), str(build / "test.cp"), "--bodies"],
                                  cwd=root, text=True)
    files = defaultdict(list)
    for line in raw.splitlines():
        node, kind, start, end = line.split("\t")
        if node not in pending:
            continue
        tag = pending.pop(node)
        if kind == "abstract":
            abstract.add(tag)
        else:
            files[node.rsplit(":", 1)[0]].append((tag, kind, int(start), int(end)))
    if pending:
        raise ValueError(f"Missing functions {pending}")
    shutil.copytree(root / "src/main", src / "src/main")
    for file, spans in files.items():
        path = src / file
        path.write_text(instrument(path.read_text(), spans))
    return abstract


def load(path: Path) -> dict[str, tuple[str, str]]:
    with path.open() as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    data = {r["test"]: (r["runs"], r["entered"]) for r in rows}
    if len(data) != len(rows) or data.keys() != next(iter(routes.catalog().values())).graph.tests.keys():
        raise ValueError("Missing, unknown or repeated tests")
    return data


def entries_by_change(traced: dict, allowed: set[str]) -> dict[str, set[str]]:
    result = defaultdict(set)
    for test, (runs, entries) in traced.items():
        if runs in ("ignored", "abstract"):
            if entries != "-":
                raise ValueError("Inactive test with method entries")
        elif int(runs) <= 0:
            raise ValueError("Invalid run count")
        if entries != "-":
            for tag in entries.split():
                if tag not in allowed:
                    raise ValueError("Unexpected entry")
                result[tag].add(test)
    return dict(result)


def compare(plain: dict, traced: dict, allowed: set[str]) -> dict[str, set[str]]:
    if plain != {test: (runs, "-") for test, (runs, _) in traced.items()}:
        raise ValueError("Different outcomes or probes present in original")
    return entries_by_change(traced, allowed)


def coverage(case: routes.Case, answer: str, hits: dict[str, set[str]]) -> dict:
    selected = routes.selections(case, answer)[0].keys()
    observed = {label: hits[f"{case.name}/{label}"] for label in case.targets if f"{case.name}/{label}" in hits}
    any_hit = set().union(*observed.values())
    required = case.expected.keys() & any_hit
    return {"required_entered": len(required), "entered": len(any_hit), "observed_changes": len(observed),
            "omitted_entered": sorted(required - selected),
            "uncovered": sorted(label for label, tests in observed.items() if not tests & selected)}


def execute(run: Path, work: Path) -> None:
    root = run / "work" / POET.module
    clean(root, POET.tree)
    build = run / "api" / POET.module / "build"
    jars = [p for p in (build / "test.cp").read_text().split(os.pathsep) if p.endswith(".jar")]
    work.mkdir()
    abstract = prepare(root, work, build)
    helpers, instrumented = work / "runner", work / "instrumented"
    subprocess.run(["javac", "-proc:none", "-cp", os.pathsep.join(jars), "-d", helpers, HERE / "Trace.java"],
                   check=True)
    classes = root / "build/classes"
    for mode, main in [("plain", classes / "kotlin/main"), ("traced", instrumented)]:
        if mode == "traced":
            subprocess.run(["java", "-Xmx1800m", "-cp", (build / "compiler.cp").read_text(),
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-reflect", "-no-stdlib",
                            "-jvm-target", "17", "-module-name", POET.module, "-Xjvm-default=all",
                            "-opt-in=com.squareup.kotlinpoet.DelicateKotlinPoetApi",
                            "-classpath", os.pathsep.join([str(helpers), *jars]), "-d", main,
                            work / "src/main/java"], check=True)
        cp = [helpers, classes / "kotlin/test", classes / "java/test", main, *jars]
        subprocess.run(["java", "-ea", "-Xmx1000m", "-cp", os.pathsep.join(map(str, cp)), "probe.Trace",
                        TESTS.resolve(), work / f"{mode}.tsv"], cwd=root, check=True)
    hits = compare(load(work / "plain.tsv"), load(work / "traced.tsv"), set(targets().values()) - abstract)
    print(json.dumps({"abstract": sorted(abstract), "unobserved": sorted(set(targets().values()) - hits.keys())}))
    clean(root, POET.tree)


def analyze(table: Path) -> dict:
    hits = compare(load(HERE / "routes-entries-plain.tsv"), load(HERE / "routes-entries.tsv"),
                   set(targets().values()) - {"routes-03/F03"})
    cases = routes.catalog()
    with table.open() as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    route_report.paired(rows, list(cases))
    result = {}
    for arm in ("source", "kast"):
        items = {r["case"]: coverage(cases[r["case"]], r["answer"], hits) for r in rows if r["arm"] == arm}
        result[arm] = {k: sum(item[k] for item in items.values())
                       for k in ("required_entered", "entered", "observed_changes")}
        for field in ("omitted_entered", "uncovered"):
            result[arm][field] = sum(len(item[field]) for item in items.values())
            result[arm][field + "_by_case"] = {name: item[field] for name, item in items.items() if item[field]}
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    rebuild = commands.add_parser("rebuild")
    rebuild.add_argument("run", type=Path)
    rebuild.add_argument("work", type=Path)
    report = commands.add_parser("report")
    report.add_argument("table", type=Path)
    args = parser.parse_args()
    if args.command == "rebuild":
        execute(args.run.resolve(), args.work.resolve())
    else:
        print(json.dumps(analyze(args.table), indent=2))
