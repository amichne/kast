"""Predict failing test files in a second workspace. Grade against observed JUnit executions."""

import argparse
import difflib
import hashlib
import re
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
from xml.etree import ElementTree

import agent_navigation as study
from agent_navigation import DATA, Arm, Packet, Runner
from agent_review import holm
from review_placement import exact_mcnemar

REVISION = study.SELECTION_REVISION
SOURCE = Path("kotlin/engine/relation/contract/src")
HEADER = re.compile(r" *(?:(?:internal|public|override|private) +)?fun (?:[\w.]+\.)?(\w+)\([^)]*\): [^={]+ \{\s*")
TARGETS = DATA / "selection-targets.tsv"
OUTCOMES = DATA / "selection-failures.tsv"
FILE_COUNTS = DATA / "selection-files.tsv"
FIXTURE_ADVICE = (
    " Check shared setup as well as test bodies. Trace calls through helpers, property initializers and"
    " fixture constructors to the tests that instantiate them. Follow those paths until you can account"
    " for the test files, then check for unrelated matches."
)


def rank(text: str) -> bytes:
    return hashlib.sha256(("select-20261220/" + text).encode()).digest()


def choose(checkout: Path) -> tuple[Packet, ...]:
    names = Counter()
    for path in (checkout / SOURCE / "test").rglob("*.kt"):
        names.update(re.findall(r"\b(\w+)\(", path.read_text()))
    selected = {}
    for path in (checkout / SOURCE / "main").rglob("*.kt"):
        for n, line in enumerate(path.read_text().splitlines(), 1):
            if (match := HEADER.fullmatch(line)) and names[match[1]] >= 3:
                key = f"{path.relative_to(checkout)}:{n}:{match[1]}"
                if match[1] not in selected or rank(key) < rank(selected[match[1]]):
                    selected[match[1]] = key
    return tuple(Packet(f"select{i:02}", (selected[name],)) for i, name in enumerate(sorted(selected, key=rank), 1))


def instrument(checkout: Path, packets: tuple[Packet, ...]) -> str:
    """Emit a diff for a separate grader checkout. Never change the participants' working tree."""
    changes = defaultdict(dict)
    for packet in packets:
        path, line, _ = packet.targets[0].rsplit(":", 2)
        changes[path][int(line)] = packet.name
    diff = []
    for path, sites in sorted(changes.items()):
        original = (checkout / path).read_text().splitlines(keepends=True)
        changed = []
        for i, line in enumerate(original, 1):
            changed.append(line)
            if i in sites:
                indent = " " * (len(line) - len(line.lstrip()) + 4)
                guard = f'if (System.getenv("KAST_TRIAL") == "{sites[i]}") throw AssertionError("{sites[i]}")'
                changed.append(indent + guard + "\n")
        diff.extend(difflib.unified_diff(original, changed, "a/" + path, "b/" + path))
    return "".join(diff)


type Execution = tuple[str, str]


@dataclass(frozen=True)
class Suite:
    executions: frozenset[Execution]
    failures: frozenset[Execution]
    failed_files: frozenset[str]


def class_files(checkout: Path) -> dict[str, str]:
    classes = {}
    for path in (checkout / SOURCE / "test").rglob("*.kt"):
        for name in re.findall(r"^(?:internal |public )?class (\w+)\b", path.read_text(), re.MULTILINE):
            if name in classes:
                raise ValueError(f"Duplicate class: {name}")
            classes[name] = path.name
    return classes


def read_suite(checkout: Path, reports: Path) -> Suite:
    classes = class_files(checkout)
    executions, failures, files = set(), set(), set()
    for path in reports.glob("TEST-*.xml"):
        root = ElementTree.parse(path).getroot()
        counts = {key: int(root.attrib[key]) for key in ("tests", "skipped", "errors", "failures")}
        if (counts["skipped"] or counts["errors"] or counts["tests"] != len(root.findall("testcase"))
                or counts["failures"] != len(root.findall("testcase/failure"))):
            raise ValueError(f"Incomplete JUnit report: {path}")
        for test in root.findall("testcase"):
            name = test.attrib["classname"].split(".")[-1]
            execution = name, test.attrib["name"]
            if execution in executions or test.find("skipped") is not None or test.find("error") is not None:
                raise ValueError(f"Unexpected execution: {execution}")
            executions.add(execution)
            file = classes[name.split("$")[0]]
            if test.find("failure") is not None:
                failures.add(execution)
                files.add(file)
    if not executions:
        raise ValueError(f"Missing test results in {reports}")
    return Suite(frozenset(executions), frozenset(failures), frozenset(files))


