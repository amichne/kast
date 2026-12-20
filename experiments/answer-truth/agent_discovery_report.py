"""Bind each discovery answer to its prompt, compiler results, measured output and source revision."""

import argparse
import hashlib
import json
from dataclasses import dataclass
from pathlib import Path
from statistics import median

import agent_discovery as trial
import agent_discovery_run as run
import agent_navigation as study
import agent_refactor as edits
import agent_refactor_check as checks
import agent_replication as replica
from agent_discovery import Condition
from agent_refactor_check import Result
from agent_refactor_report import Build, identity
from navigation_report import o200k
from review_placement import exact_mcnemar

RECORDS = study.DATA / "discovery.tsv"


@dataclass(frozen=True)
class Record:
    packet: study.Packet
    runner: study.Runner
    condition: Condition
    version: str
    events: str
    receipt: study.Exposure
    text: str
    build: Build
    prompt_tokens: int
    answer_tokens: int

    def opened(self, what: str) -> bool:
        return any(event.startswith(what + ":0:") for event in self.events.split())


def row(packet: study.Packet, runner: study.Runner, arm: Condition, version: str, events: str,
        answer: str, digest: str, result: Result, prompt_tokens: int, answer_tokens: int) -> str:
    manifest = run.ASSETS.read_text() if arm != Condition.SOURCE else ""
    fields = [packet.name, *runner.value, arm, version, events, json.dumps(answer), digest, result,
              str(prompt_tokens), str(answer_tokens)]
    body = "\t".join(fields)
    signature = hashlib.sha256((trial.prompt(packet, arm) + manifest + body).encode()).hexdigest()
    return body + "\t" + signature


def parse(packet: study.Packet, runner: study.Runner, arm: Condition, line: str) -> Record:
    _, _, _, _, version, events, raw, digest, status, task, answer, _ = line.split("\t")
    study.require_build(version, study.Workspace.KAST)
    result = Build(digest, Result(status))
    text = json.loads(raw)
    if (not version.startswith(replica.REVISION + " ") or not isinstance(text, str)
            or int(task) < 1 or int(answer) < 0 or bool(text) != bool(int(answer))
            or row(packet, runner, arm, version, events, text, digest, result.result, int(task), int(answer)) != line):
        raise ValueError(f"Unexpected or altered submission: {packet.name} {runner.name} {arm}")
    mode = study.Arm.SOURCE if arm == Condition.SOURCE else study.Arm.KAST
    receipt = study.exposure(events.replace(" ", "\n").replace(":", "\t"), mode, tokenized=True)
    return Record(packet, runner, arm, version, events, receipt, text, result, int(task), int(answer))


def collect(root: Path, tasks: tuple[study.Packet, ...], only: str | None) -> None:
    if run.inventory(root / "views") != run.ASSETS.read_text():
        raise ValueError("Menu files changed")
    if only and only not in {p.name for p in tasks}:
        raise ValueError("Unknown packet")
    for i, packet in enumerate(tasks, 1):
        if only and packet.name != only:
            continue
        for key, runner, arm in run.jobs(i, packet):
            folder = root / "runs" / key
            task = (folder / "task").read_text()
            if task != trial.prompt(packet, arm):
                raise ValueError(f"Unexpected task for {key}")
            version = (folder / "version").read_text().strip()
            events = " ".join((folder / "events").read_text().replace("\t", ":").splitlines())
            text = (folder / "answer").read_text()
            patch = edits.change(root / "kast-target", packet, text)
            outcome = checks.check(root, patch)
            line = row(packet, runner, arm, version, events, text, identity(patch), outcome.status, *o200k([task, text]))
            parse(packet, runner, arm, line)
            print(line, flush=True)


def read(tasks: tuple[study.Packet, ...], path: Path) -> list[Record]:
    assignments = [(p, runner, arm) for i, p in enumerate(tasks, 1) for runner, arm in trial.order(i)]
    records = [parse(*job, line) for job, line in zip(assignments, path.read_text().splitlines(), strict=True)]
    if len({r.version for r in records}) != 1:
        raise ValueError("Mixed versions")
    grades = {}
    for item in records:
        if grades.setdefault(item.build.digest, item.build.result) != item.build.result:
            raise ValueError("Inconsistent results for an identical patch")
    return records


