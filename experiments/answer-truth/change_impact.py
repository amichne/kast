"""Plan test selection from compiler bindings and grade one submitted CI matrix per case."""

import csv
import functools
import hashlib
import os
import re
from collections import defaultdict, deque
from dataclasses import dataclass
from pathlib import Path

from change_sets import SOLVED
from name_frequency import Arm
from navigation import Record

KEY = Path(__file__).with_name("cases") / "impact.tsv"
TESTS = KEY.with_name("impact-tests.tsv")
DEPTH = 3
WIDTH = 5
CALIBRATION = "src/main/java/com/squareup/kotlinpoet/FunSpec.kt:531"


@dataclass(frozen=True)
class Root:
    name: str
    file: str
    line: int
    direct_lines: int
    tests: dict[str, int]


@dataclass(frozen=True)
class Changes:
    name: str
    roots: tuple[Root, ...]

    @property
    def labelled(self):
        return [(f"F{i:02}", item) for i, item in enumerate(self.roots, 1)]


@dataclass(frozen=True)
class Case(Changes):
    @property
    def expected(self) -> dict[tuple[str, str], int]:
        return {(label, test): distance for label, root in self.labelled for test, distance in root.tests.items()}


def walk(root: str, callers: dict[str, set[str]], limit: int = DEPTH) -> dict[str, int]:
    queue = deque([root])
    distance = {root: 0}
    while queue:
        current = queue.popleft()
        if distance[current] == limit:
            continue
        for other in callers.get(current, ()):
            if other not in distance:
                distance[other] = distance[current] + 1
                queue.append(other)
    del distance[root]
    return distance


def compiler_events(graph: Path) -> tuple[dict[str, str], dict[str, str], set[tuple[str, str, int]]]:
    """Parse the Kotlin compiler's named declarations and unique call sites."""
    names, tests, calls = {}, set(), set()
    for row in graph.read_text().splitlines():
        kind, a, b, value = row.split("\t")
        if kind == "D" and a not in names and value in ("true", "false"):
            names[a] = b
            if value == "true":
                tests.add(a)
        elif kind == "C" and int(value) > 0:
            calls.add((a, b, int(value)))
        else:
            raise ValueError(f"Unexpected compiler event: {row}")
    if any(a not in names or b not in names for a, b, _ in calls):
        raise ValueError("A call has an unknown endpoint")
    ordered = sorted(tests, key=lambda t: (t.rsplit(":", 1)[0], int(t.rsplit(":", 1)[1])))
    ids = {test: f"T{i:03}" for i, test in enumerate(ordered, 1)}
    return names, ids, calls


def select(graph: Path, key: Path, inventory: Path) -> None:
    """Only compiler events enter the selector. The depth and grouping rule precede the agent runs."""
    names, ids, calls = compiler_events(graph)
    callers, sites = defaultdict(set), defaultdict(set)
    for a, b, line in calls:
        callers[b].add(a)
        sites[b].add((a.rsplit(":", 1)[0], line))
    with inventory.open("x", newline="") as out:
        writer = csv.writer(out, delimiter="\t", lineterminator="\n")
        writer.writerow(("test", "file", "line", "name"))
        for test in ids:
            writer.writerow((ids[test], *test.rsplit(":", 1), names[test]))
    by_file = defaultdict(list)
    reached, indirect = {}, {}
    for root, name in names.items():
        if root == CALIBRATION or not root.startswith("src/main/") or not name.isidentifier():
            continue
        reached[root] = {ids[t]: depth for t, depth in walk(root, callers).items() if t in ids}
        indirect[root] = sum(d > 1 for d in reached[root].values())
        if len(reached[root]) >= 5 and indirect[root]:
            by_file[root.rsplit(":", 1)[0]].append(root)
    with key.open("x", newline="") as out:
        writer = csv.writer(out, delimiter="\t", lineterminator="\n")
        writer.writerow(("case", "name", "file", "line", "direct_lines", "depth1", "depth2", "depth3"))
        for file, remaining in sorted(by_file.items()):
            number = 0
            while len(remaining) >= WIDTH:
                selected = []
                for root in sorted(remaining, key=lambda r: (-len(sites[r]), r))[:WIDTH]:
                    selected.append(root)
                    if sum(len(sites[r]) for r in selected) > SOLVED.sites:
                        break
                else:
                    break
                others = sorted(set(remaining) - set(selected), key=lambda r: (-indirect[r], r))
                selected.extend(others[:WIDTH - len(selected)])
                remaining = [r for r in remaining if r not in selected]
                if sum(indirect[r] for r in selected) < 20:
                    continue
                number += 1
                for r in selected:
                    groups = [" ".join(sorted(t for t, distance in reached[r].items() if distance == d)) or "-"
                              for d in range(1, DEPTH + 1)]
                    writer.writerow((f"impact-{Path(file).stem}-{number}", names[r], file,
                                     r.rsplit(":", 1)[1], len(sites[r]), *groups))


@functools.cache
def catalog() -> dict[str, Case]:
    groups = defaultdict(list)
    with KEY.open() as stream:
        for row in csv.DictReader(stream, delimiter="\t"):
            tests = {t: d for d in range(1, DEPTH + 1) for t in row[f"depth{d}"].split() if t != "-"}
            groups[row["case"]].append(Root(row["name"], row["file"], int(row["line"]), int(row["direct_lines"]), tests))
    return {name: Case(name, tuple(group)) for name, group in groups.items()}