def verified_suites(checkout: Path, reports: Path, packets: tuple[Packet, ...]) -> tuple[Suite, dict[str, Suite]]:
    baseline = read_suite(checkout, reports / "baseline")
    if baseline.failures or baseline != read_suite(checkout, reports / "off"):
        raise ValueError("Control failures or different test sets")
    trials = {}
    for packet in packets:
        result = read_suite(checkout, reports / packet.name)
        repeated = read_suite(checkout, reports / (packet.name + "-repeat"))
        if result.executions != baseline.executions or result != repeated:
            raise ValueError(f"Different executions or irreproducible failures for {packet.name}")
        trials[packet.name] = result
    return baseline, trials


def collect(checkout: Path, reports: Path, packets: tuple[Packet, ...]) -> str:
    _, trials = verified_suites(checkout, reports, packets)
    rows = []
    for name, result in trials.items():
        rows.append(f"{name}\t{len(result.executions)}\t{len(result.failures)}\t"
                    + (" ".join(sorted(result.failed_files)) or "-"))
    return "\n".join(rows) + "\n"


def file_counts(checkout: Path, reports: Path, packets: tuple[Packet, ...]) -> str:
    baseline, trials = verified_suites(checkout, reports, packets)
    classes = class_files(checkout)

    def counts(cases: frozenset[Execution]) -> Counter[str]:
        return Counter(classes[name.split("$")[0]] for name, _ in cases)

    sizes = counts(baseline.executions)
    failures = [counts(suite.failures) for suite in trials.values()]
    rows = ["\t".join(("file", "tests", *trials))]
    for path, size in sorted(sizes.items()):
        rows.append("\t".join((path, str(size), *(str(group[path]) for group in failures))))
    return "\n".join(rows) + "\n"


type FileCounts = dict[str, tuple[int, int]]


def by_file(packets: tuple[Packet, ...], text: str, outcomes: str) -> dict[str, FileCounts]:
    """Check every file and column against the separately frozen JUnit outcomes."""
    truth = expected(packets, outcomes)
    summaries: dict[str, FileCounts] = {p.name: {} for p in packets}
    header, *lines = text.splitlines()
    if header.split("\t") != ["file", "tests", *summaries]:
        raise ValueError("Unexpected file count header")
    for line in lines:
        file, size, *failed = line.split("\t")
        count = int(size)
        for files, failures in zip(summaries.values(), map(int, failed), strict=True):
            if file in files or count <= 0 or not 0 <= failures <= count:
                raise ValueError(f"Invalid test counts for {file}")
            files[file] = count, failures
    for packet, row in zip(packets, outcomes.splitlines(), strict=True):
        _, total, failed, _ = row.split("\t")
        files = summaries[packet.name]
        if (sum(n for n, _ in files.values()) != int(total)
                or sum(n for _, n in files.values()) != int(failed)
                or {file for file, (_, n) in files.items() if n} != truth[packet.targets[0]]):
            raise ValueError(f"Test counts disagree with outcomes for {packet.name}")
    return summaries


def project(files: FileCounts, answer: study.Answer) -> tuple[int, int]:
    """Count methods in the selected files and the failures among them."""
    if isinstance(answer, study.Unanswered):
        return 0, 0
    names = answer.sites if isinstance(answer, study.NonstandardLines) else answer
    selected = [files[name] for name in names if name in files]
    return sum(n for n, _ in selected), sum(n for _, n in selected)


def fixture_packets(packets: tuple[Packet, ...]) -> tuple[Packet, ...]:
    truth = expected(packets, OUTCOMES.read_text())
    return tuple(Packet(p.name.replace("select", "selectF"), p.targets) for p in packets
                 if len(truth[p.targets[0]]) >= 5)


def original(packet: Packet) -> str:
    return packet.name.replace("selectF", "select")


def prompt(packet: Packet, arm: Arm) -> str:
    path, line, name = packet.targets[0].rsplit(":", 2)
    guidance = ""
    if arm == Arm.KAST:
        guidance = (
            " Kast is optional. When you know a declaration's file and line, go straight to "
            "kast uses --name NAME --file PATH --line LINE --relation-in kotlin/engine/relation/contract. "
            "Run each Kast command directly without pipes. Source checks can fill gaps."
        )
    if packet.name.startswith("selectF"):
        guidance += FIXTURE_ADVICE
    return (
        "Predict which Kotlin test files contain at least one test that will fail if the following exact "
        "function throws AssertionError on entry, before executing its body. The unchanged tests pass. "
        "Consider only the :relation:contract module and its normal unit tests. Include indirect calls through "
        "helpers and production code. A static reference alone does not guarantee execution. Name each file "
        "that declares failing tests. Omit helper-only files. There may be no failing tests.\n"
        f"Function {name} in {path} at line {line}.\n"
        f"Use only look to inspect {SOURCE} read-only from the repository root. You can use rg, git grep, sed "
        "and python3. No builds, tests, edits, history, network or delegation." + guidance + "\n"
        f"Pass one quoted command string per inspection, e.g. look 'rg -n foo {SOURCE}'. If a command returns "
        "session_id, wait for it with tools.write_stdin and empty chars. Aim for four minutes. Submit once via "
        "look submit with a shell here-document. Write one line with A followed by distinct filenames without "
        "directories, e.g. A SampleTest.kt OtherTest.kt, or A - for none, A ? for unknown. Check for Received.\n"
    )


