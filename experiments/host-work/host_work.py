#!/usr/bin/env python3
"""Measure the work that a Kast Host does for a fixed command, and compare it with the kept records.

    host_work.py rulers                      list the rulers
    host_work.py measure [RULER]             measure the Host of this checkout, or of the installed Kast with --installed
    host_work.py compare BEFORE AFTER        compare two record files
    host_work.py history [RULER]             print the kept records of a ruler, oldest first
    host_work.py keep RECORD                 keep a record of committed code in records/

README.md gives the procedure and the meaning of a reference step.
"""

from __future__ import annotations

import argparse
import signal
import sys
import tempfile
from collections.abc import Sequence
from datetime import datetime, timezone
from pathlib import Path
from types import FrameType
from typing import assert_never

import host
from decoding import ContractError
from host import MeasurementError
from records import (
    Comparison, DifferentRulers, Direction, PassComparison, Phase, Record, Ruler, Source, SourceState,
    compare, decode_record, direction, encode_record, load_records, load_rulers,
)
from scale import Scale, load_scale, read_work

HERE = Path(__file__).resolve().parent
REPOSITORY = HERE.parents[1]
RECORDS = HERE / "records"
UNKEPT = REPOSITORY / "build/host-work"
DEFAULT_RULER = "affected-small"
LARGEST_CHANGES = 6
# The clock of one run changes this much without any change of the code.
CLOCK_NOISE_PERCENT = 25


def seconds(millis: int) -> str:
    return f"{millis / 1000:.1f} s"


def describe(record: Record) -> str:
    state = record.source.state
    match state:
        case SourceState.PUBLISHED:
            return f"Kast {record.source.installed_version} ({record.source.commit[:12]})"
        case SourceState.CHECKOUT:
            return f"checkout {record.source.commit[:12]}"
        case SourceState.UNCOMMITTED:
            return f"checkout {record.source.commit[:12]} with uncommitted changes"
        case _:
            assert_never(state)


def summary(scale: Scale, record: Record) -> list[str]:
    lines = [
        f"{record.ruler}: {describe(record)}, measured {record.measured_at}",
        f"  on {record.machine.processor}, {record.machine.cores} cores; steps of scale {scale.version}",
        f"  {'run':<8}{'steps':>14}{'clock':>11}{'ns/step':>9}{'counted time':>14}",
    ]
    unpriced: set[str] = set()
    for phase in Phase:
        run = record.run_of(phase)
        reading = read_work(scale, run.work, record.vocabulary)
        unpriced |= reading.unpriced
        lines.append(
            f"  {phase.value:<8}{reading.steps:>14,}{seconds(run.wall_millis):>11}{reading.nanos_per_step:>9.0f}{reading.counted_percent:>13}%"
        )
    if unpriced:
        lines.append(f"  scale {scale.version} has no price for {', '.join(sorted(unpriced))}")
    return lines


def pass_lines(result: PassComparison) -> list[str]:
    change = f"{100 * (result.after_steps - result.before_steps) / max(1, result.before_steps):+.0f}%"
    lines = [f"{result.phase.value} run: {result.direction.value} WORK, {result.before_steps:,} -> {result.after_steps:,} steps ({change})"]
    lines += [
        f"  {item.operation:<40}{item.before:>13,} -> {item.after:<13,}{item.steps:+15,} steps" for item in result.changes[:LARGEST_CHANGES]
    ]
    if len(result.changes) > LARGEST_CHANGES:
        lines.append(f"  {len(result.changes) - LARGEST_CHANGES} smaller changes")
    for times in result.times:
        lines.append(f"  clock {seconds(times.before_wall_millis)} -> {seconds(times.after_wall_millis)}")
        lines.append(f"  read time outside the counts {seconds(times.before_uncounted_millis)} -> {seconds(times.after_uncounted_millis)}")
        clock = direction(times.before_wall_millis, times.after_wall_millis, CLOCK_NOISE_PERCENT)
        if clock is not Direction.SAME and clock is not result.direction:
            lines.append(f"  CLOCK DISAGREES: {clock.value} time. Look for uncounted work, an operation that got cheaper, or a busy machine.")
    if not result.times:
        lines.append("  clock not compared: the machines differ")
    return lines


def comparison_lines(result: Comparison) -> list[str]:
    lines = ["SAME ANSWER" if result.same_answer else "ANSWER DIFFERS: explain the change of the answer first. A lost fact also removes work."]
    if result.unmeasured:
        lines.append(f"not compared, because one build does not count them: {', '.join(result.unmeasured)}")
    return lines + [line for item in result.passes for line in pass_lines(item)]


def print_comparison(scale: Scale, before: Record, after: Record) -> int:
    print(f"\n{describe(before)} -> {describe(after)}")
    result = compare(scale, before, after)
    match result:
        case DifferentRulers():
            print(f"NOT COMPARABLE: {result.before} and {result.after} are different rulers")
            return 3
        case Comparison():
            print("\n".join(comparison_lines(result)))
            return 0 if result.same_answer else 3
        case _:
            assert_never(result)


def write(directory: Path, record: Record) -> Path:
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / record.file_name
    path.write_text(encode_record(record))
    return path


def shown(path: Path) -> str:
    return str(path.relative_to(REPOSITORY)) if path.is_relative_to(REPOSITORY) else str(path)


