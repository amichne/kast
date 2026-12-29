"""Select cross-file changes and verify a shortest compiler-resolved call path for each CI test."""

import csv
import functools
import hashlib
import json
import os
import re
from collections import defaultdict, deque
from dataclasses import dataclass, replace
from pathlib import Path

import change_impact as impact
import compiler_access
import optional_cli
from change_sets import SOLVED
from name_frequency import Arm
from navigation import Record

KEY = impact.KEY.with_name("routes.tsv")
CORE_KEY = KEY.with_name("routes-core.tsv")
DEPTH = 4
JAVA = {"gson": ("Gson", 6), "lang": ("Apache Commons Lang", 12)}


def freeze(events: Path, key: Path) -> None:
    """Compact the compiler graph. Preserve all possible targets at each source line."""
    names, tests, calls = impact.compiler_events(events)
    ids = {node: i for i, node in enumerate(sorted(names), 1)}
    downstream = defaultdict(list)
    for caller, callee, line in sorted(calls):
        downstream[caller].append(f"{line}:{ids[callee]}")
    with key.open("x", newline="") as out:
        writer = csv.writer(out, delimiter="\t", lineterminator="\n")
        writer.writerow(("id", "declaration", "name", "test", "calls"))
        for node, i in ids.items():
            writer.writerow((i, node, names[node], tests.get(node, "-"), " ".join(downstream[node]) or "-"))


@dataclass(frozen=True)
class Graph:
    names: dict[str, str]
    tests: dict[str, str]
    files: dict[str, str]
    forward: dict[str, dict[str, set[str]]]
    callers: dict[str, set[str]]
    sites: dict[str, set[str]]

    def file_inventory(self) -> str:
        return "id\tfile\n" + "".join(f"{label}\t{file}\n" for file, label in self.files.items())


def read(key: Path) -> Graph:
    with key.open() as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    nodes = {row["id"]: row["declaration"] for row in rows}
    names = {row["declaration"]: row["name"] for row in rows}
    tests = {row["test"]: row["declaration"] for row in rows if row["test"] != "-"}
    files = sorted({node.rsplit(":", 1)[0] for node in names})
    labels = {file: f"K{i:03}" for i, file in enumerate(files, 1)}
    forward: dict[str, dict[str, set[str]]] = defaultdict(lambda: defaultdict(set))
    callers, sites = defaultdict(set), defaultdict(set)
    for row in rows:
        caller = row["declaration"]
        label = labels[caller.rsplit(":", 1)[0]]
        for call in row["calls"].split():
            if call != "-":
                line, target = call.split(":")
                site, callee = f"{label}:{line}", nodes[target]
                forward[caller][site].add(callee)
                callers[callee].add(caller)
                sites[callee].add(site)
    return Graph(names, tests, labels, forward, callers, sites)


@dataclass(frozen=True)
class Case(impact.Changes):
    graph: Graph

    @property
    def project(self) -> str:
        prefix = self.name.split("-", 1)[0]
        return prefix if prefix == "core" or prefix in JAVA else "kotlinpoet"

    @property
    def expected(self) -> dict[str, int]:
        result = {}
        for root in self.roots:
            for test, depth in root.tests.items():
                result[test] = min(result.get(test, depth), depth)
        return result

    @property
    def targets(self) -> dict[str, str]:
        return {label: f"{r.file}:{r.line}" for label, r in self.labelled}


def distances(graph: Graph, root: str) -> dict[str, int]:
    depth = impact.walk(root, graph.callers, DEPTH)
    return {test: depth[node] for test, node in graph.tests.items() if node in depth}


def make_case(graph: Graph, name: str, selected: list[str]) -> Case:
    roots = []
    for node in selected:
        file, line = node.rsplit(":", 1)
        roots.append(impact.Root(graph.names[node], file, int(line), len(graph.sites[node]), distances(graph, node)))
    return Case(name, tuple(roots), graph)


@functools.cache
def catalog() -> dict[str, Case]:
    """Freeze the selection rule without inspecting either agent's performance or Kast's answers."""
    return select(read(KEY), "routes")


@functools.cache
def ready_catalog() -> dict[str, Case]:
    return variant("ready")


@functools.cache
def choice_catalog() -> dict[str, Case]:
    return variant("choice")


