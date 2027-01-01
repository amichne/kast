#!/usr/bin/env python3
"""Measure the time from a fresh checkout to the first correct, complete Kast answer.

  first_answer.py matrix --build COMMIT [--trials N]
      Print the trials of design.json as a GitHub Actions matrix.
  first_answer.py trial --subject ID --revision base|edit --arm ARM --block N --build COMMIT --checkout DIR --out DIR
      Run one trial. Needs a machine or HOME without Kast, a Gradle home or a workspace store.
  first_answer.py controls --subject ID --revision base|edit --checkout DIR --out DIR
      After a trial: ask the live Host for answers that must not pass, and require the right verdict for each.
  first_answer.py builds --subject ID --revision base|edit --checkout DIR --out DIR
      After a trial: run the build checks of the subject, and ask the CLI that the build made.
  first_answer.py judge --subject ID --revision base|edit --checkout DIR --root DIR --evidence FILE
      Judge a saved evidence.json again. --root is the checkout path of the trial, and --checkout holds the same sources.
  first_answer.py report --out FILE --keys RESULT [--trials N] [--observations FILE] TRIAL...
      Combine trial directories. Reports each time, the median and the range, and tests the claim of
      design.json. RESULT is the result of the check that compiles the subjects again: success, failure, cancelled, skipped or not-run.
      --observations writes the rows of the record `first-answer`, and only for a full result of every planned trial.

AGENTS.md explains each verdict and the clock.
"""

from __future__ import annotations

import argparse
import json
import statistics
import sys
from collections.abc import Callable, Collection, Iterable, Mapping, Sequence
from dataclasses import dataclass, replace
from itertools import product
from pathlib import Path

from subjects import HarnessError, Revision, load_subject, reader, subject_ids

import trial
from answer import Verdict, decode_evidence, judge
from decoding import ContractError, as_list, as_object, decode, field, natural, positive, text
from evidence import EvidenceError, require_planned, tsv
from host import MeasurementError
from rank_test import Group, judge_claim

GIB = 1 << 30
# Runners with one label come from more than one cloud, and their kernels keep a little more or less memory for themselves.
SAME_MEMORY = 0.05


@dataclass(frozen=True, slots=True, order=True)
class Cell:
    """The trials of one subject, revision and arm on one platform. The order of the fields is the order of the rows."""

    platform: str
    subject: str
    revision: str
    arm: str

    def __str__(self) -> str:
        return f"{self.platform} {self.subject} {self.revision} {self.arm}"


@dataclass(frozen=True, slots=True)
class Trial:
    cell: Cell
    block: int
    # What must be equal in every trial of a report, by name. A difference makes the times incomparable.
    conditions: Mapping[str, str]
    # What must be equal in every trial of one platform.
    equipment: Mapping[str, str]
    # What must be equal in every trial of one subject and revision, also between arms and platforms.
    sources: Mapping[str, str]
    # The index that the Host started from, and what the restore says about each component.
    seed: str
    receipt: str
    # What the Host decided about the Gradle model that it found. `CURRENT` starts no import.
    model: str
    # The digest of the `kast` command.
    command: str | None
    # The runtime of the installed Kast. A trial that failed before the installation has none.
    runtime: str | None
    attempt: str
    # The checks after the clock that ran, and those that did not pass.
    checks: frozenset[str]
    failed_checks: tuple[str, ...]
    processor: str
    # The kernel names the cloud of a hosted runner.
    kernel: str
    ram_gib: float
    outcome: str
    detail: tuple[str, ...]
    seconds: float
    phases: tuple[tuple[str, float], ...]
    spans: tuple[tuple[str, float], ...]
    rate_limited: bool
    received_gib: float | None
    peak_gib: float | None

    @property
    def machine_kind(self) -> tuple[str, str]:
        """The processor and the cloud, which is the last part of a kernel name such as `7.0.0-1018-aws`."""
        return self.processor, self.kernel.rpartition("-")[2]

    @property
    def valid(self) -> bool:
        return self.outcome == Verdict.MATCHED.name

    @property
    def after_phases(self) -> float:
        """The time from the end of the phases of the arm. For a cold trial, this is a start with the tools installed."""
        return total(self.phases, "answer")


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


