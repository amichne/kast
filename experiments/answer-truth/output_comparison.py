"""Compare direct retrieval by line, then grade each Kast answer in the units of its own question."""

from __future__ import annotations

import argparse
import csv
import json
import re
import subprocess
import tempfile
from collections import Counter
from collections.abc import Iterator, Sequence
from contextlib import contextmanager
from dataclasses import asdict, dataclass
from pathlib import Path

from closure_fixture import REPOSITORY, Json, NoAnswer, Reply, ask
from output_cases import CASES, Case, Edit, Rule
from output_workspaces import PROJECTS, git

# Git trees include the exact harness, compiler options and wrapper as well as the source.
TREES = {
    "jvm": "d8773cbe42450a5c5bca97a7a3f647de8cd62b48",
    "advent": "9203aba20b420bd463e40fc73b84506fbbdb247b",
    "picnic": "b69f2d6972e4e7bbe69d51be27427cef83b570d2",
    "json": "559c42453748a544dd2d729637fcc7609c2d6db4",
    "http": "9a55f607b4bd2323052593d7b4776ba0fac72dcb",
    "cli": "4f25776631507775b4849c3acfe0327423106745",
}


@dataclass(frozen=True)
class Outcome:
    state: str
    rows: tuple[str, ...]
    notes: tuple[str, ...] = ()


def compare(expected: Sequence[str], candidates: set[str]) -> tuple[int, int, int]:
    """A text search reports a line once. The Kast grade below counts every occurrence."""
    lines = {row.removeprefix("ref:") for row in expected}
    return len(lines), len(lines - candidates), len(candidates - lines)


def grade(case: Case, outcome: Outcome) -> str:
    if outcome.state == case.state and sorted(outcome.rows) == sorted(case.expected):
        return "MATCH"
    if outcome.state.startswith("PARTIAL") or outcome.state == "NOT_PROVEN":
        if outcome.state == case.state or Counter(outcome.rows) - Counter(case.expected):
            return "WRONG_ROWS"
        return "NOT_COMPLETE"
    return "WRONG_COMPLETE"


def require(condition: bool, reason: str) -> None:
    if not condition:
        raise ValueError(reason)


def proven(summary: Json) -> None:
    require(summary["failures"] == summary["omissions"] == summary["excluded_callback_calls"] == 0
            and summary["proof_model"]["id"] == "COMPILER_RESOLVED_STATIC_V1", "NO_COMPILER_PROOF")


def coverage(document: Json) -> str:
    proof = document["completeness"]
    state = proof["state"]
    require(state in ("COMPLETE", "PARTIAL") and isinstance(proof["gaps"], list), "COVERAGE")
    if state == "COMPLETE":
        require(not proof["gaps"] and not proof.get("reasons") and not proof.get("failures") and not proof.get("omissions"), "GAPS")
    return state


def query_keys(answer: Json) -> tuple[str, ...]:
    document = answer["document"]
    run = document["invocation"]
    require(answer["type"] == document["status"] == "COMPLETE" and document["coverage"]["exhaustive"] is True
            and not document["failures"] and not document["omissions"] and run["stop"]["type"] == "COMPLETED"
            and run["accumulated_row_count"] == len(document["items"])
            and run["preview"]["type"] == "INLINE", "QUERY_NOT_EXHAUSTIVE")
    return tuple(item["key"]["value"] for item in document["items"])


def site(row: Json) -> str:
    return f"{row['file']}:{row['line']}"


def paths(answer: Json) -> tuple[str, ...]:
    require(coverage(answer["seed_listing"]) == "COMPLETE", "SEED_NOT_COMPLETE")
    require(answer["value_paths_left"] == 0, "MORE_PATHS")
    if answer["completeness"]["state"] == "PARTIAL":
        require(sorted(answer["completeness"]["gaps"]) == ["NOT_EXHAUSTIVE", "PARTIAL_REPLY"], "OTHER_GAPS")
    rows = []
    stops: Counter[str] = Counter()
    for path in answer["value_paths"]:
        file = path["from"]["file"]

        def line(location: Json) -> int:
            require(location["file"] == file and location["placement"]["type"] == "PLACED", "FLOW_LOCATION")
            return location["placement"]["start"]["line"]

        steps = [f"{file}:{line(path['from'])}"]
        steps.extend(f"{step['edge']}@{line(step['to'])}" for step in path["steps"])
        stop = path["stop"]
        stops[stop["frontier"]] += 1
        steps.append(f"{stop['frontier']}@{line(stop['at'])}")
        rows.append(" ".join(steps))
    require(sorted(stops.items()) == sorted((f["frontier"], f["count"]) for f in answer["frontiers"]), "FRONTIERS")
    return tuple(rows)