def variant(prefix: str) -> dict[str, Case]:
    cases = {}
    for original in catalog().values():
        name = original.name.replace("routes-", f"{prefix}-")
        cases[name] = replace(original, name=name)
    return cases


def ready_screen() -> list[str]:
    outside = sorted((c for c in catalog().values() if c.name not in screen()),
                     key=lambda c: (sum(c.expected.values()), c.name))
    seed = "compiler-ready-20261229:"
    return [min(outside[i:i+2], key=lambda c: hashlib.sha256((seed + c.name).encode()).digest())
            .name.replace("routes-", "ready-") for i in range(0, len(outside), 2)]


@functools.cache
def core_catalog() -> dict[str, Case]:
    return select(read(CORE_KEY), "core", deep_roots=4)


def select(graph: Graph, prefix: str, *, deep_roots: int = impact.WIDTH) -> dict[str, Case]:
    reach = {}
    deep = set()
    for root, name in graph.names.items():
        if root == impact.CALIBRATION or not root.startswith("src/main/") or not name.isidentifier():
            continue
        tests = distances(graph, root)
        if len(tests) >= 10 and max(tests.values()) >= 2:
            reach[root] = set(tests)
            if max(tests.values()) >= 3:
                deep.add(root)
    cases, remaining = {}, set(reach)
    while len(remaining) >= impact.WIDTH:
        picks, owners, covered = [], set(), set()
        direct = 0
        for _ in range(impact.WIDTH):
            need_deep = deep_roots - len(deep.intersection(picks)) == impact.WIDTH - len(picks)
            eligible = [r for r in remaining if r.rsplit(":", 1)[0] not in owners and (not need_deep or r in deep)]
            if not eligible:
                break
            if direct <= SOLVED.sites:
                root = min(eligible, key=lambda r: (-len(graph.sites[r]), r))
            else:
                root = min(eligible, key=lambda r: (-len(reach[r] - covered), -len(reach[r] & covered), r))
            owners.add(root.rsplit(":", 1)[0])
            direct += len(graph.sites[root])
            remaining.remove(root)
            picks.append(root)
            covered.update(reach[root])
        if len(picks) != impact.WIDTH or direct <= SOLVED.sites:
            break
        name = f"{prefix}-{len(cases) + 1:02}"
        cases[name] = make_case(graph, name, picks)
    return cases


def diverse(cases: list[Case], count: int) -> list[Case]:
    """Cover as many previously unseen tests as possible in each external replication."""
    available = {case.name: case for case in cases}
    tests = {case.name: case.expected for case in cases}
    if count > len(available):
        raise ValueError("Insufficient change sets")
    result, seen = [], set()
    for _ in range(count):
        pick = min(available, key=lambda n: (-len(tests[n].keys() - seen), -sum(tests[n].values()), n))
        result.append(available.pop(pick))
        seen.update(tests[pick])
    return result


def screen() -> list[str]:
    return stratified(catalog(), "routes-20261229:")


def core_screen() -> list[str]:
    return stratified(core_catalog(), "routes-core-20261229:")


