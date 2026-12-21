"""Describe test regressions and file paths visible before an agent's first build."""

import argparse
import csv
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
from statistics import geometric_mean

import agent_repairs as study
import date_repairs
import repair_screen
from agent_navigation import Runner
from repair_history import Trace, check_traces, origin

CHECKS = ("red_failures", "red_now_passing", "red_passes_now_failing",
          "new_names", "new_names_now_passing", "parent_passes_now_failing")
REACH = ("precheck_queries", "reference_files_shown", "reference_files_shown_and_changed",
         "reference_files_in_text")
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
    text: frozenset[str] = frozenset()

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
        values.extend((self.queries, len(self.shown), len(self.changed), len(self.text)))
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
    text = {key: set() for key in measured}
    for row in paths:
        key = row["id"]
        query = pending.pop((key, int(row["operation"])), None)
        if (query is None or key not in measured
                or (query.task, query.verb, query.status) != (row["task"], row["verb"], int(row["status"]))):
            raise ValueError(f"Unmatched query for {key}")
        literal = path_set(row["literal_paths"])
        mentions = path_set(row.get("text_paths", "-"))
        sites = path_set(row["site_paths"])
        edited = path_set(row["submitted_site_paths"])
        count = int(row["reference_files"])
        if (not edited <= sites <= literal or len(literal) > count
                or not mentions <= literal or mentions and query.verb != "find"
                or query.result == "no_declaration" and (sites or mentions)
                or count != reference_sizes.setdefault(query.task, count)
                or sites and (query.verb not in ("find", "uses") or query.status != 0)):
            raise ValueError(f"Unsubstantiated path for {key}")
        seen[key].update(sites)
        changed[key].update(edited)
        text[key].update(mentions)
        queries[key] += 1
    return {key: Evidence(*pair, queries[key], frozenset(seen[key]), frozenset(changed[key]), frozenset(text[key]))
            for key, pair in tests.items()}


def timelines(attempts: list[study.Attempt], paths: list[Row], traces: list[Trace]) -> dict[str, list[Trace]]:
    """Connect each reference filename to its earliest resolved pre-check result."""
    measured = {a.id: a for a in attempts}
    grouped = {a.id: [] for a in attempts}
    sites = defaultdict(dict)
    edited = defaultdict(set)
    for row in paths:
        key = row["id"]
        for path in path_set(row["site_paths"]):
            op = int(row["operation"])
            sites[key][path] = min(op, sites[key].get(path, op))
        edited[key].update(path_set(row["submitted_site_paths"]))
    for t in traces:
        a = measured.get(t.id)
        if a is None or a.task != t.task or max(t.name_op, t.path_op, t.site_op) >= a.commands:
            raise ValueError(f"Unmatched path observation for {t.id}")
        if (t.name_by in ("kast", "help") or t.path_by in ("kast", "help")) and a.queries == "-":
            raise ValueError(f"Unexpected Kast output in {t.id}")
        grouped[t.id].append(t)
    references = {}
    for a in attempts:
        group = grouped[a.id]
        check_traces(group, sites[a.id], edited[a.id])
        files = {t.path for t in group}
        if files != references.setdefault(a.task, files):
            raise ValueError(f"Different reference paths for {a.task}")
    return grouped


def token_parts(a: study.Attempt, commands: list[study.Command]) -> dict[str, int]:
    """Count each visible token once, including commands and replies from unsuccessful work."""
    study.check_commands([a], commands)
    requests = sum(c.request_tokens for c in commands)
    output = Counter()
    for c in commands:
        output[c.result] += c.response_tokens
    nonzero = sum(c.response_tokens for c in commands if c.verb != "help" and c.status)
    parts = dict(instructions=a.launch + a.issue, other_commands_and_reply=a.actions - requests + a.reply,
                 shell_output=a.shell, kast_input=requests, kast_help=output["help"],
                 empty_finds=output["no_declaration"], other_zero_exits=output["exit_zero"],
                 nonzero_exits=nonzero, feedback=a.feedback)
    if min(parts.values()) < 0 or sum(parts.values()) != a.total:
        raise ValueError(f"Token components do not reconcile for {a.id}")
    return parts