def rule_rows(case: Case, answer: Json) -> tuple[str, ...]:
    rule = case.rule
    require(rule is not None and answer["rule"] == case.id and
            answer["constraint"] == asdict(rule_file(case.id, rule).constraint), "DIFFERENT_RULE")
    rows = [site(v) for v in answer["violations"]]
    rows.extend("ref:" + site(v) for v in answer["function_values"])
    rows.extend("unclassified:" + site(v) for v in answer["unclassified"])
    require(("baseline" in answer) == rule.baseline, "BASELINE")
    if rule.baseline:
        baseline = answer["baseline"]
        require(baseline["entries"] == 1, "BASELINE_SIZE")
        rows.append(f"accepted:{baseline['accepted_calls']}")
        for diff in baseline["differences"]:
            require(diff["declaration_key"] == ENTRY.declaration_key, "BASELINE_CALLER")
            rows.append(f"{diff['state']}:{diff['calls']}->{diff['found']}")
    return tuple(rows)


def project_rows(case: Case, answer: Json) -> tuple[str, ...]:
    match case.command[0]:
        case "uses":
            require(isinstance(answer["uses"], list) and isinstance(answer["callable_reference_sites"], list), "USES")
            return (*map(site, answer["uses"]), *("ref:" + site(r) for r in answer["callable_reference_sites"]))
        case "recipe":
            return tuple(f"{item['file']}:{item['name']}" for item in answer["items"])
        case "walk":
            walk = answer["walk"]
            depth = int(case.command[case.command.index("--depth") + 1])
            require(walk["relation"] == "CALLERS" and walk["depth"] == depth and walk["through_supers"] is False,
                    "DIFFERENT_WALK")
            parents = {(0, walk["subject"])}
            seen = set()
            rows = []
            for record in sorted(answer["records"], key=lambda r: r["depth"]):
                call = record["edge"]["site"]
                require(record["file"] == call["file"] and record["edge"]["meaning"] == "CALLERS", "WALK_SITE")
                parent = (record["depth"] - 1, record["edge"]["from"])
                identity = (parent, record["ref"], call["file"], call["start"])
                require(parent in parents and identity not in seen, "DISCONNECTED_OR_REPLAYED")
                parents.add((record["depth"], record["ref"]))
                seen.add(identity)
                rows.append(f"{record['depth']}:{site(record)}@{call['line']}")
            return tuple(rows)
        case "impact":
            return paths(answer)
        case "affected":
            changed, = answer["changed"]
            require(case.edit is not None and answer["base"] == "HEAD" and changed["file"] == case.edit.file
                    and changed["first"] <= case.edit.line <= changed["last"] and changed["uses_in_diff"] == 0
                    and not answer["removed"] and answer["unmapped_lines"] == 0,
                    "DIFFERENT_DIFF")
            if coverage(changed) == "COMPLETE":
                proven(changed["summary"])
            else:
                require(coverage(answer) == "PARTIAL", "UNPROVEN_DIFF")
            return (changed["name"], *changed["production"], *("test:" + s for s in changed["tests"]))
        case "rule":
            return rule_rows(case, answer)
        case _:
            raise ValueError("UNKNOWN_COMMAND")


