"""Compare test selection with direct retrieval. Never provide these files to participants."""

import argparse
import json
import os
import re
import sys
from pathlib import Path

import agent_navigation as study
import agent_selection as selection
from agent_batch import build
from agent_navigation_session import host_settings, run_inspection
from agent_selection import SOURCE
from answer_truth import proves_complete

RECORDS = study.DATA / "selection-retrieval.tsv"


def text_files(checkout: Path, name: str) -> frozenset[str]:
    pattern = re.compile(rf"\b{re.escape(name)}\(")
    return frozenset(path.name for path in (checkout / SOURCE / "test").rglob("*.kt")
                     if pattern.search(path.read_text()))


def direct(status: int, output: str) -> frozenset[str] | study.Unanswered:
    if status:
        return study.Unanswered.UNKNOWN
    try:
        response = json.loads(output)
    except json.JSONDecodeError:
        return study.Unanswered.UNKNOWN
    if (not isinstance(response, dict) or not proves_complete(response.get("completeness"))
            or not isinstance(response.get("uses"), list)):
        return study.Unanswered.UNKNOWN
    files = set()
    for site in response["uses"]:
        if (not isinstance(site, dict) or type(site.get("line")) is not int or site["line"] < 1
                or not isinstance(site.get("file"), str)):
            return study.Unanswered.UNKNOWN
        path = Path(site["file"])
        if not path.is_relative_to(SOURCE) or ".." in path.parts:
            return study.Unanswered.UNKNOWN
        if path.is_relative_to(SOURCE / "test") and path.suffix == ".kt":
            files.add(path.name)
    return frozenset(files)


def render(files: frozenset[str] | study.Unanswered) -> str:
    if isinstance(files, study.Unanswered):
        return "?"
    return " ".join(sorted(files)) or "-"


def capture(checkout: Path, evidence: Path, kast: Path, packets: tuple[study.Packet, ...]) -> None:
    version = build(kast) + " " + selection.REVISION
    env = os.environ.copy()
    env.update(host_settings(checkout.parent, study.Workspace.KAST))
    if not evidence.exists():
        evidence.mkdir()
        (evidence / "version").write_text(version + "\n")
    elif (evidence / "version").read_text().strip() != version:
        raise ValueError("Do not mix retrieval results from different builds")
    for packet in packets:
        files = (evidence / (packet.name + ".status"), evidence / (packet.name + ".output"))
        if any(path.exists() for path in files):
            if not all(path.is_file() for path in files):
                raise ValueError(f"Incomplete evidence for {packet.name}")
            continue
        path, line, name = packet.targets[0].rsplit(":", 2)
        command = f"kast uses --name {name} --file {path} --line {line} --relation-in {SOURCE.parent} --json"
        result = run_inspection(study.inspection(command, study.Arm.KAST), checkout, env)
        with files[0].open("x") as status:
            status.write(str(result.returncode) + "\n")
        with files[1].open("xb") as output:
            output.write(result.stdout)
        print(packet.name, name, "exit", result.returncode, len(result.stdout), "bytes", file=sys.stderr, flush=True)


def replay(checkout: Path, evidence: Path, packets: tuple[study.Packet, ...]) -> str:
    version = (evidence / "version").read_text().strip()
    study.require_build(version, study.Workspace.KAST)
    rows = []
    for packet in packets:
        status = int((evidence / (packet.name + ".status")).read_text())
        reply = (evidence / (packet.name + ".output")).read_text()
        files = direct(status, reply)
        search = text_files(checkout, packet.targets[0].rsplit(":", 1)[1])
        rows.append(f"{packet.name}\t{version}\t{status}\t{render(search)}\t{render(files)}")
    return "\n".join(rows) + "\n"


def report(records: str, packets: tuple[study.Packet, ...]) -> None:
    reference = selection.OUTCOMES.read_text()
    counts = selection.by_file(packets, selection.FILE_COUNTS.read_text(), reference)
    truth = selection.expected(packets, reference)
    built = set()
    for method in ("text", "direct"):
        exact = missed = extra = detected = tests = failures = unknown = 0
        for packet, line in zip(packets, records.splitlines(), strict=True):
            name, version, status, text, direct_files = line.split("\t")
            study.require_build(version, study.Workspace.KAST)
            built.add(version)
            if (name != packet.name or len(built) != 1 or text == "?"
                    or not status.isdecimal() or (int(status) and direct_files != "?")):
                raise ValueError(f"Inconsistent retrieval record for {packet.name}")
            answer = study.parse_answers("A " + (text if method == "text" else direct_files), ("A",), files=True)["A"]
            expected = truth[packet.targets[0]]
            grade = study.grade(answer, expected)
            exact += grade.raw_exact
            missed += len(grade.missing)
            extra += len(grade.extra)
            detected += bool(expected - grade.missing)
            unknown += grade.unanswered
            n, failing = selection.project(counts[name], answer)
            tests += n
            failures += failing
        print(method, "exact", exact, "detected", detected, "missed", missed, "extra", extra,
              "tests", tests, "failures", failures, "unknown", unknown)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkout", type=Path, help="Clean pinned Kast target, required for retrieval")
    parser.add_argument("--kast-checkout", type=Path, help="Upstream clone to check current main before capture")
    parser.add_argument("--first", action="store_true", help="Capture only the first packet before widening")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--capture", type=Path, help="New folder for one raw Kast response per case")
    mode.add_argument("--replay", type=Path, help="Recompute both sets from source and saved Kast responses")
    mode.add_argument("--records", type=Path, default=RECORDS, help="Grade projected file sets offline")
    args = parser.parse_args()
    plan = study.plan(selection.TARGETS)
    if args.first and not args.capture:
        parser.error("--first requires --capture")
    if args.capture or args.replay:
        if not args.checkout or (args.capture and not args.kast_checkout):
            parser.error("Provide the target checkout and, for capture, the Kast clone")
        base = args.checkout.resolve()
        study.oracle._require_revision(base, selection.REVISION)
        if selection.choose(base) != plan:
            parser.error("The text screen changed")
        if args.capture:
            if args.first:
                plan = plan[:1]
            capture(base, args.capture, args.kast_checkout.resolve(), plan)
        print(replay(base, args.capture or args.replay, plan), end="")
    else:
        report(args.records.read_text(), plan)