def setup_rows(rows: list[study.Attempt], commands: list[study.Command]) -> list[str]:
    """Subtract only recorded text. Keep actual attempts, including failures and help requests."""
    study.check_commands(rows, commands)
    by_id = defaultdict(list)
    for c in commands:
        by_id[c.id].append(c)
    arms = defaultdict(dict)
    for a in rows:
        group = arms[Runner((a.model, a.effort)), a.policy]
        key = a.task, a.round
        if key in group or a.policy not in study.POLICIES:
            raise ValueError(f"Unexpected assignment at {a.id}")
        parts = token_parts(a, by_id[a.id])
        rest = a.total - parts["instructions"]
        group[key] = a.verified, (a.total, rest, rest - parts["kast_help"])
    result = []
    for runner in Runner:
        source = arms[runner, "source"]
        for policy in ("directed", "optional"):
            treatment = arms[runner, policy]
            if not treatment:
                continue
            if source.keys() != treatment.keys():
                raise ValueError(f"Unmatched {runner.name} {policy} attempts")
            passed = [sum(verified for verified, _ in group.values()) for group in (source, treatment)]
            for i, label in enumerate(("all", "less_instructions", "less_instructions_and_help_replies")):
                pairs = [(source[k][1][i], treatment[k][1][i]) for k in source]
                if any(min(pair) <= 0 for pair in pairs):
                    raise ValueError("Every pair must have measured text after subtraction")
                left, right = map(sum, zip(*pairs, strict=True))
                ratio = geometric_mean(b / a for a, b in pairs)
                result.append(f"{runner.name} {policy} {len(pairs)} {passed[0]} {passed[1]} "
                              f"{label} {left} {right} {right-left:+d} {right/left-1:+.1%} {ratio-1:+.1%}")
    return result


def related(run: str, rows: list[study.Attempt]) -> list[study.Attempt]:
    """Keep the requested run first, then show the other assignments in the same block."""
    selected = next((a for a in rows if a.id == run), None)
    if not selected:
        raise ValueError(f"Unknown repair run {run}")

    def block(a: study.Attempt):
        return a.id[0], a.task, a.model, a.effort, a.round

    return [selected, *(a for a in rows if a.id != run and block(a) == block(selected))]


def describe(a: study.Attempt, evidence: Evidence, commands: list[study.Command],
             history: list[Trace] | None = None) -> str:
    """Make one graded attempt readable without joining the TSVs by hand."""
    def number(n: int, one: str, many: str) -> str:
        return f"{n} {one if n == 1 else many}"

    label = {"directed": "requested", "focused": "scoped", "assisted": "checklist + Kast"}.get(a.policy, a.policy)
    items = [f"{a.id} · {a.task} · {a.model} {a.effort} · {label}"]
    public = a.public if a.public != "-" else "none"
    checked = f"check {a.checked} matched the submission" if a.checked else "no public check matched"
    items.append(f"  Public checks · {public} · {checked}")
    final = "no tests ran" if a.grade == "COMPILE_FAILED" else (
        f"{a.passed} passed, {a.failed} failed, {a.skipped} skipped")
    items.append(f"  Independent grade · {a.grade} · {final}")
    if added := evidence.added:
        new = f"{added.passed}/{added.targets} new test names passed" if added.targets else "no new test names"
        items.append(f"  {new}, {number(added.newly_failing, 'earlier pass', 'earlier passes')} failed")
    if red := evidence.red:
        items.append(f"  {red.passed}/{red.targets} initial failures fixed, "
                     f"{number(red.newly_failing, 'other initial pass', 'other initial passes')} failed")

    events = [c for c in commands if c.id == a.id]
    calls = [c for c in events if c.verb != "help"]
    if a.policy in ("source", "checklist"):
        availability = "unavailable"
    else:
        availability = "optional access" if a.policy == "optional" else "requested"
        if not calls:
            availability += ", no query"
    items.append(f"  Kast · {availability}")
    if calls:
        successful = sum(c.status == 0 for c in calls)
        items.append(f"  {number(len(calls), 'query', 'queries')}, {number(successful, 'zero exit', 'zero exits')}, "
                     f"{evidence.queries} before the first public check")
    for c in events:
        result = "no declaration found" if c.result == "no_declaration" else c.result
        items.append(f"    {c.operation} · {c.verb} · {result} · exit {c.status} · "
                     f"{c.request_tokens} input and {c.response_tokens} output tokens")
    if evidence.shown:
        items.append("  Reference files in resolved results before checking")
        for path in sorted(evidence.shown):
            items.append(f"    {path} ({'edited' if path in evidence.changed else 'unchanged'})")
    if evidence.text:
        items.append("  Reference files with separate text matches")
        items.extend(f"    {path}" for path in sorted(evidence.text))
    if history:
        items.append("  First appearances before the first public check")
        for t in history:
            full = f"{t.path_by} {t.path_op}" if t.path_op else t.path_by
            name = f"{t.name_by} {t.name_op}" if t.name_op else t.name_by
            resolved = f" · resolved site {t.site_op}" if t.site_op else ""
            items.append(f"    {t.path} · filename {name} · path {full}{resolved}")
    items.append(f"  {a.total:,} measured tokens · instructions {a.launch + a.issue:,}, "
                 f"commands and reply {a.actions + a.reply:,}, shell {a.shell:,}, "
                 f"Kast {a.semantic:,}, feedback {a.feedback:,}")
    root = "extra-screen/" if a.id[0] in "xy" else "date-study/" if a.id[0] in "qz" else ""
    items.append(f"  Archive · {root}runs/{a.id}/")
    return "\n".join(items)


