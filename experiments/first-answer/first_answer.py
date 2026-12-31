#!/usr/bin/env python3
"""Measure the time from a fresh checkout to the first correct, complete Kast answer.

  first_answer.py matrix [--trials N]
      Print the trials of design.json as a GitHub Actions matrix.
  first_answer.py trial --subject ID --revision base|edit --arm ARM --block N --build COMMIT --checkout DIR --out DIR
      Run one trial. Needs a machine or HOME without Kast, a Gradle home or a workspace store.
  first_answer.py controls --subject ID --revision base|edit --checkout DIR --out DIR
      After a trial: ask the live Host for answers that must not pass, and require the right verdict for each.
  first_answer.py builds --subject ID --revision base|edit --checkout DIR --out DIR
      After a trial: run the build checks of the subject, and ask the CLI that the build made.
  first_answer.py judge --subject ID --revision base|edit --checkout DIR --root DIR --evidence FILE
      Judge a saved evidence.json again. --root is the checkout path of the trial, and --checkout holds the same sources.
  first_answer.py report --out FILE --keys RESULT [--trials N] TRIAL...
      Combine trial directories. Reports each time, the median and the range. It claims no gain. RESULT is the result
      of the check that compiles the subjects again: success, failure, cancelled, skipped or not-run.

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
    # What must be equal in every trial of a report, by name. A difference makes the times incomparable.
    conditions: Mapping[str, str]
    # What must be equal in every trial of one cell.
    sources: Mapping[str, str]
    # The runtime of the installed Kast. A trial that failed before the installation has none.
    runtime: str | None
    attempt: str
    # The checks after the clock that ran, and those that did not pass.
    checks: frozenset[str]
    failed_checks: tuple[str, ...]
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


CHECKS = ("controls", "builds")


def read_checks(directory: Path) -> Mapping[str, bool]:
    results: dict[str, bool] = {}
    for name in CHECKS:
        path = directory / f"{name}.json"
        if path.is_file():
            root = as_object(decode(path.read_text(), str(path)), str(path))
            if text(root, "kind", str(path)) != trial.CHECK_KIND:
                raise ContractError(f"{path}.kind: {trial.CHECK_KIND} is required")
            results[name] = field(root, "passed", str(path)) is True
    return results


def read_outcome(root: Mapping[str, object], where: str) -> tuple[str, tuple[str, ...]]:
    outcome = as_object(root["outcome"], where)
    kind = text(outcome, "type", where)
    match kind:
        case "JUDGED":
            wanted, found = text(root, "requestedBuild", where), text(as_object(field(root, "kast", where), where), "commit", where)
            if wanted != found:
                return "WRONG_BUILD", (f"the trial asked for {wanted}, and Kast {found} answered",)
            return text(outcome, "verdict", where), tuple(map(str, as_list(field(outcome, "detail", where), where)))
        case "PHASE_FAILED":
            return "PHASE_FAILED", (f"{text(outcome, 'phase', where)} ended with exit code {field(outcome, 'exit', where)}",)
        case "UNFINISHED":
            return "UNFINISHED", ("the harness stopped before it could judge the trial",)
        case _:
            raise ContractError(f"{where}.outcome.type: {kind!r} is unknown")


def index_seed(root: Mapping[str, object], where: str) -> str:
    """Which index the Host says it started from. The document is Kast's, so an unknown shape stays visible as text."""
    record = field(as_object(root["baseline"], where), "workspaceSeed", where)
    if record == "ABSENT":
        return "ABSENT"
    result = as_object(record, where).get("result", "NO_RESULT")
    return text(as_object(result, where), "type", where) if result != "NO_RESULT" else "NO_RESULT"


