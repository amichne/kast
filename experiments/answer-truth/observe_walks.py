#!/usr/bin/env -S uv run --locked --script
# /// script
# requires-python = ">=3.12,<3.14"
# dependencies = ["inotify-simple==2.0.1"]
# [tool.uv]
# no-build = true
# [[tool.uv.index]]
# name = "pypi"
# url = "https://pypi.org/simple"
# default = true
# ///
"""Observe first report reads from outside the participants' Linux shells."""

from __future__ import annotations

import csv
import re
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Protocol

from inotify_simple import INotify, flags


class Event(Protocol):
    wd: int
    mask: int
    name: str


class Watch(Protocol):
    """The small part of inotify-simple used by this Linux observer."""

    def add_watch(self, path: str, mask: int, /) -> int: ...
    def read(self, *, timeout: int | None = None) -> list[Event]: ...


@dataclass(frozen=True, slots=True)
class Access:
    case: str
    label: str
    status: str
    first_read_ms: int | None


def classify(*, case: str, label: str, armed: int, start: int, end: int, read: int | None) -> Access:
    if armed > start:
        return Access(case, label, "late_observer", None)
    if read is None:
        return Access(case, label, "unobserved", None)
    if not start <= read <= end:
        return Access(case, label, "outside", None)
    return Access(case, label, "observed", (read - start) // 1_000_000)


def is_report(mask: int, name: str) -> bool:
    return (mask & flags.ACCESS) != 0 and re.fullmatch(r"F0[1-5]\.json", name) is not None


def observe(run: Path) -> list[Access]:
    """Touch one empty marker per prepared case, then 'finish' after the last submission."""
    signals = run / "watch"
    signals.mkdir()
    armed: dict[str, int] = {}
    cases: dict[int, str] = {}
    first: dict[tuple[str, str], int] = {}
    with INotify() as source:
        events: Watch = source
        control = events.add_watch(str(signals), flags.CREATE)
        print("Ready for registrations", flush=True)
        finished = False
        while not finished:
            for event in events.read():
                now = time.monotonic_ns()
                if event.mask & (flags.Q_OVERFLOW | flags.IGNORED | flags.DELETE_SELF | flags.MOVE_SELF) != 0:
                    raise RuntimeError("Lost report watch")
                if event.wd == control:
                    case = event.name
                    if case == "finish":
                        finished = True
                        break
                    if re.fullmatch(r"(routes|ready|core|gson|lang)-[0-9]{2}", case) is None or case in armed:
                        raise ValueError("Unexpected case marker")
                    folder = run / case / "kast" / "evidence"
                    if {f.name for f in folder.iterdir()} != {f"F0{i}.json" for i in range(1, 6)}:
                        raise ValueError("Expected five reports before opening the task")
                    wd = events.add_watch(str(folder), flags.ACCESS | flags.DELETE_SELF | flags.MOVE_SELF)
                    if wd in cases:
                        raise ValueError("Repeated evidence directory")
                    cases[wd] = case
                    armed[case] = time.monotonic_ns()
                    print(case, "armed", flush=True)
                elif is_report(event.mask, event.name):
                    _ = first.setdefault((cases[event.wd], event.name[:3]), now)
    expected = {f.parent.parent.name for f in run.glob("*/kast/session.tsv")}
    if len(armed) == 0 or expected != set(armed):
        raise ValueError("Watch and session inventories differ")
    rows: list[Access] = []
    for case in sorted(armed):
        episode = run / case / "kast"
        with (episode / "commands.tsv").open() as stream:
            step = next(csv.DictReader(stream, delimiter="\t"), None)
        stamp = episode / "submitted"
        for i in range(1, 6):
            label = f"F0{i}"
            if step is None or not stamp.exists():
                rows.append(Access(case, label, "no_submission", None))
                continue
            rows.append(classify(case=case, label=label, armed=armed[case], start=int(step["start_ns"]),
                                 end=int(stamp.read_text()), read=first.get((case, label))))
    return rows


def main(args: list[str]) -> int:
    if len(args) != 2:
        print("usage: observe_walks.py RUN NEW_TABLE.tsv", file=sys.stderr)
        return 2
    rows = observe(Path(args[0]))
    with Path(args[1]).open("x", newline="") as stream:
        out = csv.writer(stream, delimiter="\t", lineterminator="\n")
        out.writerow(["case", "label", "first_read_ms", "status"])
        for row in rows:
            out.writerow([row.case, row.label, row.first_read_ms if row.first_read_ms is not None else "-", row.status])
    return 0


def test_inside_window_only() -> None:
    def event(stamp: int | None, armed: int = 10) -> Access:
        return classify(case="routes-01", label="F01", armed=armed, start=100, end=5_000_100, read=stamp)

    assert event(3_900_100) == Access("routes-01", "F01", "observed", 3)
    assert event(None).status == "unobserved"
    assert event(99).status == event(5_000_101).status == "outside"
    assert event(200, 101).status == "late_observer"


def test_only_file_reads_count(tmp_path: Path) -> None:
    evidence = tmp_path / "with space & dollar $"
    evidence.mkdir()
    sample = evidence / "F03.json"
    _ = sample.write_bytes(b"{}")
    with INotify() as source:
        events: Watch = source
        _ = events.add_watch(str(evidence), flags.ACCESS)
        assert list(evidence.iterdir()) == [sample]
        assert sample.stat().st_size == 2
        assert sample.read_bytes() == b"{}"
        assert [e.name for e in events.read(timeout=0) if is_report(e.mask, e.name)] == ["F03.json"]
    assert not is_report(flags.OPEN, "F01.json")
    assert not is_report(flags.ACCESS, "F06.json")


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
