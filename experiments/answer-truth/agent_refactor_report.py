"""Check first and final edits. Offline regrading uses recorded builds. Replay uses Gradle."""

import argparse
import re
from collections import Counter
from collections.abc import Iterator
from dataclasses import dataclass
from pathlib import Path

import agent_batch
import agent_navigation as study
import agent_refactor as edits
import agent_refactor_check as checks
import agent_review as review
from agent_refactor_check import Result

FIRST = "refactor-first.tsv"
FINAL = "refactor.tsv"
BUILDS = "refactor-builds.tsv"


@dataclass(frozen=True)
class Build:
    digest: str
    result: Result

    def __post_init__(self) -> None:
        if self.result == Result.UNAPPLIED:
            if self.digest != "unapplied":
                raise ValueError("An unapplicable edit cannot have a build")
        elif not re.fullmatch(r"[a-f0-9]{64}", self.digest):
            raise ValueError("A built change needs a SHA-256 digest")

    def verified(self, correct: edits.Change) -> bool:
        return self.result == Result.PASS and self.digest == correct.digest


@dataclass(frozen=True)
class Receipt:
    initial: Build
    final: Build
    feedback_tokens: int

    def __post_init__(self) -> None:
        if self.initial.result == Result.PASS and self.initial != self.final:
            raise ValueError("An agent cannot change a passing candidate")
        if self.feedback_tokens < 1:
            raise ValueError("Missing build feedback")


def records(folder: Path) -> tuple[str, str]:
    if not (folder / "events").read_bytes().startswith((folder / "initial-events").read_bytes()):
        raise ValueError("First inspection receipts changed")
    return study.record(folder, initial=True), study.record(folder)


def identity(edit: edits.Change | edits.Rejected) -> str:
    return edit.digest if isinstance(edit, edits.Change) else "unapplied"


def rebuild(root: Path, plan: tuple[study.Packet, ...], data: Path | None = None) -> Iterator[tuple[str, str, Result]]:
    """Qualify the tasks, then optionally repeat every submitted edit using the same build service."""
    source = root / "kast-target"
    study.oracle._require_revision(source.resolve(), edits.replica.REVISION)
    sites = edits.locations()
    good = edits.reference(plan[0], sites)
    missed = good.replace(" " + good.split()[1], "", 1)
    controls = [("control", plan[0], missed, Result.COMPILE_ERROR)]
    controls.extend((p.name, p, edits.reference(p, sites), Result.PASS) for p in plan)
    for name, packet, text, expected in controls:
        patch = edits.change(source, packet, text)
        if not isinstance(patch, edits.Change):
            raise ValueError(f"Invalid control {name}: {patch.problem}")
        result = checks.check(root, patch)
        if result.status != expected:
            raise ValueError(f"Unexpected control {name}: {result.status} instead of {expected}")
        yield name, patch.digest, result.status
    if data is None:
        return
    outcomes = verify(source, plan, data)
    for stage, file in [("initial", FIRST), ("final", FINAL)]:
        attempts = inputs((data / file).read_text())
        for packet in plan:
            for job in agent_batch.assignments(packet.name):
                edit = edits.change(source, packet, attempts[job.name][1])
                actual = Build(identity(edit), checks.check(root, edit).status)
                if actual != getattr(outcomes[job.name], stage):
                    raise ValueError(f"Outcome changed for {job.name} {stage}: {actual}")
                yield f"{job.name}-{stage}", actual.digest, actual.result


def collect(root: Path, plan: tuple[study.Packet, ...], out: Path) -> None:
    """Use a dedicated grading workspace. Only the final corrections can need a new build."""
    from navigation_report import o200k

    initial, final, evidence, messages = [], [], [], []
    source = root / "kast-target"
    study.oracle._require_revision(source, edits.replica.REVISION)
    for p in plan:
        for job in agent_batch.assignments(p.name):
            folder = root / "runs" / job.name
            if (folder / "task").read_text() != job.task:
                raise ValueError(f"Task changed for {job.name}")
            a, b = records(folder)
            initial.append(a)
            final.append(b)
            message = (folder / "feedback").read_text()
            messages.append(message)
            row = [job.name]
            for name in ["candidate", "answer"]:
                change = edits.change(source, p, (folder / name).read_text())
                result = checks.check(root, change)
                if name == "candidate" and not message.startswith(f"{result.status}\n{result.message}\n"):
                    raise ValueError(f"Unexpected first response for {job.name}")
                row.extend([identity(change), result.status])
            evidence.append(row)
    tokens = o200k(messages)
    rows = ["\t".join([*line, str(n)]) for line, n in zip(evidence, tokens, strict=True)]
    out.mkdir()
    for file, data in [(FIRST, initial), (FINAL, final), (BUILDS, rows)]:
        (out / file).write_text("\n".join(data) + "\n")


def receipts(data: Path) -> dict[str, Receipt]:
    cases = {}
    builds = {}
    for row in (data / BUILDS).read_text().splitlines():
        name, first, prior, last, status, tokens = row.split("\t")
        if name in cases:
            raise ValueError(f"Repeated outcome for {name}")
        for digest, result in [(first, prior), (last, status)]:
            if builds.setdefault(digest, result) != result:
                raise ValueError(f"Conflicting outcomes for {digest}")
        cases[name] = Receipt(Build(first, Result(prior)), Build(last, Result(status)), int(tokens))
    return cases


