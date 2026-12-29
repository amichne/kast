"""Compare fresh Kast sessions with and without the test-tracing section of the skill."""

import argparse
import csv
import hashlib
import os
import re
import shutil
from pathlib import Path

import ci_routes as routes
import impact_report
import impact_session
import review_session
from name_frequency import Arm
from navigation import Record
from overload_session import write

REGRESSION = ("routes-06", "routes-02")
TRANSFER = ("core-01", "core-04", "core-05", "core-07")
CONDITIONS = ("control", "recipe")
ROOT = Path(__file__).resolve().parent


def recipe() -> bytes:
    return (ROOT / "cases/walk-recipe.md").read_bytes()


def prepare_peer(original: Path, peer: Path) -> None:
    """Make a new shell. Copy only public inputs and the five reports with their original timings."""
    if ((original / "submitted").exists() or len((original / "commands.tsv").read_text().splitlines()) != 1
            or {f.name for f in (original / "evidence").iterdir()} != {f"F0{i}.json" for i in range(1, 6)}):
        raise ValueError("Need five fresh walks before either participant starts")
    peer.mkdir(mode=0o700, parents=True)
    for name in ("changes.tsv", "tests.tsv", "files.tsv", "task.txt", "session.tsv", "queries.tsv"):
        shutil.copyfile(original / name, peer / name)
    shutil.copytree(original / "evidence", peer / "evidence")
    (original / "evidence/notes.md").write_bytes(b"")
    (peer / "evidence/notes.md").write_bytes(recipe())
    review_session.isolate(peer, (original / "source").resolve(strict=True), ".")
    review_session.launcher(peer)


def pair(rows: list[dict], case: routes.Case) -> impact_report.Pair[routes.Case, routes.Grade]:
    by_condition = {r["condition"]: r for r in rows}
    if len(rows) != 2 or set(by_condition) != set(CONDITIONS):
        raise ValueError("Expected one fresh answer for each condition")
    first, second = (by_condition[c] for c in CONDITIONS)
    common = ("case", "main", "kast", "model", "complete_reports", "query_ms", "reports_sha256")
    if (first["case"] != case.name or not re.fullmatch(r"[a-f0-9]{64}", first["reports_sha256"])
            or any(first[key] != second[key] for key in common)):
        raise ValueError("Compared different tasks, agents, builds or reports")
    for row, text in ((first, b""), (second, recipe())):
        if row["arm"] != "kast" or row["notes_sha256"] != hashlib.sha256(text).hexdigest():
            raise ValueError("Unexpected arm or skill text")
    return impact_report.observation(first, routes), impact_report.observation(second, routes)


def collect(run: Path, case: routes.Case) -> list[dict]:
    rows = []
    for condition in CONDITIONS:
        episode = run / condition / case.name / "kast"
        row = impact_session.observation(episode, routes)
        rows.append({"condition": condition,
                     "notes_sha256": hashlib.sha256((episode / "evidence/notes.md").read_bytes()).hexdigest(),
                     "reports_sha256": hashlib.sha256((episode / "queries.tsv").read_bytes()).hexdigest(), **row})
    pair(rows, case)
    return rows


def generate_tests() -> list[Record]:
    return routes.specs({name: routes.lookup(name) for name in REGRESSION + TRANSFER})


def call_api(prompt: str, options: Record, context: Record) -> Record:
    case = routes.question(context)
    if prompt.strip() != context["vars"]["task"].strip() or case.name not in REGRESSION + TRANSFER:
        raise ValueError("Unexpected task")
    with Path(os.environ["RECIPE_SUBMISSIONS"]).open() as stream:
        rows = [r for r in csv.DictReader(stream, delimiter="\t") if r["case"] == case.name]
    pair(rows, case)
    condition = options["config"]["condition"]
    [row] = [r for r in rows if r["condition"] == condition]
    return {"output": row["answer"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("prepare", "collect", "report"))
    parser.add_argument("path", type=Path, help="Session directory, or submission ledger for report")
    parser.add_argument("cases", nargs="+", choices=REGRESSION + TRANSFER)
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    run = args.path.resolve()
    if len(set(args.cases)) != len(args.cases) or (args.action == "collect") != bool(args.out):
        parser.error("Choose distinct cases and use --out only for collect")
    cases = [routes.lookup(name) for name in args.cases]
    if args.action == "prepare":
        current = (ROOT.parents[1] / "agent-tools/skills/kast/recipes.md").read_bytes()
        if current.count(recipe()) != 1:
            raise ValueError("The recipe has changed. Register a new version before new sessions.")
        for case in cases:
            path = impact_session.prepare(run / "control", case, Arm.KAST, "gpt-6.2-sol-low")
            peer = run / "recipe" / case.name / "kast"
            prepare_peer(path.parent, peer)
            print(path, peer / "shell", flush=True)
    elif args.action == "collect":
        write([row for case in cases for row in collect(run, case)], args.out)
    else:
        with run.open() as stream:
            rows = list(csv.DictReader(stream, delimiter="\t"))
        if set(args.cases) != {r["case"] for r in rows}:
            raise ValueError("Require every planned comparison exactly once")
        for case in cases:
            matched = pair([r for r in rows if r["case"] == case.name], case)
            for condition, obs in zip(CONDITIONS, matched, strict=True):
                grade = obs.grade
                print(case.name, condition, grade.valid, grade.required, grade.missed, grade.extra,
                      grade.broken, grade.long, grade.invalid, obs.total_ms, obs.query_ms)


if __name__ == "__main__":
    main()