def pair_rows(main: list[study.Attempt]) -> list[str]:
    """Show where the measured text went when one, both or neither patch verified."""
    labels = {(True, True): "both", (True, False): "source_only",
              (False, True): "treatment_only", (False, False): "neither"}
    result = []
    for runner in Runner:
        for policy in ("directed", "optional"):
            comparison = study.compare(main, runner, policy)
            for group in comparison.outcomes:
                label = labels[group.baseline_verified, group.treatment_verified]
                ratio = "-" if group.ratio is None else f"{group.ratio - 1:+.1%}"
                change = group.treatment_tokens - group.baseline_tokens
                result.append(f"{runner.name} {policy} {label} {group.pairs} {group.baseline_tokens} "
                              f"{group.treatment_tokens} {change:+d} {ratio}")
    return result


def report(directory: Path = study.DATA, run: str | None = None, tokens: bool = False,
           pairs: bool = False, cutoff: bool = False, setup: bool = False) -> None:
    def table(name: str) -> list[Row]:
        with (directory / name).open(encoding="utf-8", newline="") as file:
            return list(csv.DictReader(file, delimiter="\t"))

    main = study.load(directory, cutoff=cutoff)
    partial = []
    if cutoff:
        main, partial = study.split_cutoff(main)
        print("Enrollment closed. The main comparison uses 16 complete issues. The extension has two rounds.")
    if pairs:
        print("Runner treatment verified pairs source_tokens treatment_tokens difference paired_change")
        print(*pair_rows(main), sep="\n")
        return
    if cutoff:
        rows = main + partial
        samples = ("repair",)
    else:
        rows = main + study.follow_up(main, directory) + study.feedback(main, directory)
        rows.extend(study.help_experiment(main, directory))
        for sample in (repair_screen, date_repairs):
            screening, trials = sample.load(directory)
            rows.extend(screening + trials)
        samples = ("repair", "screen", "date")
    controls = {t.task: t for stem in samples for t in study.records(directory / f"{stem}-tasks.tsv", study.Task)}
    commands = [c for stem in samples
                for c in study.records(directory / f"{stem}-queries.tsv", study.Command)]
    study.check_commands(rows, commands)
    if setup:
        print("Phase runner treatment pairs source_pass treatment_pass counted source_tokens treatment_tokens"
              " difference total_change paired_change")
        for phase, subset in (("main", main), ("extension", partial)):
            ids = {a.id for a in subset}
            for line in setup_rows(subset, [c for c in commands if c.id in ids]):
                print(phase, line)
        return
    paths = table("repair-paths.tsv")
    evidence = join(rows, commands, table("repair-checks.tsv"), paths)
    history = timelines(rows, paths, study.records(directory / "repair-history.tsv", Trace))
    groups = defaultdict(list)
    for a in rows:
        evidence[a.id].check(a, controls[a.task])
        phase = "main" if cutoff else a.id[0]
        if a in partial:
            phase = "extension"
        groups[phase, Runner((a.model, a.effort)).name, a.policy].append(a)
    if run:
        for attempt in related(run, rows):
            print(describe(attempt, evidence[attempt.id], commands, history[attempt.id]))
        return
    if tokens:
        by_id = defaultdict(list)
        for c in commands:
            by_id[c.id].append(c)
        print("Phase runner group attempts total", *token_parts(rows[0], by_id[rows[0].id]))
        for group, attempts in sorted(groups.items()):
            totals = Counter()
            for a in attempts:
                totals.update(token_parts(a, by_id[a.id]))
            print(*group, len(attempts), totals.total(), *totals.values())
        return
    print("Phase runner group attempts queried_before_check reached verified_if_reached first prior unknown"
          " regressed_after_fix regressed_after_new")
    for group, attempts in sorted(groups.items()):
        records = [evidence[a.id] for a in attempts]
        reached = [a for a in attempts if evidence[a.id].changed]
        ratios = []
        for cases in ([row.red for row in records], [row.added for row in records]):
            known = [c for c in cases if c is not None and c.targets]
            failed = sum(c.regressed for c in known)
            ratios.append(f"{failed}/{len(known)}" if known else "-")
        appearance = Counter(origin(history[a.id]) for a in reached)
        print(*group, len(attempts), sum(row.queries > 0 for row in records),
              len(reached), sum(a.verified for a in reached),
              appearance["first"], appearance["prior"], appearance["unknown"], *ratios)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cutoff", action="store_true", help="use the December 21 enrollment cutoff")
    view = parser.add_mutually_exclusive_group()
    view.add_argument("--run", help="inspect a run and the other assignments for its runner, round and issue")
    view.add_argument("--tokens", action="store_true", help="split total measured text by phase, runner and assignment")
    view.add_argument("--setup", action="store_true", help="subtract visible instructions and explicit help replies")
    view.add_argument("--pairs", action="store_true", help="split main study tokens by which patches verified")
    args = parser.parse_args()
    try:
        report(run=args.run, tokens=args.tokens, pairs=args.pairs, cutoff=args.cutoff, setup=args.setup)
    except ValueError as error:
        parser.error(str(error))
