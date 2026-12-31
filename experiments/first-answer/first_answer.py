#!/usr/bin/env python3
"""Measure the time from a fresh checkout to the first correct, complete Kast answer.

  first_answer.py matrix [--trials N]
      Print the trials of design.json as a GitHub Actions matrix.
  first_answer.py trial --subject ID --revision base|edit --arm ARM --block N --build COMMIT --checkout DIR --out DIR
      Run one trial. Needs a machine or HOME without Kast, a Gradle home or a workspace store.
  first_answer.py controls --subject ID --revision base|edit --checkout DIR
      After a trial: ask the live Host for answers that must not pass, and require the right verdict for each.
  first_answer.py builds --subject ID --revision base|edit --checkout DIR --out DIR
      After a trial: run the build checks of the subject, and ask the CLI that the build made.
  first_answer.py judge --subject ID --revision base|edit --checkout DIR --root DIR --evidence FILE
      Judge a saved evidence.json again. --root is the checkout path of the trial, and --checkout holds the same sources.
  first_answer.py report --out FILE TRIAL...
      Combine trial directories. Reports each time, the median and the range. It claims no gain.

README.md explains each verdict and the clock.
"""

from __future__ import annotations

import argparse
import json
import statistics
import sys
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path

from subjects import HarnessError, Revision, load_subject, reader, subject_ids

import trial
from answer import Verdict, decode_evidence, judge
from decoding import ContractError, as_list, as_object, decode, field, natural, positive, text
from host import MeasurementError

GIB = 1 << 30


@dataclass(frozen=True, slots=True)
class Cell:
    """The trials of one subject, revision and arm."""

    subject: str
    revision: str
    arm: str


@dataclass(frozen=True, slots=True)
class Trial:
    cell: Cell
    block: int
    # What must be equal in every trial of a report. A difference makes the times incomparable.
    conditions: tuple[str, str, str]
    processor: str
    outcome: str
    detail: tuple[str, ...]
    seconds: float
    phases: tuple[tuple[str, float], ...]
    spans: tuple[tuple[str, float], ...]
    rate_limited: bool
    received_gib: float | None
    peak_gib: float | None

    @property
    def valid(self) -> bool:
        return self.outcome == Verdict.MATCHED.name


def read_trial(directory: Path) -> Trial:
    where = str(directory / "manifest.json")
    root = as_object(decode((directory / "manifest.json").read_text(), where), where)
    if text(root, "kind", where) != trial.MANIFEST_KIND:
        raise ContractError(f"{where}.kind: {trial.MANIFEST_KIND} is required")
    subject, clock = as_object(root["subject"], where), as_object(root["clock"], where)
    machine, resources = as_object(root["machine"], where), as_object(root["resources"], where)
    toolchain = as_object(as_object(root["toolchain"], where)["environment"], where)
    outcome, host = as_object(root["outcome"], where), as_object(root["host"], where)
    judged = text(outcome, "type", where) == "JUDGED"
    measured = text(resources, "type", where) == "MEASURED"
    phases: list[tuple[str, float]] = []
    for value in as_list(root["commands"], where):
        command = as_object(value, where)
        phases.append((text(command, "name", where), (natural(command, "end_ns", where) - natural(command, "start_ns", where)) / 1e9))
    spans: list[tuple[str, float]] = []
    if text(host, "type", where) == "HOST_LOG":
        for value in as_list(host["spans"], where):
            span = as_object(value, where)
            spans.append((text(span, "name", where), natural(span, "millis", where) / 1000))
    return Trial(
        cell=Cell(text(subject, "id", where), text(subject, "revision", where), text(root, "arm", where)),
        block=positive(root, "block", where),
        conditions=(text(root, "designDigest", where), text(root, "requestedBuild", where), str(toolchain.get("ImageVersion", "no runner image"))),
        processor=text(machine, "processor", where),
        outcome=text(outcome, "verdict", where) if judged else f"PHASE_FAILED {text(outcome, 'phase', where)} exit {natural(outcome, 'exit', where)}",
        detail=tuple(map(str, as_list(field(outcome, "detail", where), where))) if judged else (),
        seconds=(natural(clock, "stopNs", where) - natural(clock, "startNs", where)) / 1e9,
        phases=tuple(phases),
        spans=tuple(spans),
        rate_limited=host.get("registryRateLimited") is True,
        received_gib=natural(resources, "received_bytes", where) / GIB if measured else None,
        peak_gib=natural(resources, "peak_used_bytes", where) / GIB if measured else None,
    )