def verify(source: Path, records: list[Record], rebuild: Path | None) -> dict[str, edits.Change]:
    references = {}
    sites = edits.locations()
    for item in records:
        packet = item.packet
        if packet.name not in references:
            change = edits.change(source, packet, edits.reference(packet, sites))
            if not isinstance(change, edits.Change):
                raise ValueError("Invalid reference edit")
            references[packet.name] = change
        patch = edits.change(source, packet, item.text)
        if identity(patch) != item.build.digest:
            raise ValueError(f"Answer and patch differ on {packet.name}")
        if item.build.digest == references[packet.name].digest and item.build.result != Result.PASS:
            raise ValueError("Reference patch did not pass")
        if rebuild and checks.check(rebuild, patch).status != item.build.result:
            raise ValueError("A rebuilt patch differs from the original result")
    return references


def report(records: list[Record], references: dict[str, edits.Change]) -> None:
    sites = edits.locations()
    refs = replica.parse_inventory(edits.REFERENCES.read_text())
    tests = []
    for runner in study.Runner:
        groups = {}
        solved = {}
        for condition in Condition:
            group = [x for x in records if x.runner == runner and x.condition == condition]
            groups[condition] = {x.packet.name: x.receipt.output_tokens for x in group}
            solved[condition] = {x.packet.name for x in group if x.build.verified(references[x.packet.name])}
            exact = [0, 0]
            missed = 0
            for x in group:
                answers = study.refactor_answers(x.text.splitlines(), x.packet.labels)
                for label, target in zip(x.packet.labels, x.packet.targets, strict=True):
                    wanted = frozenset(Path(s).name for s in sites[target])
                    result = study.grade(answers[label], wanted)
                    exact[int(target not in refs)] += result.raw_exact
                    missed += len(result.missing & {Path(s).name for s in refs.get(target, ())})
            amounts = list(groups[condition].values())
            print(*runner.value, condition, "verified", len(solved[condition]), "of", len(group),
                  "exact reference and multi-file targets", *exact, "missing references", missed)
            print("  sessions reading skill, recipes, help, querying, successful uses",
                  *(sum(x.opened(k) for x in group) for k in ("skill", "recipes", "help")),
                  sum(bool(x.receipt.attempts) for x in group), sum(x.opened("uses") for x in group))
            print("  inspections", sum(x.receipt.commands for x in group), "output", sum(amounts), "median", median(amounts),
                  "prompts", sum(x.prompt_tokens for x in group), "answers", sum(x.answer_tokens for x in group))
        for arm in (Condition.SOURCE, Condition.INSTALLED):
            local, other = solved[Condition.LOCAL], solved[arm]
            wins, losses = len(local - other), len(other - local)
            pairs = groups[arm]
            p = exact_mcnemar(wins, losses)
            tests.append((runner.name, arm, p))
            print("  local vs", arm, "wins", wins, "losses", losses, "ties", len(pairs) - wins - losses,
                  "less output", sum(groups[Condition.LOCAL][key] < n for key, n in pairs.items()), "p", p)
    for (name, arm, _), value in zip(tests, trial.adjusted([t[2] for t in tests]), strict=True):
        print(name, "local vs", arm, "Holm-adjusted p", value)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument("--collect", type=Path, metavar="ROOT")
    action.add_argument("--checkout", type=Path, help="Regrade with a clean target and recorded build results")
    action.add_argument("--rebuild", type=Path, metavar="ROOT", help="Repeat builds with an isolated compiler")
    parser.add_argument("--packet", help="Only collect one assigned task")
    parser.add_argument("--records", type=Path, default=RECORDS)
    args = parser.parse_args()
    checkout = (args.checkout or (args.collect or args.rebuild) / "kast-target").resolve()
    study.oracle._require_revision(checkout, replica.REVISION)
    plan = study.plan(trial.PLAN)
    if trial.choose(checkout) != plan:
        raise ValueError("Assignment drift")
    if args.collect:
        collect(args.collect.resolve(), plan, args.packet)
    else:
        if args.packet:
            parser.error("--packet requires --collect")
        data = read(plan, args.records)
        report(data, verify(checkout, data, args.rebuild.resolve() if args.rebuild else None))
