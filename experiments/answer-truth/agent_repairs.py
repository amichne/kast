"""Validate sealed repair records and compare policies by issue, separately for each runner."""

import csv
import math
import re
from collections import defaultdict
from dataclasses import dataclass, fields
from pathlib import Path
from statistics import fmean

from agent_navigation import Runner, Workspace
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


def follow_up_assignments(rows: list[Attempt]) -> dict[str, Slot]:
    """Select by source-only Sol results and retain issue numbers for the rotation."""
    slots = assignments(TASKS)
    check_schedule(rows, slots)
    eligible = {a.task for a in rows if not a.verified and a.policy == "source"
                and (a.model, a.effort) == Runner.SOL.value}
    return {"f" + key[1:]: (task, r, runner, "focused" if policy == "optional" else policy)
            for key, (task, r, runner, policy) in slots.items() if task in eligible}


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

    @property
    def tokens_per_verified(self) -> tuple[float | None, float | None]:
        """Descriptive only. Include failed work and leave a zero denominator undefined."""
        return (self.baseline_tokens / self.baseline_verified if self.baseline_verified else None,
                self.treatment_tokens / self.treatment_verified if self.treatment_verified else None)


def compare(rows: list[Attempt], runner: Runner, policy: str, baseline: str = "source") -> Comparison:
    contrasts = {
        "source": {"optional", "directed", "focused", "brief", "checklist", "assisted"},
        "directed": {"focused"},
        "focused": {"brief"},
        "checklist": {"assisted"},
    }
    if policy not in contrasts.get(baseline, ()):
        raise ValueError("Choose a comparison from one study")
    by_task = defaultdict(dict)
    for a in rows:
        if (a.model, a.effort) != runner.value or a.policy not in (baseline, policy):
            continue
        cell = a.round, a.policy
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

    both = [(s, k) for s, k in pairs if s.verified and k.verified]
    within = tuple(
        VerifiedWithin(limit, sum(s.verified and s.total <= limit for s, _ in pairs),
                       sum(k.verified and k.total <= limit for _, k in pairs))
        for limit in (8_000, 16_000, 32_000)
    )
    return Comparison(len(pairs), sum(s.verified for s, _ in pairs), sum(k.verified for _, k in pairs),
                      directions(completion), directions(text), joint, ratio(pairs), len(both),
                      sum(k.total < s.total for s, k in both), ratio(both) if both else None,
                      sum(s.total for s, _ in pairs), sum(k.total for _, k in pairs), within)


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


def records[T: (Attempt, Task, Command)](path: Path, kind: type[T]) -> list[T]:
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


def load(directory: Path = DATA) -> list[Attempt]:
    tasks = records(directory / "repair-tasks.tsv", Task)
    if tuple(t.task for t in tasks) != TASKS:
        raise ValueError("Expected all predeclared tasks in order")
    controls = {t.task: t for t in tasks}
    for t in tasks:
        t.check()
    rows = records(directory / "repair-runs.tsv", Attempt)
    check_schedule(rows, assignments(TASKS))
    for a in rows:
        a.check(controls[a.task])
    return rows


def follow_up(rows: list[Attempt], directory: Path = DATA) -> list[Attempt]:
    slots = follow_up_assignments(rows)
    path = directory / "repair-follow-up.tsv"
    if not slots:
        if path.exists():
            raise ValueError("No issues qualified for a follow-up")
        return []
    new = records(path, Attempt)
    check_schedule(new, slots)
    controls = {t.task: t for t in records(directory / "repair-tasks.tsv", Task)}
    for a in new:
        a.check(controls[a.task])
        if (a.kast_commit, a.version) != (rows[0].kast_commit, rows[0].version):
            raise ValueError("The follow-up used a different Kast installation")
    return new


def report(rows: list[Attempt]) -> None:
    print("Kast", rows[0].version, rows[0].kast_commit)
    for runner in Runner:
        group = [a for a in rows if (a.model, a.effort) == runner.value]
        for policy in POLICIES:
            assigned = [a for a in group if a.policy == policy]
            print(*runner.value, policy, len(assigned), "runs,", sum(a.verified for a in assigned),
                  "verified,", sum(bool(a.calls) for a in assigned), "queried Kast,",
                  sum(a.total for a in assigned), "tokens")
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


if __name__ == "__main__":
    main = load()
    report(main)
    fresh = follow_up(main)
    check_commands(main + fresh, records(DATA / "repair-queries.tsv", Command))
    if fresh:
        print("Follow-up issues", sorted({a.task for a in fresh}))
        for model in Runner:
            for before, after in (("source", "directed"), ("source", "focused"), ("directed", "focused")):
                print(model.name, before, after, compare(fresh, model, after, before),
                      sensitivity(fresh, model, after, before))