def spread(values: Sequence[float]) -> str:
    if not values:
        return "none"
    return f"{statistics.median(values):.0f} ({min(values):.0f} to {max(values):.0f})"


def total(rows: Iterable[tuple[str, float]], name: str) -> float:
    return sum(seconds for found, seconds in rows if found == name)


def known(values: Iterable[float | None]) -> str:
    present = [value for value in values if value is not None]
    return f"{statistics.median(present):.1f}" if present else "not measured"


def report(trials: Sequence[Trial], wanted: int) -> tuple[str, bool]:
    """The text of the report, and whether it is a full result: every trial valid and every cell full."""
    if not trials:
        raise HarnessError("NO_TRIALS: give one or more trial directories")
    conditions = {item.conditions for item in trials}
    if len(conditions) != 1:
        raise HarnessError(f"MIXED_CONDITIONS: the trials differ in design, Kast build or runner image: {sorted(conditions)}")
    design, build, image = next(iter(conditions))
    cells: dict[Cell, list[Trial]] = {}
    for item in sorted(trials, key=lambda found: found.block):
        cells.setdefault(item.cell, []).append(item)
    lines = [
        "# First correct, complete answer", "",
        f"Kast build `{build}`. Design `{design}`. Runner image `{image}`.", "",
        "All times are seconds. A summary is the median and, in parentheses, the range. Only `MATCHED` trials have a time.", "",
        "| Subject | Revision | Arm | Valid | First answer | Each time | Install | Wait and answer | Gradle import | Indexing | Received GiB | Peak memory GiB |",
        "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |",
    ]
    full = True
    failures: list[str] = []
    for cell, found in sorted(cells.items(), key=lambda entry: (entry[0].subject, entry[0].revision, entry[0].arm)):
        valid = [item for item in found if item.valid]
        full = full and len(valid) >= wanted and len(valid) == len(found)
        lines.append("| " + " | ".join([
            cell.subject, cell.revision, cell.arm, f"{len(valid)} of {len(found)}", spread([item.seconds for item in valid]),
            ", ".join(f"{item.seconds:.0f}" for item in valid) or "none", spread([total(item.phases, "install") for item in valid]),
            spread([total(item.phases, "answer") for item in valid]), spread([total(item.spans, "gradle-import") for item in valid]),
            spread([total(item.spans, "indexing") for item in valid]), known(item.received_gib for item in valid), known(item.peak_gib for item in valid),
        ]) + " |")
        failures += [
            f"- {cell.subject} {cell.revision} {cell.arm}, block {item.block}: `{item.outcome}`"
            + (", a registry answered HTTP 429" if item.rate_limited else "") + "".join(f"\n  - {row[:300]}" for row in item.detail[:5])
            for item in found if not item.valid
        ]
    lines += ["", "The Gradle import and the indexing are stages in the Host log. They are inside `Wait and answer` and can overlap, so do not add them.", ""]
    lines += ["## Trials that are not valid", "", *(failures or ["None."]), "", "## Processors", ""]
    lines += [f"- {name}: {sum(item.processor == name for item in trials)} trials" for name in sorted({item.processor for item in trials})]
    if not full:
        lines += ["", f"**This is not a full result.** The design needs {wanted} valid trials in each row, and no other trial."]
    return "\n".join(lines) + "\n", full