def read(case: Case, reply: Reply) -> Outcome:
    """A rule can be NOT_PROVEN even with a complete reference list."""
    answer = reply.document
    try:
        if case.command[0] == "query":
            require(reply.exit == 0, "QUERY_EXIT")
            return Outcome("COMPLETE", query_keys(answer))
        state = coverage(answer)
        if state == "COMPLETE" and case.command[0] in ("walk", "uses", "recipe", "rule"):
            proven(answer["completeness"])
        if case.rule:
            partial = state == "PARTIAL"
            state = answer["result"]
            require(not partial or state != "PROVEN_ABSENT", "UNPROVEN_ABSENCE")
            expected_exit = {"VIOLATED": 12, "PROVEN_ABSENT": 0, "NOT_PROVEN": 10}[state]
            if partial:
                state = "PARTIAL_" + state
        else:
            expected_exit = 0 if state == "COMPLETE" else 10
        require(reply.exit == expected_exit, "EXIT_DISAGREES")
        rows = project_rows(case, answer)
        proof = answer["completeness"]
        notes = [*proof["gaps"], *proof.get("reasons", [])]
        if case.command[0] == "affected":
            changed = answer["changed"][0]["completeness"]
            notes = ["changed=" + changed["state"], *notes, *changed["gaps"], *changed.get("reasons", [])]
        return Outcome(state, rows, tuple(dict.fromkeys(notes)))
    except (KeyError, TypeError, IndexError) as error:
        raise ValueError(f"INVALID_ANSWER: {error}") from error


@dataclass(frozen=True)
class Target:
    declaration_key: str


@dataclass(frozen=True)
class Scope:
    directory: str
    source_policy: str = "PRODUCTION_ONLY"
    generated_sources: str = "INCLUDE"


@dataclass(frozen=True)
class Constraint:
    target: Target
    scope: Scope
    type: str = "NO_DIRECT_CALLS"


@dataclass(frozen=True)
class RuleFile:
    id: str
    constraint: Constraint
    type: str = "RULE_FILE"
    format: int = 1


def rule_file(label: str, rule: Rule) -> RuleFile:
    return RuleFile(label, Constraint(Target(rule.key), Scope(rule.directory)))


@dataclass(frozen=True)
class Entry:
    declaration_key: str
    calls: int


# Written from Shapes.kt, independent of the command being graded.
ENTRY = Entry("v1:function:app.refundOrder:()", 1)


@dataclass(frozen=True)
class Baseline:
    rule: str
    target: str
    entries: tuple[Entry, ...] = (ENTRY,)
    type: str = "RULE_BASELINE"
    format: int = 1


@contextmanager
def edited(workspace: Path, edit: Edit | None) -> Iterator[None]:
    if edit is None:
        yield
        return
    path = workspace / edit.file
    original = path.read_bytes()
    lines = original.splitlines(keepends=True)
    require(0 < edit.line <= len(lines) and lines[edit.line - 1].count(edit.old.encode()) == 1, "EDIT_DRIFT")
    lines[edit.line - 1] = lines[edit.line - 1].replace(edit.old.encode(), edit.new.encode())
    try:
        path.write_bytes(b"".join(lines))
        yield
    finally:
        path.write_bytes(original)


def search(case: Case, sources: dict[str, list[str]], brackets: bool = False) -> set[str]:
    """Unbounded call-shaped text hits plus references. Exclude the known declaration line."""
    args = case.command
    name = args[args.index("--name") + 1]
    declaration = f"{args[args.index('--file') + 1]}:{args[args.index('--line') + 1]}"
    pattern = re.compile(rf"\b{name}\s*\(|::\s*{name}\b" + (r"|\[" if brackets and name in ("get", "set") else ""))
    return {
        f"{path}:{number}"
        for path, lines in sources.items()
        for number, line in enumerate(lines, 1)
        if pattern.search(line) and not line.lstrip().startswith(("//", "/*", "*"))
    } - {declaration}


