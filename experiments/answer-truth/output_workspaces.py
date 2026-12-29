"""Compile one fresh workspace at a time for the output comparisons.

Each external workspace contains a pinned source tree in a common JVM build.
No upstream wrapper, build logic, tests or resources are copied. Use --sources
to read the commits from local Git clones instead of fetching them from GitHub.
"""

from __future__ import annotations

import argparse
import shutil
import subprocess
import tempfile
from dataclasses import dataclass
from pathlib import Path

from closure_fixture import FIXTURE, REPOSITORY
from output_oracle import verify_calls


@dataclass(frozen=True)
class Project:
    repository: str
    revision: str
    source: str
    dependencies: tuple[str, ...] = ()


PROJECTS: dict[str, Project] = {
    "jvm": Project("amichne/kast", "HEAD", "fixtures/closure/jvm"),
    "advent": Project("tginsberg/advent-2024-kotlin", "718382ab028dd647fdf51dbdce325144ce8eb9e0", "src/main/kotlin"),
    "picnic": Project(
        "JakeWharton/picnic", "5ee1d2168ba34083c82236e5d19493a076270024", "picnic/src/commonMain/kotlin",
        ("com.jakewharton.crossword:crossword:0.4.0",),
    ),
    "json": Project(
        "ralfstx/minimal-json", "c091e6985620da04d5abcd902aafb6c9583c48ea", "com.eclipsesource.json/src/main/java"
    ),
    "http": Project("nanohttpd/nanohttpd", "efb2ebf85a2b06f7c508aba9eaad5377e3a01e81", "core/src/main/java"),
    "cli": Project("cbeust/jcommander", "fe76ea789fb8cc9214c1cacf84d484aecdd091b9", "src/main/java"),
}

BUILD = """plugins { kotlin("jvm") version "2.5.0" }
repositories { mavenCentral() }
kotlin { jvmToolchain(25) }
"""


def git(root: Path, *args: str) -> bytes:
    return subprocess.check_output(["git", "--no-replace-objects", *args], cwd=root)


def copy_sources(project: Project, clone: Path, workspace: Path) -> None:
    """Read the commit's blobs directly. Checkout filters and local edits must not change the sources."""
    tree = git(clone, "ls-tree", "-rz", f"{project.revision}:{project.source}")
    languages = {".kt": "kotlin", ".java": "java"}
    copied = 0
    for entry in tree.decode().rstrip("\0").split("\0"):
        metadata, _, name = entry.partition("\t")
        path = Path(name)
        if path.suffix not in languages:
            continue
        mode, _, blob = metadata.split()
        if mode not in ("100644", "100755") or path.is_absolute() or ".." in path.parts:
            raise ValueError(f"NOT_REGULAR: {name}")
        destination = workspace / "src/main" / languages[path.suffix] / path
        destination.parent.mkdir(parents=True, exist_ok=True)
        with destination.open("xb") as stream:
            stream.write(git(clone, "cat-file", "blob", blob))
        copied += 1
    if not copied:
        raise ValueError(f"NO_SOURCES: {project.repository}/{project.source}")


def stage(project: Project, workspace: Path, sources: Path | None) -> None:
    workspace.mkdir(parents=True)
    if project == PROJECTS["jvm"]:
        shutil.copytree(REPOSITORY / project.source, workspace, dirs_exist_ok=True)
    else:
        if sources is None:
            with tempfile.TemporaryDirectory(dir=workspace.parent) as directory:
                clone = Path(directory)
                git(clone, "init", "-q")
                git(
                    clone, "fetch", "-q", "--no-tags", "--depth=1",
                    f"https://github.com/{project.repository}.git", project.revision,
                )
                copy_sources(project, clone, workspace)
        else:
            copy_sources(project, sources / Path(project.repository).name, workspace)
        (workspace / "settings.gradle.kts").write_text('rootProject.name = "output-comparison"\n', encoding="utf-8")
        dependencies = "".join(f'dependencies {{ implementation("{library}") }}\n' for library in project.dependencies)
        (workspace / "build.gradle.kts").write_text(BUILD + dependencies, encoding="utf-8")
    shutil.copy(FIXTURE / ".gitignore", workspace)
    shutil.copy(REPOSITORY / "gradlew", workspace)
    shutil.copytree(REPOSITORY / "gradle/wrapper", workspace / "gradle/wrapper")
    git(workspace, "init", "-q")
    git(workspace, "-c", "core.autocrlf=false", "add", "-A")
    git(
        workspace, "-c", "user.name=output-comparison", "-c", "user.email=output-comparison@invalid",
        "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null",
        "commit", "-qm", f"{project.repository}@{project.revision} {project.source}",
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--project", action="append", choices=PROJECTS, help="repeat to select several, default jvm")
    parser.add_argument("--sources", type=Path, help="parent of local clones named by repository, e.g. picnic")
    options = parser.parse_args()
    for name in options.project or ["jvm"]:
        workspace = options.out.resolve() / name
        stage(PROJECTS[name], workspace, options.sources)
        subprocess.run(
            [
                "./gradlew", "-q", "--max-workers=2", "-Pkotlin.compiler.execution.strategy=in-process",
                "classes", "testClasses",
            ],
            cwd=workspace,
            check=True,
        )
        if name != "jvm":
            verify_calls(name, workspace)
        print(workspace, flush=True)


if __name__ == "__main__":
    main()