def matrix(trials: int) -> str:
    design = trial.load_design()
    rows: list[Mapping[str, object]] = [
        {"subject": subject, "revision": revision.value, "arm": arm, "block": block}
        for block in range(1, trials + 1) for subject in subject_ids() for revision in design.revisions for arm in design.arms
    ]
    return json.dumps(rows)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    modes = parser.add_subparsers(dest="mode", required=True)
    modes.add_parser("matrix").add_argument("--trials", type=int)
    for name in ("trial", "controls", "builds", "judge"):
        mode = modes.add_parser(name)
        mode.add_argument("--subject", choices=subject_ids(), required=True)
        mode.add_argument("--revision", type=Revision, choices=tuple(Revision), required=True)
        mode.add_argument("--checkout", type=Path, required=True)
        if name in ("trial", "builds"):
            mode.add_argument("--out", type=Path, required=True)
        if name == "trial":
            mode.add_argument("--arm", required=True)
            mode.add_argument("--block", type=int, required=True)
            mode.add_argument("--build", required=True)
        if name == "judge":
            mode.add_argument("--root", required=True)
            mode.add_argument("--evidence", type=Path, required=True)
    combined = modes.add_parser("report")
    combined.add_argument("--out", type=Path, required=True)
    combined.add_argument("--trials", type=int, help="valid trials that each row needs; default design.json")
    combined.add_argument("directories", type=Path, nargs="+")
    arguments = parser.parse_args()
    try:
        return dispatch(arguments)
    except (HarnessError, ContractError, MeasurementError) as error:
        print(error, file=sys.stderr)
        return 2


def dispatch(arguments: argparse.Namespace) -> int:
    match arguments.mode:
        case "matrix":
            print(matrix(arguments.trials or trial.load_design().trials))
            return 0
        case "report":
            body, full = report([read_trial(path) for path in arguments.directories], arguments.trials or trial.load_design().trials)
            arguments.out.write_text(body)
            print(body)
            return 0 if full else 1
        case _:
            pass
    subject, revision, checkout = load_subject(arguments.subject), arguments.revision, arguments.checkout.resolve()
    match arguments.mode:
        case "trial":
            record = trial.run_trial(subject, revision, arguments.arm, arguments.block, arguments.build, checkout, arguments.out.resolve())
            print(json.dumps({name: record[name] for name in ("outcome", "commands", "resources", "host")}, indent=2))
            outcome = as_object(record["outcome"], "outcome")
            return 0 if outcome.get("verdict") == Verdict.MATCHED.name else 1
        case "controls":
            failed = 0
            for name, required, judgement in trial.run_controls(subject, revision, checkout):
                passed = judgement.verdict is required
                failed += not passed
                print(f"{'passed' if passed else 'FAILED'}: {name}: required {required.name}, got {judgement.verdict.name} {' '.join(judgement.detail)[:300]}")
            return 1 if failed else 0
        case "builds":
            record = trial.run_builds(subject, revision, checkout, arguments.out.resolve())
            print(json.dumps(record, indent=2))
            built = all(as_object(item, "build")["passed"] is True for item in as_list(record["builds"], "builds"))
            control = as_object(record["compiledControl"], "compiledControl")
            return 0 if built and control.get("verdict", Verdict.MATCHED.name) == Verdict.MATCHED.name else 1
        case "judge":
            evidence = decode_evidence(arguments.evidence.read_text(), arguments.evidence.name)
            others = [subject.key(item) for item in Revision if item is not revision]
            judgement = judge(evidence, subject.target, arguments.root, subject.key(revision), others, reader(checkout))
            print(json.dumps({"verdict": judgement.verdict.name, "detail": list(judgement.detail), "rows": len(judgement.sites)}, indent=2))
            return 0 if judgement.verdict is Verdict.MATCHED else 1
        case _:
            raise HarnessError(f"UNKNOWN_MODE: {arguments.mode}")


if __name__ == "__main__":
    sys.exit(main())
