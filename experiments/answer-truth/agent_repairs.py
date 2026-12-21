"""Validate sealed repair records and compare policies by issue, separately for each runner."""

import argparse
import csv
import json
import math
import re
from collections import defaultdict
from collections.abc import Callable
from dataclasses import dataclass, field, fields
from operator import attrgetter
from pathlib import Path
from statistics import fmean

from agent_navigation import Runner, Workspace
from repair_history import Trace
from review_placement import exact_mcnemar

DATA = Path(__file__).with_name("agent-navigation")
POLICIES = ("source", "optional", "directed")
ROUNDS = (1, 2, 3)
BASES = {
    "http4k": Workspace.HTTP4K.revision,
    "KotlinPoet": "0db3e0860028d4145411dae5dbf7179d0dbfc8ee",
}
PROJECTS = {
    "http4k": ("sse", "mapped", "config", "s3", "dynamo", "ses"),
    "KotlinPoet": ("comments", "ctxorder", "indent", "newlines", "package", "trim",
                   "extension", "copies", "throws", "ctxname", "aliases", "enum"),
}
TASKS = tuple(name for group in PROJECTS.values() for name in group)


def digest(value: str, length: int = 64) -> bool:
    return len(value) == length and bool(re.fullmatch("[0-9a-f]+", value))


@dataclass(frozen=True)
class Task:
    task: str
    project: str
    base: str
    change: str
    red: str
    red_failures: int
    passed: int
    skipped: int
    test_ids: str
    skip_ids: str
    prompt: str
    checks: str
    reference: str

    def check(self) -> None:
        if self.task not in PROJECTS.get(self.project, ()):
            raise ValueError(f"Unexpected issue {self.task} in {self.project}")
        self.check_control(self.project, BASES[self.project])

    def check_control(self, project: str, base: str) -> None:
        if not (self.project == project and self.base == base
                and digest(self.change, 40) and self.base != self.change
                and self.passed > 0 and self.skipped >= 0
                and ((self.red == "COMPILE_FAILED" and self.red_failures == 0)
                     or (self.red == "TEST_FAILED" and self.red_failures > 0))
                and all(map(digest, (self.test_ids, self.skip_ids, self.prompt, self.checks, self.reference)))):
            raise ValueError(f"Missing or invalid control for {self.task}")


@dataclass(frozen=True)
class Attempt:
    id: str
    task: str
    round: int
    model: str
    effort: str
    policy: str
    kast_commit: str
    version: str
    patch: str
    public: str
    checked: int
    grade: str
    passed: int
    failed: int
    skipped: int
    test_ids: str
    skip_ids: str
    commands: int
    clipped: int
    queries: str
    launch: int
    issue: int
    actions: int
    shell: int
    semantic: int
    feedback: int
    reply: int
    total: int

    @property
    def verified(self) -> bool:
        return self.grade == "PASS"

    @property
    def submitted_check(self) -> str | None:
        """An agent can edit again after either check. Match the actual submitted bytes."""
        return self.public.split(",")[self.checked - 1] if self.checked else None

    @property
    def calls(self) -> tuple[tuple[str, int], ...]:
        """Count submitted queries, including failures. Help output counts as text only."""
        if self.queries == "-":
            return ()
        result = []
        for item in self.queries.split(","):
            if not re.fullmatch(r"[a-zA-Z0-9_-]+=-?[0-9]+", item):
                raise ValueError(f"Invalid command status for {self.id}")
            name, code = item.split("=")
            if name != "help":
                result.append((name, int(code)))
        return tuple(result)

    def check(self, task: Task) -> None:
        if self.task != task.task or not digest(self.patch):
            raise ValueError(f"Invalid submission {self.id}")
        checks = [] if self.public == "-" else self.public.split(",")
        if len(checks) > 2 or set(checks) - {"COMPILED", "PASS", "TEST_FAILED", "COMPILE_FAILED"}:
            raise ValueError(f"Review public checks for {self.id}")
        if not 0 <= self.checked <= len(checks):
            raise ValueError(f"Unknown public check for {self.id}")
        if min(self.passed, self.failed, self.skipped) < 0:
            raise ValueError(f"Invalid counts for {self.id}")
        if self.verified:
            observed = self.passed, self.skipped, self.test_ids, self.skip_ids
            reference = task.passed, task.skipped, task.test_ids, task.skip_ids
            if observed != reference or self.failed:
                raise ValueError(f"Reference suite mismatch for {self.id}")
        elif self.grade == "TEST_FAILED":
            if not self.failed or not digest(self.test_ids) or not digest(self.skip_ids):
                raise ValueError(f"Missing failing test for {self.id}")
        elif self.grade == "COMPILE_FAILED":
            if self.passed or self.skipped or self.failed or self.test_ids != "-" or self.skip_ids != "-":
                raise ValueError(f"Unexpected test results for {self.id}")
        else:
            raise ValueError(f"Unresolved grade for {self.id}")
        parts = (self.launch, self.issue, self.actions, self.shell, self.semantic, self.feedback, self.reply)
        if min(parts) < 0 or min(self.launch, self.issue, self.actions, self.reply) < 1 or sum(parts) != self.total:
            raise ValueError(f"Inconsistent token measurements for {self.id}")
        if self.commands < 2 or not 0 <= self.clipped <= self.commands:
            raise ValueError(f"Invalid operation counts for {self.id}")
        if self.policy in ("source", "checklist") and (self.queries != "-" or self.semantic):
            raise ValueError(f"Source-only group used Kast in {self.id}")
        if (self.queries == "-") != (self.semantic == 0) or len(self.calls) > self.commands:
            raise ValueError(f"Inconsistent Kast evidence for {self.id}")