def stratified(cases: dict[str, Case], seed: str) -> list[str]:
    ordered = sorted(cases.values(), key=lambda c: (sum(c.expected.values()), c.name))
    return [min(ordered[i * len(ordered) // 6:(i + 1) * len(ordered) // 6],
                key=lambda c: hashlib.sha256((seed + c.name).encode()).digest()).name for i in range(6)]


def java_key(project: str) -> Path:
    return KEY.with_name(f"routes-{project}.tsv")


@functools.cache
def java_catalog() -> dict[str, Case]:
    result = {}
    for project, (_, count) in JAVA.items():
        cases = list(select(read(java_key(project)), project).values())
        result.update((case.name, case) for case in diverse(cases, count))
    return result


def by_size(project: str) -> list[Case]:
    return sorted((c for c in java_catalog().values() if c.project == project),
                  key=lambda c: (sum(c.expected.values()), c.name))


def java_screen() -> list[str]:
    picks = []
    for project in JAVA:
        cases = by_size(project)
        for i in range(0, len(cases), 3):
            picks.append(min(cases[i:i+3],
                             key=lambda c: hashlib.sha256(("routes-java-20261229:" + c.name).encode()).digest()).name)
    return picks


def java_tracers() -> list[str]:
    return [by_size(project)[0].name for project in JAVA]


def lookup(name: str) -> Case:
    if name.startswith("choice-"):
        return choice_catalog()[name]
    if name.startswith("ready-"):
        return ready_catalog()[name]
    if name.startswith("core-"):
        return core_catalog()[name]
    return (java_catalog() if name.split("-", 1)[0] in JAVA else catalog())[name]


@dataclass(frozen=True)
class Grade:
    required: int
    valid_by_depth: tuple[int, ...]
    missed: int
    extra: int
    broken: int
    long: int
    invalid: int

    @property
    def valid(self) -> int:
        return sum(self.valid_by_depth)

    @property
    def quality(self) -> float:
        return self.valid / (self.required + self.extra + self.invalid)

    @property
    def exact_selection(self) -> bool:
        return self.missed == self.extra == self.invalid == 0

    @property
    def exact(self) -> bool:
        return self.exact_selection and self.valid == self.required


def selections(case: Case, answer: str) -> tuple[dict[str, tuple[str, list[str]]], set[str], int]:
    """Parse the tests the plan would run, before checking whether their proofs are valid."""
    observed = {}
    invalid, duplicates = 0, set()
    test_id = r"T[0-9]{3,4}" if any(len(t) > 4 for t in case.graph.tests) else r"T[0-9]{3}"
    pattern = re.compile("(" + test_id + r")\s+(F[0-9]{2})((?:\s+K[0-9]{3}:[1-9][0-9]*)+)")
    for row in answer.splitlines():
        if not row.strip():
            continue
        match = pattern.fullmatch(row.strip())
        if not match:
            invalid += 1
            continue
        test, label, path = match.groups()
        if test in observed:
            invalid += 1
            duplicates.add(test)
        else:
            observed[test] = label, path.split()
    return observed, duplicates, invalid


def score(case: Case, answer: str) -> Grade:
    """A test gets credit only once, for a connected path ending at the named change."""
    observed, duplicates, invalid = selections(case, answer)
    required, targets = case.expected, case.targets
    valid = [0] * DEPTH
    broken = longer = 0
    for test in (observed.keys() & required.keys()) - duplicates:
        label, steps = observed[test]
        current = {case.graph.tests[test]}
        for site in steps:
            current = {end for start in current for end in case.graph.forward.get(start, {}).get(site, ())}
        if targets.get(label) not in current:
            broken += 1
        elif len(steps) != required[test]:
            longer += 1
        else:
            valid[required[test] - 1] += 1
    return Grade(len(required), tuple(valid), len(required.keys() - observed.keys()), len(observed.keys() - required.keys()),
                 broken, longer, invalid)


def example(case: Case) -> str:
    """Construct a positive control from the forward edges independently of the selector's reverse traversal."""
    target = {node: label for label, node in case.targets.items()}
    rows = []
    for test, origin in sorted(case.graph.tests.items()):
        todo, seen = deque([(origin, [])]), {origin}
        while todo:
            here, path = todo.popleft()
            if here in target:
                rows.append(" ".join((test, target[here], *path)))
                break
            if len(path) < DEPTH:
                for site, endpoints in sorted(case.graph.forward.get(here, {}).items()):
                    for node in sorted(endpoints - seen):
                        todo.append((node, [*path, site]))
                        seen.add(node)
    return "\n".join(rows) + "\n"


def record_digest(walk: dict) -> str:
    """Compare the multiset of directed caller records for a fixed target across fresh workspaces."""
    declarations = {}
    for row in walk["records"]:
        identity = {k: v for k, v in row.items() if k not in ("depth", "ref", "edge")}
        if declarations.setdefault(row["ref"], identity) != identity:
            raise ValueError("One caller reference identifies different declarations")
    subject = walk["walk"]["subject"]
    records = []
    for row in walk["records"]:
        edge = row["edge"]
        if edge["from"] != subject and edge["from"] not in declarations:
            # An incomplete walk can lack the information needed for comparison.
            return "-"
        callee = "subject" if edge["from"] == subject else declarations[edge["from"]]
        item = [row["depth"], declarations[row["ref"]], {**edge, "from": callee}]
        records.append(json.dumps(item, sort_keys=True, separators=(",", ":")))
    return hashlib.sha256("\n".join(sorted(records)).encode()).hexdigest()


def walk_support(case: Case, label: str, walk: dict) -> set[str]:
    """Find shortest proofs present in both graphs without using a participant answer."""
    graph = case.graph
    callers = defaultdict(set)
    for caller, calls in graph.forward.items():
        for line, callees in calls.items():
            for callee in callees:
                callers[callee, line, graph.names[caller]].add(caller)
    edges = defaultdict(list)
    for record in walk["records"]:
        edge = record["edge"]
        site = edge.get("site")
        if site and site["file"] == record["file"] and site["file"] in graph.files:
            line = f'{graph.files[site["file"]]}:{site["line"]}'
            edges[edge["from"]].append((line, record["name"], record["ref"]))

    # Keep both identities at every step. Unrelated records at plausible lines cannot form a path.
    current = {(case.targets[label], walk["walk"]["subject"])}
    tests = {node: test for test, node in graph.tests.items()}
    expected = case.expected
    supported = set()
    for depth in range(1, DEPTH + 1):
        current = {(caller, ref) for callee, ident in current for line, name, ref in edges[ident]
                   for caller in callers[callee, line, name]}
        for caller, _ in current:
            test = tests.get(caller)
            if test is not None and expected.get(test) == depth:
                supported.add(test)
    return supported


def invoke_key(core: bool) -> Path:
    return KEY.with_name("invoke-core.tsv" if core else "invoke-kotlinpoet.tsv")


def through_invoke(case: Case, implicit: dict[str, set[str]]) -> set[str]:
    """Find tests with any path of up to four calls that uses at least one implicit invoke."""
    current = {(node, False) for node in case.targets.values()}
    reached = set()
    for _ in range(DEPTH):
        direct = {(caller, used) for node, used in current for caller in case.graph.callers.get(node, ())}
        indirect = {(caller, True) for node, _ in current for caller in implicit.get(node, ())}
        current = direct | indirect
        reached.update(node for node, used in current if used)
    return {test for test, node in case.graph.tests.items() if node in reached}


def unambiguous(case: Case, answer: str, excluded: set[str]) -> Grade:
    """Rescore only the remaining tests. Never use this diagnostic for admission."""
    roots = tuple(replace(r, tests={t: d for t, d in r.tests.items() if t not in excluded}) for r in case.roots)
    kept = [row for row in answer.splitlines() if row.strip() and row.split()[0] not in excluded]
    return score(replace(case, roots=roots), "\n".join(kept))


def inventory(case: Case) -> bytes:
    if case.project == "kotlinpoet":
        return impact.TESTS.read_bytes()
    lines = ["test\tfile\tline\tname\n"]
    for test, node in sorted(case.graph.tests.items(), key=lambda pair: int(pair[0][1:])):
        file, line = node.rsplit(":", 1)
        lines.append(f"{test}\t{file}\t{line}\t{case.graph.names[node]}\n")
    return "".join(lines).encode()


def instructions(case: Case, arm: Arm) -> str:
    project = "http4k core" if case.project == "core" else "KotlinPoet"
    language = "Kotlin"
    semantics = (
        "Use static Kotlin resolution in this checkout. Count explicit function call expressions, including "
        "overloads, extensions, implicit receivers and calls with trailing lambdas. Calls inside lambdas "
        "belong to the enclosing named function. Include production and test helpers. Exclude constructors, "
        "property reads, operator or infix syntax, function references, unresolved dynamic calls and runtime "
        "dispatch to overrides. Only Kotlin sources count.\n"
    )
    if case.project in JAVA:
        project, language = JAVA[case.project][0], "Java"
        semantics = (
            "Use static Java resolution in this checkout. Count explicit method calls, including overloads, "
            "static imports and calls with implicit receivers. Calls inside lambdas belong to the enclosing "
            "method. Methods of nested classes have their own calls. Include production and test helpers. "
            "Exclude constructors, initializers, method references and runtime dispatch to overrides. "
            "Only Java sources count. Use the exact test IDs in the inventory, including four-digit IDs.\n"
        )
    text = (
        f"Plan regression tests for one {project} change set. A reviewer needs a concrete reason "
        "to run each test. From tests.tsv, select every test that reaches ANY declaration in changes.tsv "
        f"by one to four direct {language} calls. Give ONE shortest call path per selected test, minimizing "
        "over all five changes together. Any equally short path to any tied change is acceptable. "
        "Omit unreachable tests and tests needing five or more calls.\n"
        f"{semantics}"
        "Write impact.txt with one whitespace-separated row per selected test. Write the test ID, "
        "the reached change ID, then each CALL SITE in order from test to change. Each site is a file ID "
        "from files.tsv and the 1-based line of the called name token in that caller. Do not use declaration "
        "lines as substitutes. For example, T123 F02 K015:54 K002:77 would mean that T123 calls a helper "
        "on line 54 of K015 and that helper calls F02 on line 77 of K002. "
        "No header, duplicates or comments. Row order is immaterial. Test and change inventories give "
        "declaration lines. You may script the entire job, including writing the final file.\n\n"
    ) + impact.declarations(case)
    if case.name.startswith("ready-"):
        text += (
            "\nThe stock Kotlin 1.8.21 compiler jars are in /opt/kotlin/compiler/ and the external "
            "dependencies for production and test sources are in /opt/kotlin/deps/. Use them if useful. "
            "Java 21 can launch a Java source file with java -cp '/opt/kotlin/compiler/*' File.java. "
            "This project targets JVM 17 with -Xjvm-default=all and opts into "
            "com.squareup.kotlinpoet.DelicateKotlinPoetApi.\n"
        )
    if arm is Arm.KAST and case.name.startswith("choice-"):
        return text + optional_cli.offer()
    if arm is Arm.KAST:
        text += (
            "\nYou also have raw kast walk --relation callers --depth 4 JSON in evidence/F01.json and "
            "so on. Check completeness and gaps. In each file walk.subject identifies the changed "
            "function. A record's ref is the caller and edge.from identifies the callee. edge.site "
            "is the call site. A declaration's line may start at an annotation or comment. Check kind, "
            "signature and overloads against source as needed. Process large files with scripts.\n"
        )
    return text


def fingerprint(case: Case, arm: Arm) -> str:
    inputs = compiler_access.MANIFEST.read_bytes() if case.name.startswith("ready-") else b""
    if case.name.startswith("choice-"):
        inputs = case.name.encode() + (optional_cli.manifest() if arm is Arm.KAST else b"")
    return hashlib.sha256(instructions(case, arm).encode() + inventory(case)
                          + case.graph.file_inventory().encode() + inputs).hexdigest()


def generate_tests() -> list[Record]:
    return specs(catalog())


def generate_ready_tests() -> list[Record]:
    return specs(ready_catalog())


def generate_choice_tests() -> list[Record]:
    return specs(choice_catalog())


def generate_java_tests() -> list[Record]:
    return specs(java_catalog())


def generate_core_tests() -> list[Record]:
    return specs(core_catalog())


def specs(cases: dict[str, Case]) -> list[Record]:
    return [{"description": f"{c.name} shortest CI paths", "vars": {"case_id": c.name, "task": instructions(c, Arm.SOURCE)}}
            for c in cases.values()]


def question(context: Record) -> Case:
    case = lookup(context["vars"]["case_id"])
    if context["vars"]["task"].strip() != instructions(case, Arm.SOURCE).strip():
        raise ValueError("Changed task")
    return case


def call_api(prompt: str, options: Record, context: Record) -> Record:
    case = question(context)
    arm = Arm(options["config"]["arm"])
    with Path(os.environ["ROUTE_SUBMISSIONS"]).open() as stream:
        [row] = [r for r in csv.DictReader(stream, delimiter="\t") if r["case"] == case.name and r["arm"] == arm.value]
    if prompt.strip() != context["vars"]["task"].strip() or row["task_sha256"] != fingerprint(case, arm):
        raise ValueError("Changed prompt, evidence instructions or inventories")
    return {"output": row["answer"]}


def get_assert(output: object, context: Record) -> Record:
    if not isinstance(output, str):
        raise ValueError("Expected the submitted text")
    grade = score(question(context), output)
    return {"pass": grade.exact, "score": grade.quality,
            "reason": f"{grade.valid}/{grade.required} shortest proofs, {grade.missed} omitted, {grade.extra} extra, "
                      f"{grade.broken} disconnected, {grade.long} longer and {grade.invalid} invalid rows"}
