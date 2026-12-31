"""The subjects, the one change of each scenario, and what the change must invalidate.

The predictions were written before the first run. A trial reports each difference from them.
"""

from __future__ import annotations

import os
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path


class Kind(StrEnum):
    """The components of a baseline, by the names that its manifest uses."""

    DISTRIBUTION = "GRADLE_DISTRIBUTION"
    MODULES = "GRADLE_MODULES"
    GENERATED = "GRADLE_GENERATED_JARS"
    TRANSFORMS = "GRADLE_TRANSFORMS"
    INDEX = "WORKSPACE_INDEX"


class ScenarioError(Exception):
    pass


type Edit = Callable[[Path], None]


def replace(file: str, old: str, new: str) -> Edit:
    def edit(root: Path) -> None:
        path = root / file
        body = path.read_text()
        if body.count(old) != 1:
            raise ScenarioError(f"EDIT_NOT_UNIQUE: {file} holds {body.count(old)} times {old!r}")
        path.write_text(body.replace(old, new))

    return edit


def write(file: str, body: str) -> Edit:
    def edit(root: Path) -> None:
        path = root / file
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(body)

    return edit


def append(file: str, body: str) -> Edit:
    def edit(root: Path) -> None:
        path = root / file
        path.write_text(path.read_text() + body)

    return edit


def both(*edits: Edit) -> Edit:
    def edit(root: Path) -> None:
        for one in edits:
            one(root)

    return edit


def other_jdk(root: Path) -> None:
    """Build with the JDK that LAB_JDK names. It must differ from the JDK that Gradle uses without this line."""
    home = os.environ.get("LAB_JDK") or ""
    if not (Path(home) / "bin/javac").is_file():
        raise ScenarioError(f"MISSING_ENV: set LAB_JDK to the home of another JDK, not {home!r}")
    append("gradle.properties", f"\norg.gradle.java.home={home}\n")(root)


@dataclass(frozen=True, slots=True)
class Scenario:
    edit: Edit
    # Components with other content after a new production. The index is always produced again when a production runs.
    changes: frozenset[Kind]
    # Components of the base baseline that a consumer with the change must refuse.
    refused: frozenset[Kind] = frozenset()
    # Whether a consumer of the base baseline must index library files again.
    queues_libraries: bool = False
    # Whether it must index JDK files again.
    queues_jdk: bool = False
    # Whether `buildInputs` must differ. A change that it cannot see gives a producer no reason to run.
    seen_by_build_inputs: bool = True


@dataclass(frozen=True, slots=True)
class Question:
    name: str
    file: str
    line: int


@dataclass(frozen=True, slots=True)
class Subject:
    repository: str
    commit: str
    policy: str
    question: Question
    scenarios: Mapping[str, Scenario]
    # The changes that `chain` applies one after the other, each on top of the earlier ones.
    chain: tuple[str, ...]


NOTHING: frozenset[Kind] = frozenset()
CONTENT = frozenset({Kind.MODULES, Kind.TRANSFORMS})
KP_CATALOG = "gradle/libs.versions.toml"
KP_WRAPPER = "gradle/wrapper/gradle-wrapper.properties"

KOTLINPOET = Subject(
    repository="https://github.com/square/kotlinpoet",
    commit="0f21f81084abc86c406e915137b070936e2e7516",
    policy="""{"schemaVersion": 1,
 "prepare": [":kotlinpoet:compileKotlinJvm", ":interop:ksp:test-processor:compileKotlin"],
 "readiness": {"name": "FileSpec", "file": "kotlinpoet/src/jvmMain/kotlin/com/squareup/kotlinpoet/FileSpec.kt"}}
""",
    question=Question("ClassName", "kotlinpoet/src/jvmMain/kotlin/com/squareup/kotlinpoet/ClassName.kt", 30),
    scenarios={
        "docs": Scenario(append("README.md", "\nA documentation change.\n"), NOTHING, seen_by_build_inputs=False),
        "source": Scenario(
            append(
                "interop/ksp/src/main/kotlin/com/squareup/kotlinpoet/ksp/utils.kt",
                "\ninternal fun baselineProbe(name: ClassName): String = name.canonicalName\n",
            ),
            NOTHING,
            seen_by_build_inputs=False,
        ),
        "dependency": Scenario(replace(KP_CATALOG, "assertk:assertk:0.28.1", "assertk:assertk:0.28.0"), CONTENT, queues_libraries=True),
        "plugin": Scenario(replace(KP_CATALOG, 'dokka", version = "2.3.1"', 'dokka", version = "2.3.0"'), CONTENT),
        "generator": Scenario(replace(KP_CATALOG, "auto-service-ksp:1.2.0", "auto-service-ksp:1.1.0"), CONTENT),
        "wrapper": Scenario(
            both(
                replace(KP_WRAPPER, "gradle-9.9.4-bin.zip", "gradle-9.9.3-bin.zip"),
                replace(
                    KP_WRAPPER,
                    "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b",
                    "4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b",
                ),
            ),
            frozenset(Kind),
            refused=frozenset(Kind),
            queues_libraries=True,
        ),
        "jdk": Scenario(other_jdk, NOTHING, queues_jdk=True),
        "lockfile": Scenario(append("kotlin-js-store/yarn.lock", "\n# A lock file change.\n"), NOTHING, seen_by_build_inputs=False),
    },
    chain=("source", "dependency", "generator", "plugin"),
)

KAST_CATALOG = "gradle/libs.versions.toml"
KAST = Subject(
    repository="https://github.com/amichne/kast",
    commit="d1b2a2601dcadb6753424cae0ba7628f006e7005",
    policy="""{"schemaVersion": 1,
 "prepare": [":cli:installDist"],
 "readiness": {"name": "KastDirectToolSession",
  "file": "kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/direct/KastDirectToolSession.kt"},
 "hostHeapMib": 6144}
""",
    question=Question(
        "KastDirectToolSession", "kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/direct/KastDirectToolSession.kt", 27
    ),
    scenarios={
        "docs": Scenario(append("README.md", "\nA documentation change.\n"), NOTHING, seen_by_build_inputs=False),
        "source": Scenario(
            append(
                "kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell/CoordinatedPublicSession.kt",
                "\ninternal fun baselineProbe(session: KastDirectToolSession): Boolean = session.tools.isEmpty()\n",
            ),
            NOTHING,
            seen_by_build_inputs=False,
        ),
        "dependency": Scenario(replace(KAST_CATALOG, 'sqlite-jdbc = "3.55.0.0"', 'sqlite-jdbc = "3.54.1.0"'), CONTENT, queues_libraries=True),
        "plugin": Scenario(replace(KAST_CATALOG, 'shadow = "9.6.1"', 'shadow = "9.4.1"'), CONTENT),
        # A convention plugin is a source file of an included build, so the names of `buildInputs` do not cover it.
        "convention": Scenario(
            append("build-logic/src/main/kotlin/kast.runtime-app.gradle.kts", "\n// A change of build logic.\n"),
            NOTHING,
            seen_by_build_inputs=False,
        ),
        "lockfile": Scenario(
            replace("gradle/verification-metadata.xml", "<components>", "<components>\n      <!-- A lock file change. -->"),
            NOTHING,
            seen_by_build_inputs=False,
        ),
    },
    chain=("source", "dependency", "convention", "plugin"),
)

SUBJECTS: Mapping[str, Subject] = {"kotlinpoet": KOTLINPOET, "kast": KAST}