def reply_kind(verb: str, status: int, shown: str) -> str:
    """Describe the visible reply. Preserve mixed, clipped and unrecognized zero exits."""
    if verb == "help":
        return "help"
    if status == 0:
        lines = shown.removesuffix("[exit 0]\n").splitlines()
        if verb == "find" and lines and all(
                re.fullmatch(r"[^:\n]+: complete\. No declaration has this name\.( Locals not searched\.)?", line)
                for line in lines):
            return "no_declaration"
        return "exit_zero"
    if status == 124:
        return "timeout"
    if status == 10:
        headers = [s for s in shown.removesuffix("[exit 10]\n").splitlines() if s and not s[0].isspace()]
        missing = "No declaration has this name."
        if (verb == "find" and any(missing in s for s in headers)
                and any(s.startswith("Text matches,") for s in headers)
                and all(missing in s or s.startswith("Text matches,") for s in headers)):
            return "text_only"
        return "partial"
    if status == 64 and "TOO_MANY_DECLARATIONS" in shown:
        return "ambiguous"
    return "other_error"


@dataclass(frozen=True)
class Command:
    id: str
    task: str
    operation: int
    verb: str
    status: int
    result: str
    before_check: int
    options: str
    request_tokens: int
    response_tokens: int
    clipped: int

    def check(self, a: Attempt) -> None:
        if self.verb == "help":
            allowed = {"help"}
        elif self.status == 0:
            allowed = {"exit_zero"}
            if self.verb == "find" and not self.clipped:
                allowed.add("no_declaration")
        elif self.status == 10:
            allowed = {"partial", "text_only"}
        elif self.status == 124:
            allowed = {"timeout"}
        elif self.status == 64:
            allowed = {"ambiguous", "other_error"}
        else:
            allowed = {"other_error"}
        if not (self.task == a.task and 1 < self.operation < a.commands
                and self.result in allowed and self.before_check in (0, 1)
                and self.clipped in (0, 1) and min(self.request_tokens, self.response_tokens) > 0):
            raise ValueError(f"Inconsistent Kast command for {a.id}")