def require_start(outcome: str, detail: tuple[str, ...], arm: str, seed: str) -> tuple[str, tuple[str, ...]]:
    design = trial.load_design()
    if outcome != Verdict.MATCHED.name or arm not in design.arms or seed == design.arms[arm].starts_from:
        return outcome, detail
    return "WRONG_START", (f"the arm {arm} starts from {design.arms[arm].starts_from}, and the Host says {seed}",)


def index_seed(root: Mapping[str, object], where: str) -> str:
    """Which index the Host says it started from. The document is Kast's, so an unknown shape stays visible as text."""
    record = as_object(root["baseline"], where).get("workspaceSeed", "ABSENT")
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
    arm, seed = text(root, "arm", where), index_seed(root, where)
    outcome, detail = require_start(outcome, detail, arm, seed)
    receipt = as_object(root["baseline"], where).get("receipt", "ABSENT")
    checks = read_checks(directory)
    return Trial(
        cell=Cell(text(root, "platform", where), text(subject, "id", where), text(subject, "revision", where), arm),
        block=positive(root, "block", where),
        conditions={
            "design": text(root, "designDigest", where),
            "Kast build": text(root, "requestedBuild", where),
            "harness": text(harness, "commit", where) + (" with local changes" if field(harness, "changed", where) is True else ""),
        },
        equipment={
            "runner image": str(settings.get("ImageVersion", "none")),
            "machine": f"{text(machine, 'system', where)} {text(machine, 'architecture', where)}, {positive(machine, 'cores', where)} cores",
        },
        sources={
            "commit": text(subject, "commit", where), "tree": text(subject, "tree", where), "key": text(subject, "keySha256", where),
        },
        seed=seed,
        receipt=receipt if isinstance(receipt, str) else json.dumps(receipt, sort_keys=True),
        model=text(host, "gradleModel", where) if text(host, "type", where) == "HOST_LOG" else "NO_HOST_LOG",
        command=text(as_object(field(as_object(root["kast"], where), "command", where), where), "sha256", where) if "kast" in root else None,
        runtime=text(as_object(root["kast"], where), "runtimeSha256", where) if "kast" in root else None,
        attempt=str(settings.get("GITHUB_RUN_ATTEMPT", "1")),
        checks=frozenset(checks),
        failed_checks=tuple(name for name, passed in checks.items() if not passed),
        processor=text(machine, "processor", where),
        kernel=text(machine, "release", where),
        ram_gib=positive(machine, "ramBytes", where) / GIB,
        outcome=outcome,
        detail=detail,
        seconds=(natural(clock, "stopNs", where) - natural(clock, "startNs", where)) / 1e9,
        phases=tuple(phases),
        spans=tuple(spans),
        rate_limited=field(root, "rateLimited", where) is True,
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


def differences(name: str, found: Iterable[Mapping[str, str]]) -> list[str]:
    rows = list(found)
    return [
        f"- {name}: the trials differ in the {key}: {', '.join(f'`{value}`' for value in values)}"
        for key in (rows[0] if rows else ()) if len(values := sorted({row[key] for row in rows})) != 1
    ]


def memory_differences(name: str, found: Iterable[Trial]) -> list[str]:
    sizes = sorted(item.ram_gib for item in found)
    if not sizes or sizes[-1] - sizes[0] <= SAME_MEMORY * sizes[-1]:
        return []
    return [f"- {name}: the trials differ in the memory: {sizes[0]:.1f} to {sizes[-1]:.1f} GiB"]


@dataclass(frozen=True, slots=True)
class Selection:
    """The rows of one run. A comparison is inside one platform and one subject, so each can have its own run."""

    platforms: Collection[str]
    subjects: Collection[str]

    def includes(self, cell: Cell) -> bool:
        return cell.platform in self.platforms and cell.subject in self.subjects


def planned(design: trial.Design, trials: int, chosen: Selection, build: str) -> list[tuple[Cell, int]]:
    """Every trial that a full result has, in the order of the matrix."""
    return [(cell, block) for block in range(1, trials + 1) for cell in planned_cells(design, build) if chosen.includes(cell)]


def planned_cells(design: trial.Design, build: str) -> list[Cell]:
    """An arm that restores the baselines of another Kast build has no rows."""
    return [
        Cell(platform.name, subject, revision.value, name)
        for platform in design.platforms for subject in subject_ids() for revision in design.revisions
        for name, arm in design.arms.items() if arm.runs(platform.name, subject, build)
    ]


def compare(cells: Mapping[Cell, Sequence[Trial]], design: trial.Design, chosen: Selection, build: str, full: bool) -> list[str]:
    """The rule of design.json, which is there before the first trial that it judges. Each platform and subject has its own result.

    The candidate competes with two times of the same control trials: the whole time, and the time after the installation.
    """
    rule = design.comparison
    limit = design.claim_limit(len(subject_ids()))
    controls: tuple[tuple[str, Callable[[Trial], float]], ...] = (
        (f"`{rule.control}`", lambda item: item.seconds), (f"`{rule.control}` with the tools installed", lambda item: item.after_phases),
    )
    rows: dict[tuple[str, str], list[Cell]] = {}
    for cell in planned_cells(design, build):
        if cell.arm == rule.candidate and chosen.includes(cell):
            rows.setdefault((cell.platform, cell.subject), []).append(cell)
    lines: list[str] = []
    for ((platform, subject), found), (against, control_seconds) in product(rows.items(), controls):
        problems: list[str] = [] if full else ["the result is not full"]
        times: dict[str, list[Group]] = {}
        for cell in found:
            candidate = [item for item in cells.get(cell, ()) if item.valid]
            control = [item for item in cells.get(replace(cell, arm=rule.control), ()) if item.valid]
            if {len(candidate), len(control)} != {design.trials}:
                problems.append(f"{cell.revision} does not have {design.trials} valid trials of each arm")
                continue
            if any(item.rate_limited for item in (*candidate, *control)):
                problems.append(f"{cell.revision} has a trial that a server slowed with HTTP 429")
            times[cell.revision] = [
                Group([item.seconds for item in candidate if item.machine_kind == kind], [control_seconds(item) for item in control if item.machine_kind == kind])
                for kind in sorted({item.machine_kind for item in (*candidate, *control)})
            ]
        finding = judge_claim(times, limit)
        problems += finding.objections
        verdict = f"**NOT_SHOWN**: {'; '.join(problems)}" if problems else "**FASTER**"
        medians = ", ".join(f"{name} {low:.0f} s against {high:.0f} s" for name, (low, high) in finding.medians.items()) or "none"
        lines.append(f"- {subject} on {platform}, `{rule.candidate}` against {against}: {verdict}. Medians: {medians}. p = {float(finding.chance):.2g}, limit {float(limit):.2g}.")
    return lines or [f"This run has no trials of `{rule.candidate}` to compare with `{rule.control}`."]


def report(trials: Sequence[Trial], unread: Sequence[str], keys: str, wanted: int, chosen: Selection) -> tuple[str, bool]:
    """The text of the report, and whether nothing is absent and nothing failed."""
    if not trials:
        raise HarnessError(f"NO_TRIALS: no directory has a manifest; without one: {list(unread)}")
    design = trial.load_design()
    if {item.conditions["design"] for item in trials} != {design.digest}:
        raise HarnessError("ANOTHER_DESIGN: the trials have another design.json than this harness")
    cells: dict[Cell, list[Trial]] = {}
    for item in sorted(trials, key=lambda found: found.block):
        cells.setdefault(item.cell, []).append(item)
    places = [(item.cell, item.block) for item in trials]
    if len(places) != len(set(places)):
        raise HarnessError("DUPLICATE_TRIAL: two directories have the same platform, subject, revision, arm and block")
    mixed = differences("all trials", [item.conditions for item in trials])
    for name in sorted({item.cell.platform for item in trials}):
        mixed += differences(f"all trials on {name}", [item.equipment for item in trials if item.cell.platform == name])
        mixed += memory_differences(f"all trials on {name}", [item for item in trials if item.cell.platform == name])
        # A build has another runtime and command for each platform.
        mixed += differences(
            f"all valid trials on {name}", [
                {"Kast runtime": str(item.runtime), "Kast command": str(item.command)}
                for item in trials if item.valid and item.cell.platform == name
            ]
        )
    for question in sorted({(item.cell.subject, item.cell.revision) for item in trials}):
        mixed += differences(" ".join(question), [item.sources for item in trials if (item.cell.subject, item.cell.revision) == question])
    # Trials of two builds are a problem above, and then no build gives a full result.
    build = min(item.conditions["Kast build"] for item in trials)
    expected = planned(design, wanted, chosen, build)
    equipment = {
        name: sorted({f"{item.equipment['machine']}, image `{item.equipment['runner image']}`" for item in trials if item.cell.platform == name})
        for name in {item.cell.platform for item in trials}
    }
    lines = [
        "# First correct, complete answer", "",
        *(f"- {name.capitalize()}: {', '.join(f'`{value}`' for value in sorted({item.conditions[name] for item in trials}))}" for name in trials[0].conditions),
        *(f"- {name}: {', '.join(value)}" for name, value in sorted(equipment.items())), "",
        "All times are seconds. A summary is the median and, in parentheses, the range. Only `MATCHED` trials have a time.", "",
        "| Platform | Subject | Revision | Arm | Valid | First answer | Each time | Before the question | Wait and answer | Gradle import | Indexing | Received GiB | Peak memory GiB |",
        "|" + " --- |" * 13,
    ]
    problems = [*mixed, *(f"- No manifest: `{name}`" for name in unread)]
    for cell in sorted({cell for cell, _ in expected} | set(cells)):
        found = cells.get(cell, [])
        valid = [item for item in found if item.valid]
        summary = ["not combined"] * 7 if mixed else [
            spread([item.seconds for item in valid]), spread([sum(seconds for name, seconds in item.phases if name != "answer") for item in valid]),
            spread([total(item.phases, "answer") for item in valid]), spread([total(item.spans, "gradle-import") for item in valid]),
            spread([total(item.spans, "indexing") for item in valid]), known(item.received_gib for item in valid), known(item.peak_gib for item in valid),
        ]
        times = ", ".join(f"{item.seconds:.0f}" for item in valid) or "none"
        lines.append("| " + " | ".join([cell.platform, cell.subject, cell.revision, cell.arm, f"{len(valid)} of {len(found)}", summary[0], times, *summary[1:]]) + " |")
    for item in trials:
        name = f"{item.cell}, block {item.block}"
        if not item.valid:
            problems.append(f"- {name}: `{item.outcome}`" + "".join(f"\n  - {row[:300]}" for row in item.detail[:5]))
        if item.attempt != "1":
            problems.append(f"- {name}: the trial is from attempt {item.attempt} of the run, so an earlier result is not here")
        problems += [f"- {name}: the check `{check}` failed" for check in item.failed_checks]
        # The checks run in the first block, as the workflow says.
        if item.block == 1:
            problems += [f"- {name}: the check `{check}` has no result" for check in CHECKS if check not in item.checks]
    problems += [f"- {cell}, block {block}: no trial" for cell, block in expected if (cell, block) not in places]
    if keys != "success":
        problems.append(f"- The check of the answer keys: `{keys}`")
    lines += ["", "The Gradle import and the indexing are stages in the Host log. They are inside `Wait and answer` and can overlap, so do not add them.", ""]
    lines += ["## Problems", "", *(problems or ["None. Each planned trial is valid, and the controls, the builds and the answer keys passed."])]
    lines += ["", "## Comparison", "", *compare(cells, design, chosen, build, not problems)]
    lines += ["", "## Each trial", "", "| Trial | Seconds | Outcome | Started from | Gradle model | Restore receipt | HTTP 429 | Processor | Kernel | Memory GiB |", "|" + " --- |" * 10]
    lines += [
        f"| {cell} {item.block} | {f'{item.seconds:.0f}' if item.valid else 'none'} | {item.outcome} | {item.seed} | {item.model} "
        f"| {item.receipt[:600].replace('|', ' ')} | {'yes' if item.rate_limited else 'no'} | {item.processor} | {item.kernel} | {item.ram_gib:.1f} |"
        for cell, found in sorted(cells.items()) for item in found
    ]
    if wanted < design.trials:
        lines += ["", f"**This run shows that the harness works. It is not the measurement:** it has {wanted} of the {design.trials} trials of each row."]
    known_rows = [*(platform.name for platform in design.platforms), *subject_ids()]
    if absent := [name for name in known_rows if name not in {*chosen.platforms, *chosen.subjects}]:
        lines += ["", f"This run did not include {', '.join(absent)}."]
    for arm, platform, baselines in (
        (name, platform, found) for name, arm in design.arms.items() for platform, found in arm.baselines.items() if platform in chosen.platforms
    ):
        if baselines.build == build:
            lines += ["", f"`{arm}` on {platform} restores baselines that Kast build `{baselines.build}` made: "
                      + ", ".join(f"{subject} `{found.reference}` with the policy `{found.policy.stem}`" for subject, found in sorted(baselines.subjects.items())) + "."]
        else:
            lines += ["", f"This run did not include `{arm}` on {platform}, because Kast build `{baselines.build}` made its baselines."]
    if problems:
        lines += ["", "**This is not a full result.**"]
    return "\n".join(lines) + "\n", not problems


def observations(trials: Sequence[Trial], design: trial.Design, chosen: Selection, full: bool) -> str:
    """One row for each planned trial. A result with a problem is not a record."""
    if not full:
        raise HarnessError("NOT_A_FULL_RESULT: the report names each problem")
    if slowed := [f"{item.cell} {item.block}" for item in trials if item.rate_limited]:
        raise HarnessError(f"SLOWED_BY_A_SERVER: HTTP 429 changed the time of {slowed}")

    def name(cell: Cell, block: int) -> str:
        return f"{cell} {block}".replace(" ", "-")

    build = trials[0].conditions["Kast build"]
    rows = sorted(trials, key=lambda item: (item.cell, item.block))
    require_planned([name(item.cell, item.block) for item in rows], [name(*row) for row in planned(design, design.trials, chosen, build)])
    return tsv(
        ["id", "subject", "revision", "arm", "machine", "seconds", "after_install_seconds"],
        [
            [name(item.cell, item.block), item.cell.subject, item.cell.revision, item.cell.arm, " on ".join(item.machine_kind),
             f"{item.seconds:.3f}", f"{item.after_phases:.3f}"]
            for item in rows
        ],
    )


def selected(design: trial.Design, platforms: Sequence[str], subjects: Sequence[str]) -> Selection:
    known_names = [platform.name for platform in design.platforms]
    if unknown := sorted(set(platforms) - set(known_names)):
        raise HarnessError(f"UNKNOWN_PLATFORM: {unknown}; design.json has {known_names}")
    return Selection(platforms or known_names, subjects or subject_ids())


def matrix(trials: int, chosen: Selection, build: str) -> str:
    design = trial.load_design()
    by_name = {platform.name: platform for platform in design.platforms}
    rows: list[Mapping[str, object]] = [
        {
            "platform": cell.platform, "runner": by_name[cell.platform].runner, "home": by_name[cell.platform].home,
            "subject": cell.subject, "revision": cell.revision, "arm": cell.arm, "block": block,
        }
        for cell, block in planned(design, trials, chosen, build)
    ]
    return json.dumps(rows)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    modes = parser.add_subparsers(dest="mode", required=True)
    rows = modes.add_parser("matrix")
    rows.add_argument("--build", required=True, help="the Kast commit of the trials")
    rows.add_argument("--trials", type=int, help="trials of each row; default design.json")
    rows.add_argument("--platforms", nargs="*", default=[], help="only these platforms; default each one of design.json")
    rows.add_argument("--subjects", nargs="*", choices=subject_ids(), default=[], help="only these subjects; default each one")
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
    combined.add_argument("--platforms", nargs="*", default=[], help="only these platforms; default each one of design.json")
    combined.add_argument("--subjects", nargs="*", choices=subject_ids(), default=[], help="only these subjects; default each one")
    combined.add_argument("--observations", type=Path, help="write the rows of the record here")
    combined.add_argument("directories", type=Path, nargs="+")
    arguments = parser.parse_args()
    try:
        return dispatch(arguments)
    except (HarnessError, ContractError, EvidenceError, MeasurementError) as error:
        print(error, file=sys.stderr)
        return 2


def dispatch(arguments: argparse.Namespace) -> int:
    match arguments.mode:
        case "matrix":
            design = trial.load_design()
            print(matrix(arguments.trials or design.trials, selected(design, arguments.platforms, arguments.subjects), arguments.build))
            return 0
        case "report":
            present = [path for path in arguments.directories if (path / "manifest.json").is_file()]
            unread = [path.name for path in arguments.directories if path not in present]
            design = trial.load_design()
            wanted, chosen = arguments.trials or design.trials, selected(design, arguments.platforms, arguments.subjects)
            trials = [read_trial(path) for path in present]
            body, full = report(trials, unread, arguments.keys, wanted, chosen)
            arguments.out.write_text(body)
            print(body)
            if arguments.observations is not None:
                arguments.observations.write_text(observations(trials, design, chosen, full))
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
