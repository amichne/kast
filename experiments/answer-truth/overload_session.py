"""Prepare a single-use migration shell, then seal the agent's edits and timings for Promptfoo."""

import argparse
import csv
import hashlib
from dataclasses import asdict
from pathlib import Path

import builder_oracle
import overload_migration as m
import overload_oracle as oracle
import package_review as reviews
import review_session as session
from name_frequency import Arm
from output_comparison import installed
from overload_workspaces import clean, project_for


def write(rows: list[dict], path: Path) -> None:
    with path.open("x", newline="", encoding="utf-8") as out:
        writer = csv.DictWriter(out, fieldnames=list(rows[0]), delimiter="\t", lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def prepare(run: Path, batch: m.Batch, arm: Arm, model: str) -> Path:
    main, version = installed("kast")
    root = reviews.checkout(batch.project)
    project = project_for(batch)
    clean(root, project.tree)
    episode = run / batch.name / arm.value
    episode.mkdir(parents=True, mode=0o700)
    (episode / "task.txt").write_text(m.instructions(batch, arm))
    (episode / "changes.tsv").write_text(m.declarations(batch))
    write([{"case": batch.name, "arm": arm.value, "model": model, "main": main,
            "kast": version, "revision": project.revision, "tree": project.tree}], episode / "session.tsv")
    if arm is Arm.KAST:
        session.capture(batch, root, episode, "src/test")
    session.isolate(episode, root / "src", ".", writable_tests=True)
    return session.launcher(episode)


def control(batch: m.Batch, arm: Arm, patch: m.Patch) -> dict:
    task = m.instructions(batch, arm)
    return {"case": batch.name, "arm": arm.value, "task_sha256": hashlib.sha256(task.encode()).hexdigest(),
            "patch": patch.encode()}


def observation(episode: Path, api: Path) -> dict:
    batch = m.lookup(episode.parent.name)
    arm = Arm(episode.name)
    project = project_for(batch)
    root = reviews.checkout(batch.project)
    clean(root, project.tree)
    with (episode / "session.tsv").open() as stream:
        [row] = csv.DictReader(stream, delimiter="\t")
    if ((row["case"], row["arm"], row["revision"], row["tree"])
            != (batch.name, arm.value, project.revision, project.tree)
            or (episode / "task.txt").read_text() != m.instructions(batch, arm)
            or (episode / "changes.tsv").read_text() != m.declarations(batch)
            or (episode / "source").resolve(strict=True) != root / "src"):
        raise ValueError(f"Episode inputs changed: {episode}")
    work = session.work(episode, len(batch.targets) if arm is Arm.KAST else 0)
    patch = m.extract(batch, root / "src/test/java", episode / "edits")
    if patch.invalid:
        compiled = "invalid"
    elif batch.files:
        compiled = builder_oracle.compile_patch(api / batch.project, root, batch, patch)
    else:
        compiled = oracle.compiles(api / batch.project, batch, patch.edits)
    if not compiled and patch.edits == batch.edits:
        raise ValueError(f"Exact patch did not compile: {batch.name}")
    return {**row, **asdict(work), "total_ms": work.total_ms, "compiled": compiled,
            **control(batch, arm, patch)}


def controls() -> list[dict]:
    """Offline assertion checks only. Each pair has one known right and one known wrong patch."""
    rows = []
    for name, defect in (("gson-add", "omit"), ("gson-get", "swap"), ("gson-fromJson", "extra")):
        batch = m.catalog()[name]
        first, second = (t.sites[0] for t in batch.targets[:2])
        wrong = set(batch.edits)
        if defect in ("omit", "swap"):
            wrong.remove(m.Edit(first, "F01"))
        if defect == "swap":
            wrong.remove(m.Edit(second, "F02"))
            wrong.add(m.Edit(second, "F01"))
            wrong.add(m.Edit(first, "F02"))
        if defect == "extra":
            # The old (String, Class) call also type-checks against (String, Type).
            file = "src/test/java/com/google/gson/DefaultInetAddressTypeAdapterTest.java"
            wrong.add(m.Edit(m.Site(file, 45, 30), "F01"))
        rows.append(control(batch, Arm.SOURCE, m.Patch(batch.edits)))
        rows.append(control(batch, Arm.KAST, m.Patch(frozenset(wrong))))
    return rows


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(required=True, dest="action")
    start = commands.add_parser("prepare")
    start.add_argument("--run", type=Path, required=True)
    start.add_argument("--case", required=True)
    start.add_argument("--arm", choices=[a.value for a in Arm], required=True)
    start.add_argument("--model", required=True)
    finish = commands.add_parser("collect")
    finish.add_argument("--run", type=Path, required=True)
    finish.add_argument("--api", type=Path, required=True)
    finish.add_argument("--out", type=Path, required=True)
    check = commands.add_parser("controls")
    check.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if args.action == "prepare":
        print(prepare(args.run.resolve(), m.lookup(args.case), Arm(args.arm), args.model))
    elif args.action == "collect":
        rows = [observation(p.parent, args.api) for p in sorted(args.run.glob("*/*/session.tsv"))]
        write(rows, args.out)
    else:
        write(controls(), args.out)


if __name__ == "__main__":
    main()