def inputs(records: str) -> dict[str, tuple[list[str], str]]:
    submissions = {}
    for row in records.splitlines():
        packet, model, effort, arm, version, events, *body = row.split("\t")
        name = f"{packet}-{study.Runner((model, effort)).name.lower()}-{arm}"
        if name in submissions:
            raise ValueError(f"Duplicate session: {name}")
        submissions[name] = (events.split(), "\n".join(body) + "\n")
    return submissions


def verify(checkout: Path, plan: tuple[study.Packet, ...], data: Path) -> dict[str, Receipt]:
    outcomes = receipts(data)
    a, b = ((data / f).read_text() for f in (FIRST, FINAL))
    initial, final = inputs(a), inputs(b)
    first, last = (study.pairs(plan, text, tuple(study.Runner)) for text in [a, b])
    if initial.keys() != final.keys() or initial.keys() != outcomes.keys() or first[0].source.build != last[0].source.build:
        raise ValueError("Assignments or builds changed between attempts")
    for p in plan:
        for job in agent_batch.assignments(p.name):
            row = outcomes[job.name]
            before, candidate = initial[job.name]
            after, answer = final[job.name]
            if after[:len(before)] != before or (row.initial.result == Result.PASS and (candidate, before) != (answer, after)):
                raise ValueError(f"Invalid revision history for {job.name}")
            for attempt, code in [(row.initial, candidate), (row.final, answer)]:
                if identity(edits.change(checkout, p, code)) != attempt.digest:
                    raise ValueError(f"Wrong patch for {job.name}")
    return outcomes


def report(checkout: Path, plan: tuple[study.Packet, ...], data: Path) -> None:
    outcomes = verify(checkout, plan, data)
    reference = {}
    sites = edits.locations()
    for p in plan:
        correct = edits.change(checkout, p, edits.reference(p, sites))
        if not isinstance(correct, edits.Change):
            raise ValueError(f"Could not apply the reference for {p.name}")
        reference[p.name] = correct
    before, after = (study.pairs(plan, (data / name).read_text(), tuple(study.Runner)) for name in (FIRST, FINAL))
    probs = {}
    for runner in study.Runner:
        verified = []
        for arm in study.Arm:
            sessions = [(p.name, outcomes[f"{p.name}-{runner.name.lower()}-{arm}"]) for p in plan]
            initial = {key for key, x in sessions if x.initial.verified(reference[key])}
            final = {key for key, x in sessions if x.final.verified(reference[key])}
            verified.append(final)
            if not initial <= final:
                raise ValueError("A verified first attempt was lost")
            print(*runner.value, arm, "tasks", len(plan), "initial", len(initial), "final", len(final),
                  "repaired", len(final - initial), "feedback tokens", sum(x.feedback_tokens for _, x in sessions))
            for stage, pairs in [("initial", before), ("final", after)]:
                results = Counter(getattr(x, stage).result for _, x in sessions)
                signals = [getattr(pair, arm).exposure for pair in pairs if pair.runner == runner]
                print(" ", stage, *(f"{s}={results[s]}" for s in Result), "inspections", sum(e.commands for e in signals),
                      "output", sum(e.output_tokens for e in signals), "used", sum(bool(e.attempts) for e in signals),
                      "successes", sum(e.successes for e in signals), "attempts", sum(e.attempts for e in signals))
        source, kast = verified
        print(" final", study.compare_output([p for p in after if p.runner == runner], source & kast))
        wins = len(source - kast), len(kast - source)
        probs[runner] = review.exact_mcnemar(*wins)
        print(" final source only", wins[0], "Kast only", wins[1], "ties", len(plan) - sum(wins), "p", probs[runner])
    for runner, value in review.holm(probs).items():
        print(*runner.value, "Holm-adjusted p", value)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    command = parser.add_mutually_exclusive_group(required=True)
    command.add_argument("--checkout", type=Path, help="Clean pinned source tree for offline grading")
    command.add_argument("--collect", type=Path, help="Live root with session receipts and an isolated compiler clone")
    command.add_argument("--qualify", type=Path, help="Run the negative and positive controls in a grading root")
    command.add_argument("--rebuild", type=Path, help="Repeat controls and all submitted edits in a grading root")
    parser.add_argument("--data", type=Path, help="Data folder. Must be new when collecting")
    args = parser.parse_args()
    tasks = edits.frozen()
    if args.qualify or args.rebuild:
        if args.qualify and args.data:
            parser.error("--qualify does not use participants' data")
        records_dir = (args.data or study.DATA) if args.rebuild else None
        for row in rebuild((args.qualify or args.rebuild).resolve(), tasks, records_dir):
            print(*row, sep="\t", flush=True)
        parser.exit()
    if args.collect and not args.data:
        parser.error("--collect requires a new --data folder")
    source = args.checkout or args.collect / "kast-target"
    study.oracle._require_revision(source.resolve(), edits.replica.REVISION)
    if args.collect:
        collect(args.collect.resolve(), tasks, args.data)
    report(source.resolve(), tasks, args.data or study.DATA)
