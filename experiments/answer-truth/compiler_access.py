"""Stage only the pinned compiler and external dependency jars, with no classes from the project."""

import argparse
import csv
import hashlib
import os
import shutil
from pathlib import Path

MANIFEST = Path(__file__).resolve().parent / "cases/kotlin-libraries.tsv"


def inventory(root: Path) -> dict[str, str]:
    result = {}
    for path in sorted(root.rglob("*")):
        if path.is_symlink():
            raise ValueError("Unexpected link in libraries")
        relative = path.relative_to(root).as_posix()
        if path.is_dir() and relative in ("deps", "compiler"):
            continue
        if not path.is_file() or path.suffix != ".jar" or path.parent.name not in ("deps", "compiler"):
            raise ValueError(f"Unexpected file {relative}")
        with path.open("rb") as stream:
            result[relative] = hashlib.file_digest(stream, "sha256").hexdigest()
    if {p.split("/")[0] for p in result} != {"compiler", "deps"}:
        raise ValueError("Expected compiler and dependency jars")
    return result


def verify(root: Path, expected: dict[str, str] | None = None) -> None:
    if expected is None:
        with MANIFEST.open() as stream:
            expected = {r["file"]: r["sha256"] for r in csv.DictReader(stream, delimiter="\t")}
    if inventory(root) != expected:
        raise ValueError("Unexpected compiler or dependency jar set")


def copy_jars(build: Path, output: Path) -> None:
    output.mkdir()
    for source, name in (("compiler.cp", "compiler"), ("test.cp", "deps")):
        target = output / name
        target.mkdir()
        for entry in (build / source).read_text().split(os.pathsep):
            if entry.endswith(".jar"):
                path = Path(entry)
                if (target / path.name).exists():
                    raise ValueError(f"Ambiguous jar {path.name}")
                shutil.copyfile(path, target / path.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path, help="The builder fixture's api/kotlinpoet/build directory")
    parser.add_argument("output", type=Path, help="A new directory outside the workspaces")
    args = parser.parse_args()
    copy_jars(args.build, args.output)
    verify(args.output)