def check_commands(rows: list[Attempt], commands: list[Command]) -> None:
    """Reconcile help, retries, unsuccessful lookups and response text with each receipt."""
    pending = defaultdict(list)
    for command in commands:
        pending[command.id].append(command)
    for a in rows:
        calls = pending.pop(a.id, [])
        for c in calls:
            c.check(a)
        events = ",".join(f"{c.verb}={c.status}" for c in calls) or "-"
        if (events != a.queries or sum(c.response_tokens for c in calls) != a.semantic
                or sum(c.request_tokens for c in calls) > a.actions or sum(c.clipped for c in calls) > a.clipped
                or any(x.operation >= y.operation or x.before_check < y.before_check
                       for x, y in zip(calls, calls[1:]))):
            raise ValueError(f"Inconsistent query history for {a.id}")
    if pending:
        raise ValueError("Kast commands without a matching session")


type Slot = tuple[str, int, Runner, str]


def assignments(tasks: tuple[str, ...]) -> dict[str, Slot]:
    """Each model takes each policy once per round and starts with each policy once per issue."""
    slots = {}
    for n, task in enumerate(tasks, 1):
        for r in ROUNDS:
            for offset, letter in enumerate("abcdef"):
                runner = Runner.SOL if (offset + n + r) % 2 == 0 else Runner.LUNA
                order = POLICIES if runner == Runner.SOL else POLICIES[::-1]
                policy = order[(offset // 2 + n + r - 2) % len(order)]
                slots[f"r{n:02d}{r}{letter}"] = (task, r, runner, policy)
    return slots


def cutoff_assignments() -> dict[str, Slot]:
    """Preserve the original issue IDs and rotations when enrollment closed on December 21."""
    return {key: slot for key, slot in assignments(TASKS).items()
            if slot[0] != "ctxname" and slot[:2] != ("extension", 3)}


def split_cutoff(rows: list[Attempt]) -> tuple[list[Attempt], list[Attempt]]:
    """All submitted attempts are required. Compare three-round issues only."""
    check_schedule(rows, cutoff_assignments())
    return [a for a in rows if a.task != "extension"], [a for a in rows if a.task == "extension"]


def follow_up_assignments(rows: list[Attempt]) -> dict[str, Slot]:
    """Select by source-only Sol results and retain issue numbers for the rotation."""
    slots = assignments(TASKS)
    check_schedule(rows, slots)
    eligible = {a.task for a in rows if not a.verified and a.policy == "source"
                and (a.model, a.effort) == Runner.SOL.value}
    return {"f" + key[1:]: (task, r, runner, "focused" if policy == "optional" else policy)
            for key, (task, r, runner, policy) in slots.items() if task in eligible}


def help_assignments(rows: list[Attempt]) -> dict[str, Slot]:
    """Choose the first two eligible KotlinPoet issues in the original task order."""
    repeats = follow_up_assignments(rows)
    eligible = {task for task, *_ in repeats.values()}
    selected = [task for task in PROJECTS["KotlinPoet"] if task in eligible][:2]
    return {"g" + key[1:]: (task, r, runner, "no_help_prompt" if policy == "focused" else policy)
            for key, (task, r, runner, policy) in repeats.items() if task in selected}


def without_help_request(guide: str) -> str:
    cue = " Run work kast --help for options."
    if guide.count(cue) != 1:
        raise ValueError("Expected a single instruction to read help")
    return guide.replace(cue, "")


def feedback_assignments() -> dict[str, Slot]:
    """Cross the search instructions with the public check on one selected issue."""
    policies = {"source": "source", "optional": "checklist", "directed": "assisted"}
    return {prefix + key[1:]: (task, r, runner, policies[policy])
            for prefix in ("u", "v")
            for key, (task, r, runner, policy) in assignments(TASKS).items() if task == "aliases"}


def check_feedback(a: Attempt) -> None:
    permitted = {"u": {"COMPILED"}, "v": {"PASS", "TEST_FAILED"}}
    prefix = a.id[:1]
    checks = set() if a.public == "-" else set(a.public.split(","))
    if prefix not in permitted or checks - permitted[prefix] - {"COMPILE_FAILED"}:
        raise ValueError(f"Wrong public check for {a.id}")


def recoveries(rows: list[Attempt], failure: str) -> tuple[int, int]:
    """Count verified submissions among those receiving this failure on their first check."""
    if failure not in {"COMPILE_FAILED", "TEST_FAILED"}:
        raise ValueError("Choose a compilation or test failure")
    failed = [a for a in rows if a.public.split(",")[0] == failure]
    return sum(a.verified for a in failed), len(failed)


def check_schedule(rows: list[Attempt], slots: dict[str, Slot]) -> None:
    if len(rows) != len(slots) or {a.id for a in rows} != set(slots):
        raise ValueError("Expected one observation for every assigned session")
    if not rows or len({(a.kast_commit, a.version) for a in rows}) != 1:
        raise ValueError("Analyze each Kast build separately")
    for a in rows:
        if not digest(a.kast_commit, 40) or not re.fullmatch(r"\d+\.\d+\.\d+", a.version):
            raise ValueError(f"Missing Kast revision or version for {a.id}")
        if slots[a.id] != (a.task, a.round, Runner((a.model, a.effort)), a.policy):
            raise ValueError(f"Wrong assignment for {a.id}")


@dataclass(frozen=True)
class Directions:
    better: int
    worse: int
    tied: int

    @property
    def p(self) -> float:
        return exact_mcnemar(self.better, self.worse)


@dataclass(frozen=True)
class TextByCompletion:
    """Count issues with smaller, larger or equal exchanges at each completion outcome."""
    more_verified: Directions
    fewer_verified: Directions
    same_verified: Directions


@dataclass(frozen=True)
class VerifiedWithin:
    """Verified attempts whose observed token total was at or below the threshold."""
    tokens: int
    baseline: int
    treatment: int


@dataclass(frozen=True)
class PairOutcome:
    """One of four disjoint subsets selected by the two final grades."""
    baseline_verified: bool
    treatment_verified: bool
    pairs: int
    baseline_tokens: int
    treatment_tokens: int
    ratio: float | None


@dataclass(frozen=True)
class Comparison:
    pairs: int
    baseline_verified: int
    treatment_verified: int
    completion: Directions
    text: Directions
    text_by_completion: TextByCompletion
    ratio: float
    both: int
    both_lower: int
    both_ratio: float | None
    baseline_tokens: int
    treatment_tokens: int
    within: tuple[VerifiedWithin, ...]
    outcomes: tuple[PairOutcome, ...] = field(repr=False)

    @property
    def tokens_per_verified(self) -> tuple[float | None, float | None]:
        """Descriptive only. Include failed work and leave a zero denominator undefined."""
        return (self.baseline_tokens / self.baseline_verified if self.baseline_verified else None,
                self.treatment_tokens / self.treatment_verified if self.treatment_verified else None)


def compare(rows: list[Attempt], runner: Runner, policy: str, baseline: str = "source") -> Comparison:
    contrasts = {
        "source": {"optional", "directed", "focused", "brief", "checklist", "assisted", "no_help_prompt"},
        "directed": {"focused", "no_help_prompt"},
        "focused": {"brief"},
        "checklist": {"assisted"},
    }
    if policy not in contrasts.get(baseline, ()):
        raise ValueError("Choose a comparison from one study")
    return _compare(rows, runner, baseline, policy, attrgetter("policy"))


def compare_feedback(rows: list[Attempt], runner: Runner, policy: str) -> Comparison:
    """Hold search guidance fixed. Compare a public JVM suite with production compilation."""
    if policy not in ("source", "checklist", "assisted"):
        raise ValueError("Choose a feedback policy")
    check_schedule(rows, feedback_assignments())
    return _compare([a for a in rows if a.policy == policy], runner, "u", "v", lambda a: a.id[0])


def _compare(rows: list[Attempt], runner: Runner, baseline: str, policy: str,
             group_key: Callable[[Attempt], str]) -> Comparison:
    by_task = defaultdict(dict)
    for a in rows:
        if (a.model, a.effort) != runner.value or group_key(a) not in (baseline, policy):
            continue
        cell = a.round, group_key(a)
        if cell in by_task[a.task]:
            raise ValueError(f"Repeated assignment for {a.task}")
        by_task[a.task][cell] = a
    if not by_task:
        raise ValueError("No observations for this runner")
    required = {(r, arm) for r in ROUNDS for arm in (baseline, policy)}
    pairs = []
    completion, text = [], []
    for task, group in by_task.items():
        if set(group) != required:
            raise ValueError(f"Incomplete pairs for {task}")
        matched = [(group[r, baseline], group[r, policy]) for r in ROUNDS]
        pairs.extend(matched)
        completion.append(sum(k.verified - s.verified for s, k in matched))
        # Compare products as integers. A smaller exchange favors the second group.
        text.append(math.prod(s.total for s, _ in matched) - math.prod(k.total for _, k in matched))

    def directions(values):
        return Directions(sum(x > 0 for x in values), sum(x < 0 for x in values), values.count(0))

    changes = list(zip(completion, text, strict=True))
    joint = TextByCompletion(
        more_verified=directions([x for delta, x in changes if delta > 0]),
        fewer_verified=directions([x for delta, x in changes if delta < 0]),
        same_verified=directions([x for delta, x in changes if delta == 0]),
    )

    def ratio(matched):
        return math.exp(fmean(math.log(k.total / s.total) for s, k in matched))

    def outcome(left: bool, right: bool) -> PairOutcome:
        selected = [(s, k) for s, k in pairs if (s.verified, k.verified) == (left, right)]
        return PairOutcome(left, right, len(selected), sum(s.total for s, _ in selected),
                           sum(k.total for _, k in selected), ratio(selected) if selected else None)

    outcomes = (outcome(True, True), outcome(True, False), outcome(False, True), outcome(False, False))
    both = outcomes[0]
    within = tuple(
        VerifiedWithin(limit, sum(s.verified and s.total <= limit for s, _ in pairs),
                       sum(k.verified and k.total <= limit for _, k in pairs))
        for limit in (8_000, 16_000, 32_000)
    )
    return Comparison(len(pairs), sum(s.verified for s, _ in pairs), sum(k.verified for _, k in pairs),
                      directions(completion), directions(text), joint, ratio(pairs), both.pairs,
                      sum(s.verified and k.verified and k.total < s.total for s, k in pairs), both.ratio,
                      sum(s.total for s, _ in pairs), sum(k.total for _, k in pairs), within, outcomes)


def leave_one_out(rows: list[Attempt], runner: Runner, policy: str,
                  baseline: str = "source") -> dict[str, Comparison]:
    """Descriptive sensitivity to any one issue. Keep all three rounds together."""
    matched = [a for a in rows if (a.model, a.effort) == runner.value and a.policy in (baseline, policy)]
    full = compare(matched, runner, policy, baseline)
    if full.pairs == len(ROUNDS):
        return {}
    return {
        omitted: compare([a for a in matched if a.task != omitted], runner, policy, baseline)
        for omitted in sorted({a.task for a in matched})
    }


def sensitivity(rows: list[Attempt], runner: Runner, policy: str, baseline: str = "source") -> str:
    """Report the observed range as the issue mix changes."""
    values = leave_one_out(rows, runner, policy, baseline).values()
    if not values:
        return "Only one issue"
    changes = [c.treatment_verified - c.baseline_verified for c in values]
    ratios = [c.ratio - 1 for c in values]
    return (f"Omitting one issue at a time, verified count change {min(changes):+d} to {max(changes):+d}, "
            f"measured token change {min(ratios):+.1%} to {max(ratios):+.1%}")


def holm(values: list[float]) -> list[float]:
    """One family of two runners times two outcomes for requested use."""
    if len(values) != 4 or not all(0 <= p <= 1 for p in values):
        raise ValueError("Expected four valid probabilities")
    adjusted = [0.0] * len(values)
    floor = 0.0
    for rank, i in enumerate(sorted(range(len(values)), key=values.__getitem__)):
        floor = max(floor, min(1.0, (len(values) - rank) * values[i]))
        adjusted[i] = floor
    return adjusted


def records[T: (Attempt, Task, Command, Trace)](path: Path, kind: type[T]) -> list[T]:
    columns = fields(kind)
    rows = []
    with path.open(newline="", encoding="utf-8") as stream:
        data = csv.reader(stream, delimiter="\t")
        if next(data, []) != [f.name for f in columns]:
            raise ValueError(f"Unexpected columns in {path.name}")
        for line, raw in enumerate(data, 2):
            try:
                rows.append(kind(*(f.type(v) for f, v in zip(columns, raw, strict=True))))
            except ValueError as exc:
                raise ValueError(f"Invalid row at {path.name} line {line}") from exc
    return rows


def load(directory: Path = DATA, *, cutoff: bool = False) -> list[Attempt]:
    slots = cutoff_assignments() if cutoff else assignments(TASKS)
    expected = tuple(dict.fromkeys(slot[0] for slot in slots.values()))
    tasks = records(directory / "repair-tasks.tsv", Task)
    if tuple(t.task for t in tasks) != expected:
        raise ValueError("Expected all predeclared tasks in order")
    controls = {t.task: t for t in tasks}
    for t in tasks:
        t.check()
    rows = records(directory / "repair-runs.tsv", Attempt)
    check_schedule(rows, slots)
    for a in rows:
        a.check(controls[a.task])
    return rows


def follow_up(rows: list[Attempt], directory: Path = DATA) -> list[Attempt]:
    return _load_follow_up(rows, follow_up_assignments(rows), directory / "repair-follow-up.tsv")


def _load_follow_up(rows: list[Attempt], slots: dict[str, Slot], path: Path) -> list[Attempt]:
    if not slots:
        if path.exists():
            raise ValueError(f"No issues qualified for {path.name}")
        return []
    new = records(path, Attempt)
    check_schedule(new, slots)
    controls = {t.task: t for t in records(path.parent / "repair-tasks.tsv", Task)}
    for a in new:
        a.check(controls[a.task])
        if (a.kast_commit, a.version) != (rows[0].kast_commit, rows[0].version):
            raise ValueError("The follow-up used a different Kast installation")
    return new


def help_experiment(rows: list[Attempt], directory: Path = DATA) -> list[Attempt]:
    observations = _load_follow_up(rows, help_assignments(rows), directory / "repair-help.tsv")
    if observations:
        prompts = json.loads((directory / "repair-prompts.json").read_text(encoding="utf-8"))
        guides = prompts["guidance"]
        if guides.get("no_help_prompt") != without_help_request(guides["directed"]):
            raise ValueError("Only the instruction to read help may change")
    for a in observations:
        if a.public != "-" and set(a.public.split(",")) - {"COMPILED", "COMPILE_FAILED"}:
            raise ValueError(f"Expected a compile check for {a.id}")
    return observations


def feedback(rows: list[Attempt], directory: Path = DATA) -> list[Attempt]:
    """Keep the 36 feedback sessions out of both the main comparison and the repeat."""
    check_schedule(rows, assignments(TASKS))
    if not any(a.task == "aliases" and a.policy == "source" and not a.verified
               and (a.model, a.effort) == Runner.SOL.value for a in rows):
        raise ValueError("The exploratory alias study requires a source-only Sol miss")
    observations = _load_follow_up(rows, feedback_assignments(), directory / "repair-feedback.tsv")
    for a in observations:
        check_feedback(a)
    return observations


@dataclass(frozen=True)
class Uptake:
    read_help: int
    made_query: int
    help_tokens: int


def uptake(rows: list[Attempt], commands: list[Command]) -> Uptake:
    """Count participants once per activity and include every help reply in text."""
    ids = {a.id for a in rows}
    help_calls = [c for c in commands if c.id in ids and c.verb == "help"]
    return Uptake(len({c.id for c in help_calls}), sum(bool(a.calls) for a in rows),
                  sum(c.response_tokens for c in help_calls))


def report_help(rows: list[Attempt], commands: list[Command]) -> None:
    print("Instruction to read help", sorted({a.task for a in rows}))
    for runner in Runner:
        for policy in ("source", "directed", "no_help_prompt"):
            group = [a for a in rows if (a.model, a.effort) == runner.value and a.policy == policy]
            print(runner.name, policy, sum(a.verified for a in group), "verified of", len(group),
                  uptake(group, commands))
        for first, second in (("directed", "no_help_prompt"), ("source", "directed"), ("source", "no_help_prompt")):
            result = compare(rows, runner, second, first)
            print(runner.name, first, second, result, "tokens per verified", result.tokens_per_verified)


def report_feedback(rows: list[Attempt]) -> None:
    print("Exploratory comparison on import aliases")
    for runner in Runner:
        for prefix, label in (("u", "Compile"), ("v", "Test")):
            stage = [a for a in rows if a.id.startswith(prefix) and (a.model, a.effort) == runner.value]
            for policy in ("source", "checklist", "assisted"):
                group = [a for a in stage if a.policy == policy]
                print(runner.name, label, policy, "verified", sum(a.verified for a in group), "of", len(group),
                      "recovered / failed first compile", recoveries(group, "COMPILE_FAILED"),
                      "recovered / failed first tests", recoveries(group, "TEST_FAILED"))
            for first, second in (("source", "checklist"), ("checklist", "assisted")):
                result = compare(stage, runner, second, first)
                print(runner.name, label, first, second, result, "tokens per verified", result.tokens_per_verified)
        for policy in ("source", "checklist", "assisted"):
            result = compare_feedback(rows, runner, policy)
            print(runner.name, policy, "compile vs test", result, "tokens per verified", result.tokens_per_verified)


def counts(rows: list[Attempt]) -> None:
    for runner in Runner:
        group = [a for a in rows if (a.model, a.effort) == runner.value]
        for policy in POLICIES:
            assigned = [a for a in group if a.policy == policy]
            print(*runner.value, policy, len(assigned), "runs,", sum(a.verified for a in assigned),
                  "verified,", sum(bool(a.calls) for a in assigned), "queried Kast,",
                  sum(a.total for a in assigned), "tokens")


def report(rows: list[Attempt]) -> None:
    print("Kast", rows[0].version, rows[0].kast_commit)
    counts(rows)
    for project, tasks in {"all": TASKS, **PROJECTS}.items():
        selected = [a for a in rows if a.task in tasks]
        for runner in Runner:
            for policy in ("directed", "optional"):
                result = compare(selected, runner, policy)
                print(project, runner.name, policy, result, "tokens per verified repair", result.tokens_per_verified)
    tests = {}
    for runner in Runner:
        result = compare(rows, runner, "directed")
        print(runner.name, "directed", sensitivity(rows, runner, "directed"))
        tests[runner.name, "completion"] = result.completion.p
        tests[runner.name, "text"] = result.text.p
    for (model, metric), adjusted in zip(tests, holm(list(tests.values())), strict=True):
        print(model, metric, "p", tests[model, metric], "Holm", adjusted)


def main_report(cutoff: bool) -> None:
    main = load(cutoff=cutoff)
    if cutoff:
        check_commands(main, records(DATA / "repair-queries.tsv", Command))
        complete, partial = split_cutoff(main)
        print("Enrollment closed. Exploratory results for 16 three-round issues.")
        report(complete)
        print("Extension issue, two rounds only. Excluded from three-round comparisons.")
        counts(partial)
        return
    report(main)
    fresh = follow_up(main)
    extra = feedback(main)
    phrasing = help_experiment(main)
    commands = records(DATA / "repair-queries.tsv", Command)
    check_commands(main + fresh + extra + phrasing, commands)
    report_feedback(extra)
    if phrasing:
        report_help(phrasing, commands)
    if fresh:
        print("Follow-up issues", sorted({a.task for a in fresh}))
        for model in Runner:
            for before, after in (("source", "directed"), ("source", "focused"), ("directed", "focused")):
                print(model.name, before, after, compare(fresh, model, after, before),
                      sensitivity(fresh, model, after, before))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cutoff", action="store_true", help="verify the December 21 enrollment cutoff")
    main_report(parser.parse_args().cutoff)
