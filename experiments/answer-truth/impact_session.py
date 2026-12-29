"""Collect short, independent CI selection sessions. The agent never reads the compiler key."""

import argparse
import csv
import hashlib
import shutil
import subprocess
from dataclasses import asdict
from pathlib import Path

import change_impact as impact
import package_review as reviews
import review_session as session
from name_frequency import Arm
from output_comparison import installed
from overload_session import write
from overload_workspaces import POET, clean


def rebuild(directory: Path) -> None:
    """Read only the original sources and Gradle's dependency jars, then compare the two keys."""
    root = directory / "work" / POET.module
    build = directory / "api" / POET.module / "build"
    clean(root, POET.tree)
    graph = directory / "calls.tsv"
    with graph.open("x") as out:
        subprocess.run(
            ["java", "-Xmx2600m", "-cp", (build / "compiler.cp").read_text(),
             str(Path(__file__).with_name("ImpactGraph.java").resolve()), str(build / "test.cp")],
            cwd=root, stdout=out, check=True,
        )
    key = directory / impact.KEY.name
    tests = directory / impact.TESTS.name
    impact.select(graph, key, tests)
    if key.read_bytes() != impact.KEY.read_bytes() or tests.read_bytes() != impact.TESTS.read_bytes():
        raise ValueError("Kotlin compiler output differs from the checked-in key")
    print(f"Verified {len(impact.catalog())} matrices. Source screen: {', '.join(impact.screen())}")


def prepare(run: Path, case: impact.Case, arm: Arm, model: str) -> Path:
    main, version = installed("kast")
    root = reviews.checkout(POET.module)
    clean(root, POET.tree)
    episode = run / case.name / arm.value
    episode.mkdir(parents=True, mode=0o700)
    (episode / "task.txt").write_text(impact.instructions(case, arm))
    (episode / "changes.tsv").write_text(impact.declarations(case))
    shutil.copyfile(impact.TESTS, episode / "tests.tsv")
    write([{"case": case.name, "arm": arm.value, "model": model, "main": main, "kast": version,
            "revision": POET.revision, "tree": POET.tree}], episode / "session.tsv")
    if arm is Arm.KAST:
        commands = [
            (label, ["kast", "walk", "--name", r.name, "--file", r.file, "--line", str(r.line),
                     "--relation", "callers", "--depth", str(impact.DEPTH), "--json"])
            for label, r in case.labelled
        ]
        session.reports(commands, root, episode)
    session.isolate(episode, root / "src", ".")
    return session.launcher(episode)


def observation(episode: Path) -> dict:
    case = impact.catalog()[episode.parent.name]
    arm = Arm(episode.name)
    root = reviews.checkout(POET.module)
    clean(root, POET.tree)
    with (episode / "session.tsv").open() as stream:
        [record] = csv.DictReader(stream, delimiter="\t")
    if ((record["case"], record["arm"], record["revision"], record["tree"])
            != (case.name, arm.value, POET.revision, POET.tree)
            or (episode / "task.txt").read_text() != impact.instructions(case, arm)
            or (episode / "changes.tsv").read_text() != impact.declarations(case)
            or (episode / "tests.tsv").read_bytes() != impact.TESTS.read_bytes()
            or (episode / "source").resolve(strict=True) != root / "src"):
        raise ValueError(f"Episode inputs changed: {episode}")
    work = session.work(episode, len(case.roots) if arm is Arm.KAST else 0)
    complete = 0
    if arm is Arm.KAST:
        with (episode / "queries.tsv").open() as stream:
            for row in csv.DictReader(stream, delimiter="\t"):
                raw = (episode / "evidence" / (row["label"] + ".json")).read_bytes()
                if hashlib.sha256(raw).hexdigest() != row["sha256"]:
                    raise ValueError("Changed evidence")
                complete += row["state"] == "COMPLETE"
    return {**record, **asdict(work), "total_ms": work.total_ms, "complete_reports": complete,
            "task_sha256": impact.fingerprint(case, arm), "answer": (episode / "impact.txt").read_text()}


def controls() -> list[dict]:
    rows = []
    for name, defect in zip(impact.screen()[:3], ("omit", "extra", "distance"), strict=True):
        case = impact.catalog()[name]
        answer = [f"{f} {t} {d}" for (f, t), d in sorted(case.expected.items())]
        wrong = list(answer)
        if defect == "omit":
            wrong.pop()
        elif defect == "extra":
            test = next(f"T{i:03}" for i in range(1, 826) if f"T{i:03}" not in case.roots[0].tests)
            wrong.append(f"F01 {test} 1")
        else:
            wrong[0] = wrong[0][:-1] + str(int(wrong[0][-1]) % 3 + 1)
        for arm, body in ((Arm.SOURCE, answer), (Arm.KAST, wrong)):
            rows.append({"case": name, "arm": arm.value, "task_sha256": impact.fingerprint(case, arm),
                         "answer": "\n".join(body) + "\n"})
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(required=True, dest="action")
    commands.add_parser("rebuild").add_argument("directory", type=Path)
    start = commands.add_parser("prepare")
    start.add_argument("--run", type=Path, required=True)
    start.add_argument("--case", required=True)
    start.add_argument("--arm", choices=[a.value for a in Arm], required=True)
    start.add_argument("--model", required=True)
    finish = commands.add_parser("collect")
    finish.add_argument("--run", type=Path, required=True)
    finish.add_argument("--out", type=Path, required=True)
    commands.add_parser("controls").add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if args.action == "rebuild":
        rebuild(args.directory.resolve())
    elif args.action == "prepare":
        print(prepare(args.run.resolve(), impact.catalog()[args.case], Arm(args.arm), args.model))
    elif args.action == "collect":
        write([observation(f.parent) for f in sorted(args.run.glob("*/*/session.tsv"))], args.out)
    else:
        write(controls(), args.out)


if __name__ == "__main__":
    main()