def already_measured(kept: Sequence[Record], ruler: Ruler, source: Source) -> tuple[Record, ...]:
    if source.state is SourceState.UNCOMMITTED:
        return ()
    return tuple(record for record in kept if record.ruler_digest == ruler.digest and record.source.build_inputs == source.build_inputs)


def command_measure(scale: Scale, ruler: Ruler, checkout: Path, installed: bool, again: bool) -> int:
    host.tool("kast")
    installation = host.read_installation()
    origin = host.run(["git", "remote", "get-url", "origin"], REPOSITORY, "MISSING_ORIGIN").strip()
    kept = load_records(RECORDS / ruler.id)
    with host.measurement_workspace(ruler, origin) as workspace, tempfile.TemporaryDirectory() as scratch:
        source = (
            host.installed_source(installation, workspace, origin) if installed else host.checkout_source(checkout, installation)
        )
        known = already_measured(kept, ruler, source)
        if known and not again:
            print("ALREADY MEASURED: a kept record has the same Host build inputs; --again measures anyway")
            print("\n".join(summary(scale, known[-1])))
            return 0
        plugin = installation.plugin if installed else host.build_plugin(checkout, Path(scratch))
        measured = host.measure(ruler, workspace, installation, plugin)
    record = Record(
        ruler=ruler.id,
        ruler_digest=ruler.digest,
        measured_at=datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        source=source,
        machine=host.this_machine(),
        answer_digest=measured.answer,
        first=measured.first,
        repeat=measured.repeat,
    )
    path = write(UNKEPT / ruler.id, record)
    print("\n".join(summary(scale, record)))
    print(f"  record      {shown(path)}")
    if not kept:
        print("NO BASELINE: this ruler has no kept record")
        return 0
    return print_comparison(scale, kept[-1], record)


def command_history(scale: Scale, ruler: Ruler) -> int:
    kept = load_records(RECORDS / ruler.id)
    if not kept:
        print(f"{ruler.id} has no kept record")
        return 0
    print(f"{ruler.id}, reference steps of scale {scale.version}")
    print(f"{'measured':<22}{'code':<42}{'first run':>25}{'repeated run':>25}  machine")
    for record in kept:
        runs = "".join(
            f"{read_work(scale, record.run_of(phase).work, record.vocabulary).steps:>14,}{seconds(record.run_of(phase).wall_millis):>11}"
            for phase in Phase
        )
        print(f"{record.measured_at:<22}{describe(record):<42}{runs}  {record.machine.processor}")
    return 0


def command_keep(path: Path, rulers: dict[str, Ruler]) -> int:
    record = decode_record(path.read_text(), path.name)
    if record.source.state is SourceState.UNCOMMITTED:
        raise MeasurementError("UNCOMMITTED_SOURCE: no commit has the measured code; commit it and measure again")
    if record.ruler not in rulers or rulers[record.ruler].digest != record.ruler_digest:
        raise MeasurementError(f"UNKNOWN_RULER: rulers.json has no ruler {record.ruler} with this content")
    print(f"kept {shown(write(RECORDS / record.ruler, record))}")
    return 0


def parser(rulers: Sequence[str]) -> argparse.ArgumentParser:
    root = argparse.ArgumentParser(prog="mise run host-work", description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = root.add_subparsers(dest="command", required=True)
    commands.add_parser("rulers")
    measure = commands.add_parser("measure")
    measure.add_argument("ruler", nargs="?", choices=rulers, default=DEFAULT_RULER)
    build = measure.add_mutually_exclusive_group()
    build.add_argument("--checkout", type=Path, default=REPOSITORY, help="build and measure the Host of this checkout")
    build.add_argument("--installed", action="store_true", help="measure the Host of the installed Kast")
    measure.add_argument("--again", action="store_true", help="measure code that already has a kept record")
    history = commands.add_parser("history")
    history.add_argument("ruler", nargs="?", choices=rulers, default=DEFAULT_RULER)
    pair = commands.add_parser("compare")
    pair.add_argument("before", type=Path)
    pair.add_argument("after", type=Path)
    keep = commands.add_parser("keep")
    keep.add_argument("record", type=Path)
    return root


def main(arguments: Sequence[str]) -> int:
    rulers = dict(load_rulers(HERE / "rulers.json"))
    scale = load_scale(HERE / "scale.json")
    options = parser(list(rulers)).parse_args(arguments)
    match options.command:
        case "rulers":
            for ruler in rulers.values():
                print(f"{ruler.id}: kast {' '.join(ruler.arguments)} at {ruler.commit[:12]}\n  {ruler.purpose}")
            return 0
        case "measure":
            return command_measure(
                scale, rulers[options.ruler], options.checkout.resolve(), options.installed, options.again
            )
        case "history":
            return command_history(scale, rulers[options.ruler])
        case "compare":
            before, after = (decode_record(path.read_text(), path.name) for path in (options.before, options.after))
            return print_comparison(scale, before, after)
        case "keep":
            return command_keep(options.record, rulers)
        case unknown:
            raise AssertionError(f"argparse admitted the undeclared command {unknown}")


def end_on_termination(number: int, frame: FrameType | None) -> None:
    """Leave through each `finally`, so a stopped measurement also stops its Host."""
    del frame
    sys.exit(128 + number)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, end_on_termination)
    try:
        sys.exit(main(sys.argv[1:]))
    except (MeasurementError, ContractError) as error:
        sys.exit(str(error))