def read_trial(directory: Path) -> Trial:
    where = str(directory / "manifest.json")
    root = as_object(decode((directory / "manifest.json").read_text(), where), where)
    if text(root, "kind", where) != trial.MANIFEST_KIND:
        raise ContractError(f"{where}.kind: {trial.MANIFEST_KIND} is required")
    subject, clock = as_object(root["subject"], where), as_object(root["clock"], where)
    machine, resources = as_object(root["machine"], where), as_object(root["resources"], where)
    settings = as_object(as_object(root["toolchain"], where)["environment"], where)
    harness, host = as_object(root["harness"], where), as_object(root["host"], where)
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
    outcome, detail = read_outcome(root, where)
    checks = read_checks(directory)
    return Trial(
        cell=Cell(text(subject, "id", where), text(subject, "revision", where), text(root, "arm", where)),
        block=positive(root, "block", where),
        conditions={
            "design": text(root, "designDigest", where),
            "Kast build": text(root, "requestedBuild", where),
            "harness": text(harness, "commit", where) + (" with local changes" if field(harness, "changed", where) is True else ""),
            "runner image": str(settings.get("ImageVersion", "none")),
            "machine": f"{text(machine, 'system', where)} {text(machine, 'architecture', where)}, {positive(machine, 'cores', where)} cores, "
                       f"{round(positive(machine, 'ramBytes', where) / GIB)} GiB",
        },
        sources={
            "commit": text(subject, "commit", where), "tree": text(subject, "tree", where), "key": text(subject, "keySha256", where),
            "index seed": index_seed(root, where) if phases and outcome != "PHASE_FAILED" else "",
        },
        runtime=text(as_object(root["kast"], where), "runtimeSha256", where) if "kast" in root else None,
        attempt=str(settings.get("GITHUB_RUN_ATTEMPT", "1")),
        checks=frozenset(checks),
        failed_checks=tuple(name for name, passed in checks.items() if not passed),
        processor=text(machine, "processor", where),
        outcome=outcome,
        detail=detail,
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


def require_equal(name: str, found: Iterable[Mapping[str, str]]) -> Mapping[str, str]:
    rows = list(found)
    for key in rows[0]:
        values = sorted({row[key] for row in rows})
        if len(values) != 1:
            raise HarnessError(f"MIXED_CONDITIONS: {name}: the trials differ in {key}: {values}")
    return rows[0]


def planned(design: trial.Design, trials: int) -> list[tuple[Cell, int]]:
    """Every trial that a full result has, in the order of the matrix."""
    return [
        (Cell(subject, revision.value, arm), block)
        for block in range(1, trials + 1) for subject in subject_ids() for revision in design.revisions for arm in design.arms
    ]


def report(trials: Sequence[Trial], unread: Sequence[str], keys: str, wanted: int) -> tuple[str, bool]:
    """The text of the report, and whether nothing is absent and nothing failed."""
    if not trials:
        raise HarnessError(f"NO_TRIALS: no directory has a manifest; without one: {list(unread)}")
    design = trial.load_design()
    conditions = require_equal("all trials", [item.conditions for item in trials])
    if conditions["design"] != design.digest:
        raise HarnessError("MIXED_CONDITIONS: the trials have another design.json than this harness")
    runtimes = {item.runtime for item in trials if item.valid}
    if len(runtimes) > 1:
        raise HarnessError(f"MIXED_CONDITIONS: the valid trials used {len(runtimes)} different Kast runtimes")
    cells: dict[Cell, list[Trial]] = {}
    for item in sorted(trials, key=lambda found: found.block):
        cells.setdefault(item.cell, []).append(item)
    for cell, found in cells.items():
        require_equal(str(cell), [item.sources for item in found if item.valid] or [{}])
    places = [(item.cell, item.block) for item in trials]
    if len(places) != len(set(places)):
        raise HarnessError("DUPLICATE_TRIAL: two directories have the same subject, revision, arm and block")
    expected = planned(design, wanted)
    lines = [
        "# First correct, complete answer", "",
        *(f"- {name.capitalize()}: `{value}`" for name, value in conditions.items()), "",
        "All times are seconds. A summary is the median and, in parentheses, the range. Only `MATCHED` trials have a time.", "",
        "| Subject | Revision | Arm | Valid | First answer | Each time | Install | Wait and answer | Gradle import | Indexing | Received GiB | Peak memory GiB |",
        "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |",
    ]
    problems = [f"- No manifest: `{name}`" for name in unread]
    for cell in sorted({cell for cell, _ in expected} | set(cells), key=lambda item: (item.subject, item.revision, item.arm)):
        found = cells.get(cell, [])
        valid = [item for item in found if item.valid]
        lines.append("| " + " | ".join([
            cell.subject, cell.revision, cell.arm, f"{len(valid)} of {len(found)}", spread([item.seconds for item in valid]),
            ", ".join(f"{item.seconds:.0f}" for item in valid) or "none", spread([total(item.phases, "install") for item in valid]),
            spread([total(item.phases, "answer") for item in valid]), spread([total(item.spans, "gradle-import") for item in valid]),
            spread([total(item.spans, "indexing") for item in valid]), known(item.received_gib for item in valid), known(item.peak_gib for item in valid),
        ]) + " |")
    for item in trials:
        name = f"{item.cell.subject} {item.cell.revision} {item.cell.arm}, block {item.block}"
        if not item.valid:
            problems.append(
                f"- {name}: `{item.outcome}`" + (", a registry answered HTTP 429" if item.rate_limited else "")
                + "".join(f"\n  - {row[:300]}" for row in item.detail[:5])
            )
        problems += [f"- {name}: the check `{check}` failed" for check in item.failed_checks]
        # The checks run in the first block, as the workflow says.
        if item.block == 1:
            problems += [f"- {name}: the check `{check}` has no result" for check in CHECKS if check not in item.checks]
    problems += [f"- {cell.subject} {cell.revision} {cell.arm}, block {block}: no trial" for cell, block in expected if (cell, block) not in places]
    if keys != "success":
        problems.append(f"- The check of the answer keys: `{keys}`")
    lines += ["", "The Gradle import and the indexing are stages in the Host log. They are inside `Wait and answer` and can overlap, so do not add them.", ""]
    lines += ["## Problems", "", *(problems or ["None. Each planned trial is valid, and the controls, the builds and the answer keys passed."])]
    lines += ["", "## Machines", ""]
    lines += [f"- {name}: {sum(item.processor == name for item in trials)} trials" for name in sorted({item.processor for item in trials})]
    again = [item for item in trials if item.attempt != "1"]
    if again:
        lines += ["", f"{len(again)} trials come from a second or later attempt of the run. The earlier attempts of the run have the first results."]
    if wanted < design.trials:
        lines += ["", f"**This run shows that the harness works. It is not the measurement:** it has {wanted} of the {design.trials} trials of each row."]
    if problems:
        lines += ["", "**This is not a full result.**"]
    return "\n".join(lines) + "\n", not problems


def matrix(trials: int) -> str:
    rows: list[Mapping[str, object]] = [
        {"subject": cell.subject, "revision": cell.revision, "arm": cell.arm, "block": block} for cell, block in planned(trial.load_design(), trials)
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
        if name in ("trial", "controls", "builds"):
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
    combined.add_argument("--keys", choices=("success", "failure", "cancelled", "skipped", "not-run"), required=True)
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
            present = [path for path in arguments.directories if (path / "manifest.json").is_file()]
            unread = [path.name for path in arguments.directories if path not in present]
            body, full = report([read_trial(path) for path in present], unread, arguments.keys, arguments.trials or trial.load_design().trials)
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
            rows = trial.run_controls(subject, revision, checkout, arguments.out.resolve())
            for item in rows:
                found = f"{item.judgement.verdict.name} {' '.join(item.judgement.detail)[:300]}"
                print(f"{'passed' if item.passed else 'FAILED'}: {item.name}: required {item.required.name}, got {found}")
            return 0 if all(item.passed for item in rows) else 1
        case "builds":
            record = trial.run_builds(subject, revision, checkout, arguments.out.resolve())
            print(json.dumps(record, indent=2))
            return 0 if record["passed"] is True else 1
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