def run_case(kast: str, workspace: Path, case: Case, directory: Path) -> Outcome:
    def invoke(command: Sequence[str]) -> Reply:
        reply = ask(kast, workspace, command)
        if isinstance(reply, NoAnswer):
            raise ValueError(f"NO_ANSWER exit={reply.exit}")
        if reply.exit not in (0, 10, 12):
            reason = reply.document.get("document", reply.document)
            raise ValueError(f"exit={reply.exit} {reason.get('type')} {reason.get('failure')}")
        return reply

    args = list(case.command)
    if case.rule:
        file = directory / "rule.json"
        file.write_text(json.dumps(asdict(rule_file(case.id, case.rule))), encoding="utf-8")
        args.append(str(file))
        if case.rule.baseline:
            baseline = directory / "baseline.json"
            baseline.write_text(json.dumps(asdict(Baseline(case.id, case.rule.key))), encoding="utf-8")
            args += ["--baseline", str(baseline)]
    if case.prerequisite:
        kept = invoke(case.prerequisite)
        require(kept.exit == 0 and coverage(kept.document) == "COMPLETE", "INCOMPLETE_OPERAND")
        proven(kept.document["completeness"])
        args.append(kept.document["result"])
    with edited(workspace, case.edit):
        return read(case, invoke(args))


def installed(kast: str) -> tuple[str, str]:
    main = git(REPOSITORY, "rev-parse", "origin/main").decode().strip()
    version = subprocess.check_output([kast, "--version"], text=True).strip()
    build = json.loads(subprocess.check_output([kast, "status", "--json"]))["installedBuild"]
    require(build["state"] == "VERIFIED" and build["value"]["mainRevision"] == main
            and build["value"]["version"] == version, "KAST_BUILD_DIFFERS_FROM_ORIGIN_MAIN")
    return main, version


def clean(root: Path, project: str) -> None:
    require(git(root, "rev-parse", "--show-toplevel").decode().strip() == str(root)
            and git(root, "rev-parse", "HEAD^{tree}").decode().strip() == TREES[project]
            and not git(root, "status", "--porcelain", "--untracked-files=all"), f"WRONG_WORKSPACE {project}")


def run(kast: str, workspaces: Path, projects: Sequence[str], out: Path) -> int:
    main, version = installed(kast)
    verdicts: Counter[str] = Counter()
    with out.open("x", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream, delimiter="\t", lineterminator="\n")
        writer.writerow(("main", "kast", "project", "tree", "case", "verb", "state",
                         "expected_lines", "name_missed", "name_extra", "with_brackets_missed", "with_brackets_extra",
                         "qualifications", "evidence", "verdict"))
        for project in projects:
            workspace = workspaces / project
            clean(workspace, project)
            files = git(workspace, "ls-files", "-z", "*.java", "*.kt").decode().strip("\0").split("\0")
            sources = {name: (workspace / name).read_text(encoding="utf-8").splitlines() for name in files}
            cases = [c for c in CASES if c.project == project]
            require(bool(cases), f"NO_CASES {project}")
            try:
                with tempfile.TemporaryDirectory(dir=workspaces) as tmp:
                    for case in cases:
                        verb = case.command[0]
                        counts = ("",) * 5
                        if verb == "uses":
                            simple = compare(case.expected, search(case, sources))
                            wider = compare(case.expected, search(case, sources, brackets=True))
                            counts = (*simple, *wider[1:])
                        try:
                            answer = run_case(kast, workspace, case, Path(tmp))
                            verdict = grade(case, answer)
                        except (ValueError, KeyError, subprocess.TimeoutExpired) as error:
                            answer = Outcome("NO_ANSWER", (str(error)[:180],))
                            verdict = "NO_ANSWER"
                        verdicts[verdict] += 1
                        print(project, case.id, verdict, answer.state, flush=True)
                        writer.writerow((main, version, project, TREES[project], case.id, verb, answer.state,
                                         *counts, " | ".join(answer.notes), " | ".join(sorted(answer.rows)), verdict))
                        stream.flush()
            finally:
                subprocess.run([kast, "stop"], cwd=workspace, check=True, timeout=120)
                clean(workspace, project)
    print(dict(verdicts))
    return int(not verdicts or set(verdicts) != {"MATCH"})


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workspaces", type=Path, required=True)
    parser.add_argument("--project", action="append", choices=PROJECTS, help="repeat to select several, default jvm")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--kast", default="kast")
    args = parser.parse_args()
    return run(args.kast, args.workspaces.resolve(), list(dict.fromkeys(args.project or ["jvm"])), args.out)


if __name__ == "__main__":
    raise SystemExit(main())
