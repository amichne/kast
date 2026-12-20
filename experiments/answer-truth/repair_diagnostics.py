"""Describe test regressions and file paths visible before an agent's first build."""

import csv
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path

import agent_repairs as study
import date_repairs
import repair_screen
from agent_navigation import Runner

CHECKS = ("red_failures", "red_now_passing", "red_passes_now_failing",
          "new_names", "new_names_now_passing", "parent_passes_now_failing")
REACH = ("precheck_queries", "reference_files_shown", "reference_files_shown_and_changed")
type Row = dict[str, str]


@dataclass(frozen=True)
class TestChange:
    targets: int
    passed: int
    newly_failing: int

    def __post_init__(self) -> None:
        if not 0 <= self.passed <= self.targets or self.newly_failing < 0:
            raise ValueError("Impossible test counts")

    @property
    def regressed(self) -> bool:
        return self.targets > 0 and self.passed == self.targets and self.newly_failing > 0


@dataclass(frozen=True)
class Evidence:
    red: TestChange | None
    added: TestChange | None
    queries: int
    shown: frozenset[str]
    changed: frozenset[str]

    def check(self, attempt: study.Attempt, task: study.Task) -> None:
        ran = attempt.grade != "COMPILE_FAILED"
        red = ran and task.red == "TEST_FAILED"
        added = ran and task.project in ("KotlinPoet", "kotlinx-datetime")
        if ((self.red is not None) != red or (self.added is not None) != added
                or self.red is not None and self.red.targets != task.red_failures):
            raise ValueError(f"Unexpected test inventory for {attempt.id}")

    def columns(self) -> dict[str, int | str]:
        """Use empty cells for unavailable test evidence and zero for observed counts."""
        values = []
        for tests in (self.red, self.added):
            values.extend(("", "", "") if tests is None else (tests.targets, tests.passed, tests.newly_failing))
        values.extend((self.queries, len(self.shown), len(self.changed)))
        return dict(zip(CHECKS + REACH, values, strict=True))


def changes(a: study.Attempt, row: Row, names: tuple[str, ...]) -> TestChange | None:
    raw = tuple(row[key] for key in names)
    if raw == ("", "", ""):
        return None
    tests = TestChange(*map(int, raw))
    if a.grade == "COMPILE_FAILED" or tests.passed > a.passed or tests.newly_failing > a.failed:
        raise ValueError(f"Impossible test comparison for {a.id}")
    return tests


def path_set(value: str) -> set[str]:
    if value == "-":
        return set()
    paths = set(value.split("|"))
    if "" in paths or "|".join(sorted(paths)) != value:
        raise ValueError("Expected unique paths in order")
    return paths


def join(attempts: list[study.Attempt], commands: list[study.Command],
         checks: list[Row], paths: list[Row]) -> dict[str, Evidence]:
    """Count each path once per attempt, even when multiple queries reached it."""
    measured = {a.id: a for a in attempts}
    pending = {(c.id, c.operation): c for c in commands if c.verb != "help" and c.before_check}
    if len(measured) != len(attempts) or len(checks) != len(attempts) or len(pending) != len(paths):
        raise ValueError("Expected one test record per patch and one path record per pre-check query")
    tests = {}
    for row in checks:
        a = measured.get(row["id"])
        if a is None or a.id in tests or (a.task, a.grade) != (row["task"], row["grade"]):
            raise ValueError(f"Unmatched test record for {row['id']}")
        tests[a.id] = changes(a, row, CHECKS[:3]), changes(a, row, CHECKS[3:])

    queries = Counter()
    reference_sizes = {}
    seen = {key: set() for key in measured}
    changed = {key: set() for key in measured}
    for row in paths:
        key = row["id"]
        query = pending.pop((key, int(row["operation"])), None)
        if (query is None or key not in measured
                or (query.task, query.verb, query.status) != (row["task"], row["verb"], int(row["status"]))):
            raise ValueError(f"Unmatched query for {key}")
        literal = path_set(row["literal_paths"])
        sites = path_set(row["site_paths"])
        edited = path_set(row["submitted_site_paths"])
        count = int(row["reference_files"])
        if (not edited <= sites <= literal or len(literal) > count
                or count != reference_sizes.setdefault(query.task, count)
                or sites and (query.verb not in ("find", "uses") or query.status != 0)):
            raise ValueError(f"Unsubstantiated path for {key}")
        seen[key].update(sites)
        changed[key].update(edited)
        queries[key] += 1
    return {key: Evidence(*pair, queries[key], frozenset(seen[key]), frozenset(changed[key]))
            for key, pair in tests.items()}


def report(directory: Path = study.DATA) -> None:
    def table(name: str) -> list[Row]:
        with (directory / name).open(encoding="utf-8", newline="") as file:
            return list(csv.DictReader(file, delimiter="\t"))

    main = study.load(directory)
    rows = main + study.follow_up(main, directory) + study.feedback(main, directory)
    for sample in (repair_screen, date_repairs):
        screening, trials = sample.load(directory)
        rows.extend(screening + trials)
    samples = ("repair", "screen", "date")
    controls = {t.task: t for stem in samples for t in study.records(directory / f"{stem}-tasks.tsv", study.Task)}
    commands = [c for stem in samples
                for c in study.records(directory / f"{stem}-queries.tsv", study.Command)]
    study.check_commands(rows, commands)
    evidence = join(rows, commands, table("repair-checks.tsv"), table("repair-paths.tsv"))
    groups = defaultdict(list)
    for a in rows:
        evidence[a.id].check(a, controls[a.task])
        groups[a.id[0], Runner((a.model, a.effort)).name, a.policy].append(a)
    print("Phase runner group attempts queried reached passed_if_reached regressed_after_fix regressed_after_new")
    for group, attempts in sorted(groups.items()):
        records = [evidence[a.id] for a in attempts]
        reached = [a for a in attempts if evidence[a.id].changed]
        ratios = []
        for cases in ([row.red for row in records], [row.added for row in records]):
            known = [c for c in cases if c is not None and c.targets]
            failed = sum(c.regressed for c in known)
            ratios.append(f"{failed}/{len(known)}" if known else "-")
        print(*group, len(attempts), sum(row.queries > 0 for row in records),
              len(reached), sum(a.verified for a in reached), *ratios)


if __name__ == "__main__":
    report()