def expected(packets: tuple[Packet, ...], outcomes: str) -> dict[str, frozenset[str]]:
    rows = outcomes.splitlines()
    truth = {}
    counts = set()
    for packet, row in zip(packets, rows, strict=True):
        name, count, failed, files = row.split("\t")
        result = study.parse_answers("A " + files, ("A",), files=True)["A"]
        if (name != packet.name or not isinstance(result, frozenset) or not 0 <= int(failed) <= int(count)
                or len(result) > int(failed) or bool(result) != bool(int(failed))):
            raise ValueError(f"Invalid test outcome for {packet.name}")
        counts.add(int(count))
        truth[packet.targets[0]] = result
    if len(counts) != 1 or min(counts) == 0:
        raise ValueError("Inconsistent test counts")
    return truth


def report(packets: tuple[Packet, ...], records: Path, *, fixtures: bool = False) -> None:
    truth = expected(packets, OUTCOMES.read_text())
    counts = by_file(packets, FILE_COUNTS.read_text(), OUTCOMES.read_text())
    tasks = fixture_packets(packets) if fixtures else packets
    pairs = study.pairs(tasks, records.read_text(), tuple(Runner))
    probabilities = {}
    for runner in Runner:
        group = [pair for pair in pairs if pair.runner == runner]
        scores = study.summarize(group, truth)
        print(*runner.value, scores)
        if not fixtures:
            probabilities[runner] = exact_mcnemar(scores.source_only, scores.kast_only)
            print("  exact two-sided p", probabilities[runner])
        for arm in Arm:
            caught = total = tokens = tests = failures = 0
            for pair in group:
                sub = pair.source if arm == Arm.SOURCE else pair.kast
                wanted = truth[pair.packet.targets[0]]
                result = study.grade(sub.answers["A"], wanted)
                caught += bool(wanted - result.missing)
                total += bool(wanted)
                tokens += sub.exposure.output_tokens or 0
                selected, failing = project(counts[original(pair.packet)], sub.answers["A"])
                tests += selected
                failures += failing
                if not result.raw_exact:
                    print(" ", arm, pair.packet.name, "missing", sorted(result.missing), "extra", sorted(result.extra))
            print(" ", arm, "caught", caught, "of", total, "changes with failures,", tokens, "inspection output tokens")
            print(" ", arm, "projected tests", tests, "including", failures, "failing tests")
    if not fixtures:
        for runner, value in holm(probabilities).items():
            print(*runner.value, "Holm-adjusted p", value)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkout", type=Path, help="Clean pinned checkout, required except for prompts")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--prompt", nargs=2, metavar=("PACKET", "ARM"))
    mode.add_argument("--diff", action="store_true", help="Print the changes for a disposable test checkout")
    mode.add_argument("--reports", type=Path, help="Read JUnit XML in one folder per trial")
    mode.add_argument("--file-counts", type=Path, help="Read the same reports and count tests per source file")
    mode.add_argument("--records", type=Path, help="Regrade these submissions")
    parser.add_argument("--fixtures", action="store_true", help="Report only the exploratory fixture guidance repeat")
    args = parser.parse_args()
    plan = study.plan(TARGETS)
    if args.prompt:
        tasks = {packet.name: packet for packet in (*plan, *fixture_packets(plan))}
        name, arm = args.prompt
        if name not in tasks or arm not in Arm:
            parser.error("Specify a selection packet and one of source or kast")
        print(prompt(tasks[name], Arm(arm)), end="")
    else:
        if not args.checkout:
            parser.error("Provide the clean pinned checkout")
        study.oracle._require_revision(args.checkout, REVISION)
        if choose(args.checkout) != plan:
            parser.error("The text screen does not reproduce the pinned plan")
        if args.diff:
            print(instrument(args.checkout, plan), end="")
        elif args.reports:
            print(collect(args.checkout, args.reports, plan), end="")
        elif args.file_counts:
            print(file_counts(args.checkout, args.file_counts, plan), end="")
        else:
            default = DATA / ("fixtures.tsv" if args.fixtures else "selection.tsv")
            report(plan, args.records or default, fixtures=args.fixtures)