def lookup(name: str) -> Case:
    return catalog()[name]


def screen() -> list[str]:
    ordered = sorted(catalog().values(), key=lambda c: (len(c.expected), c.name))
    return [min(ordered[i * len(ordered) // 6:(i + 1) * len(ordered) // 6],
                key=lambda c: hashlib.sha256(("impact-20261229:" + c.name).encode()).digest()).name for i in range(6)]


def declarations(case: Changes) -> str:
    return "label\tname\tfile\tline\n" + "".join(
        f"{label}\t{r.name}\t{r.file}\t{r.line}\n" for label, r in case.labelled
    )


def instructions(case: Case, arm: Arm) -> str:
    text = (
        "Build the CI test selection matrix for five production changes in KotlinPoet. "
        "For each function in changes.tsv below, find every test in tests.tsv that reaches it "
        "by one, two or three direct calls. Record the SHORTEST number of calls from that test to "
        "that exact declaration. A test may cover several changes. Include the pair for each one. "
        "Omit unreachable pairs and anything deeper than three calls.\n"
        "Use static Kotlin resolution of direct function calls in this checkout. Follow through "
        "production and test helpers, including overloads, extensions, implicit receivers and calls "
        "with a trailing lambda. Calls inside lambdas belong to the nearest enclosing named function. "
        "Exclude constructors, property reads, operator and infix syntax, function references, "
        "unresolved dynamic calls, and runtime dispatch to overrides. Only Kotlin sources count. "
        "The test inventory gives ID, file, declaration line and function name.\n"
        "Write impact.txt in the working directory with one whitespace-separated row per pair: "
        "change ID, test ID, shortest distance. Example format: F01 T001 2. "
        "No header, remarks, duplicates or empty results rows. Order is immaterial. "
        "You may use scripts to read source and write the matrix directly.\n\n"
    ) + declarations(case)
    if arm is Arm.KAST:
        text += (
            "\nYou also have raw JSON from kast walk --relation callers --depth 3 in evidence/F01.json "
            "and so on. Inspect completeness and gaps. The records include file, name, line, kind, "
            "edge and depth. A declaration line can start at a comment or annotation. Match function "
            "identity, check overloads and use source for any uncertainty. Process large reports with scripts.\n"
        )
    return text


def generate_tests() -> list[Record]:
    return [{"description": f"{c.name} CI test impact", "vars": {"case_id": c.name, "task": instructions(c, Arm.SOURCE)}}
            for c in catalog().values()]


def question(context: Record) -> Case:
    case = catalog()[context["vars"]["case_id"]]
    if context["vars"]["task"].strip() != instructions(case, Arm.SOURCE).strip():
        raise ValueError("Changed task")
    return case


@dataclass(frozen=True)
class Grade:
    missed: int
    extra: int
    wrong_depth: int
    invalid: int
    exact_functions: int
    omitted_tests: int
    unnecessary_tests: int

    @property
    def exact(self) -> bool:
        return self.missed == self.extra == self.wrong_depth == self.invalid == 0


def score(case: Case, answer: str) -> Grade:
    observed, invalid = {}, 0
    for raw in answer.splitlines():
        if not raw.strip():
            continue
        match = re.fullmatch(r"(F\d{2})\s+(T\d{3})\s+([123])", raw.strip())
        if not match or match.groups()[:2] in observed:
            invalid += 1
            continue
        label, test, distance = match.groups()
        observed[label, test] = int(distance)
    expected = case.expected
    missing, extra = expected.keys() - observed.keys(), observed.keys() - expected.keys()
    wrong = {pair for pair in observed.keys() & expected.keys() if observed[pair] != expected[pair]}
    affected = {label for label, _ in missing | extra | wrong}
    need, actual = {t for _, t in expected}, {t for _, t in observed}
    return Grade(len(missing), len(extra), len(wrong), invalid, sum(k not in affected for k, _ in case.labelled),
                 len(need - actual), len(actual - need))


def get_assert(output: object, context: Record) -> Record:
    if not isinstance(output, str):
        raise ValueError("Expected the submitted text")
    result = score(question(context), output)
    return {"pass": result.exact, "score": float(result.exact),
            "reason": f"{result.missed} missing, {result.extra} extra, {result.wrong_depth} wrong distances, "
                      f"{result.invalid} invalid rows"}


def call_api(prompt: str, options: Record, context: Record) -> Record:
    case = question(context)
    arm = Arm(options["config"]["arm"])
    table = Path(os.environ["IMPACT_SUBMISSIONS"])
    with table.open() as stream:
        [row] = [r for r in csv.DictReader(stream, delimiter="\t") if r["case"] == case.name and r["arm"] == arm.value]
    if (prompt.strip() != instructions(case, Arm.SOURCE).strip()
            or row["task_sha256"] != fingerprint(case, arm)):
        raise ValueError("Task or test inventory changed")
    return {"output": row["answer"]}


def fingerprint(case: Case, arm: Arm) -> str:
    return hashlib.sha256(instructions(case, arm).encode() + TESTS.read_bytes()).hexdigest()
