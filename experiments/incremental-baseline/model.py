"""Test the reuse of a Gradle model (`kast index export --include-project`) with the repository in fixtures/incremental-baseline.

    model.py produce --out DIR           open the fixture, then export its model and its index
    model.py trial --case CASE --out DIR restore one export in another checkout with one change, and judge the answer
    model.py local --case CASE --out DIR make the change on one machine: with a running Host, during a stop, in a second
                                         checkout, and as a control on another machine that never saw the old build
    model.py move --subject S --base LAYOUT --out DIR
                                         move the model of a repository to another checkout, and compare with an import

Each case asks for every use of `Target`. The expected rows come from the sources of that checkout, not from Kast.
Settings are those of lab.py. LAB_LAYERS must also hold the Gradle files that the fixture needs.
"""

from __future__ import annotations

import argparse
import dataclasses
import json
import os
import shutil
import subprocess
import sys
from collections.abc import Mapping
from dataclasses import dataclass
from enum import StrEnum
from pathlib import Path
from typing import cast

from lab import BASE, GRADLE, HERE, LabError, Machine, ask, check_out, host_log, queued, setting
from scenarios import SUBJECTS, Edit, Question, append, both, replace, write

RESTORED = "gradle-home"
TARGET = "app/src/main/kotlin/demo/Target.kt"
GENERATED = "app/build/generated/fixture/demo/Generated.kt"


class Archive(StrEnum):
    MODEL = "model.zip"
    INDEX = "index.zip"
    NONE = "none"


@dataclass(frozen=True, slots=True)
class Case:
    edit: Edit
    archive: Archive
    generate: bool
    # Files that hold a use of Target in this checkout, with the number of rows.
    expected: Mapping[str, int]
    # Whether the Host may skip the Gradle import. A changed build must be imported again.
    imports: bool
    # Whether the generated sources are old after the edit, so that a checkout with a build of before needs a new one.
    regenerate: bool = False


def unchanged(_: Path) -> None:
    pass


ROWS = {TARGET: 2, "app/src/main/kotlin/demo/Consumer.kt": 1, GENERATED: 2}
WITHOUT_GENERATED = {name: count for name, count in ROWS.items() if name != GENERATED}
EXTRA = write("app/src/extra/kotlin/demo/Extra.kt", "package demo\n\nfun extra(): Int = Target(\"extra\").name.length\n")
WITH_EXTRA = {**ROWS, "app/src/extra/kotlin/demo/Extra.kt": 1}
SOURCE_SET = '\nkotlin.sourceSets.named("main") { kotlin.srcDir("src/extra/kotlin") }\n'
CONVENTION = "build-logic/src/main/kotlin/fixture.kotlin.gradle.kts"
CASES: Mapping[str, Case] = {
    "cold": Case(unchanged, Archive.NONE, True, ROWS, imports=True),
    "index": Case(unchanged, Archive.INDEX, True, ROWS, imports=True),
    "model": Case(unchanged, Archive.MODEL, True, ROWS, imports=False),
    # The generated directory is absent, as in each fresh checkout before `generate` ran.
    "model-without-generated": Case(unchanged, Archive.MODEL, False, WITHOUT_GENERATED, imports=False),
    "index-without-generated": Case(unchanged, Archive.INDEX, False, WITHOUT_GENERATED, imports=True),
    "source": Case(
        replace("app/src/main/kotlin/demo/Consumer.kt", "listOf(written(), generated())", "listOf(Target(\"new\"), generated())"),
        Archive.MODEL, True, {**ROWS, "app/src/main/kotlin/demo/Consumer.kt": 2}, imports=False,
    ),
    "generator-input": Case(
        write("generator/template.txt", "package demo\n\nfun generated(): Target = Target(Target(\"a\").name)\n"),
        Archive.MODEL, True, {**ROWS, GENERATED: 3}, imports=False, regenerate=True,
    ),
    # Each of the next changes adds a source directory, so a model that is wrongly current omits a use.
    "build-script": Case(both(EXTRA, append("app/build.gradle.kts", SOURCE_SET)), Archive.MODEL, True, WITH_EXTRA, imports=True),
    "convention-plugin": Case(
        both(EXTRA, replace(CONVENTION, "kotlin.srcDir(generate)", 'kotlin.srcDir(generate); kotlin.srcDir("src/extra/kotlin")')),
        Archive.MODEL, True, WITH_EXTRA, imports=True,
    ),
    "plugin-class": Case(
        both(EXTRA, replace("build-logic/src/main/kotlin/ConventionalSources.kt", "listOf()", 'listOf("src/extra/kotlin")')),
        Archive.MODEL, True, WITH_EXTRA, imports=True,
    ),
    # No Gradle project owns the directory of this script.
    "applied-script": Case(
        both(EXTRA, replace("shared/sources.gradle", "extraSources = []", "extraSources = ['src/extra/kotlin']")),
        Archive.MODEL, True, WITH_EXTRA, imports=True,
    ),
    "build-parameter-file": Case(
        both(
            EXTRA,
            write("app/extra-sources.txt", "src/extra/kotlin\n"),
        ),
        Archive.MODEL, True, WITH_EXTRA, imports=True,
    ),
    "lockfile": Case(replace("app/gradle.lockfile", "guava:33.7.1-jre", "guava:33.6.0-jre"), Archive.MODEL, True, ROWS, imports=True),
    "catalog": Case(
        replace("gradle/libs.versions.toml", 'serialization = "1.13.0"', 'serialization = "1.12.0"'), Archive.MODEL, True, ROWS, imports=True
    ),
}  # fmt: skip


def fixture(directory: Path, edit: Edit) -> Path:
    if directory.exists():
        raise LabError(f"CHECKOUT_EXISTS: {directory}")
    shutil.copytree(HERE.parents[1] / "fixtures/incremental-baseline", directory)
    # The wrapper of this repository, so that no second copy of its JAR exists.
    wrapper = "gradle/wrapper/gradle-wrapper.jar"
    shutil.copy2(HERE.parents[1] / wrapper, directory / wrapper)
    edit(directory)
    git = ("git", "-C", str(directory), "-c", "user.name=lab", "-c", "user.email=lab@example.invalid", "-c", "core.hooksPath=/dev/null")
    for command in (("init", "--quiet"), ("add", "--all"), ("commit", "--quiet", "--message", "fixture")):
        _ = subprocess.run((*git, *command), check=True)
    return directory


def generate(machine: Machine, checkout: Path) -> None:
    script = (
        # Kast refuses a store that other users can read, and here Gradle can make it first.
        'umask 077; cd "$1"; store=$HOME/.local/share/kast-workspaces; '
        'GRADLE_USER_HOME=$store/shared/gradle JAVA_HOME=$(ls -d "$store"/runtimes/*/host/jbr) ./gradlew --console=plain :app:generate'
    )
    _ = machine.run("generate", "bash", "-euc", script, "generate", str(checkout))


def rows(machine: Machine, checkout: Path) -> tuple[str, dict[str, int], float]:
    ran = machine.run(
        "ask", "bash", "-c", 'cd "$1" && shift && exec "$@"', "ask", str(checkout),
        "kast", "uses", "--name", "Target", "--file", TARGET, "--line", "3", "--json", allow_failure=True,
    )  # fmt: skip
    _ = (machine.evidence / f"{machine.name}-answer.json").write_text(ran.stdout)
    document = ran.document()
    if "uses" not in document:
        return f"REFUSED {json.dumps(document)[:300]}", {}, ran.seconds
    counts: dict[str, int] = {}
    for row in cast(list[dict[str, object]], document["uses"]):
        counts[str(row["file"])] = counts.get(str(row["file"]), 0) + 1
    return str(cast(dict[str, object], document["completeness"])["state"]), counts, ran.seconds


def produce(out: Path) -> None:
    checkout = fixture(Path(setting("LAB")) / "checkouts/model-producer", unchanged)
    with Machine("model-producer", out) as machine:
        generate(machine, checkout)
        for archive, options in ((Archive.MODEL, ["--include-project"]), (Archive.INDEX, [])):
            _ = machine.run("wait", "kast", "workspace", "wait", "--workspace", str(checkout))
            _ = machine.run(
                f"export-{archive}", "kast", "index", "export", "--workspace", str(checkout), "--output", str(out / archive), "--json",
                *options,
            )  # fmt: skip
        keep_gradle_files(machine, out)


def keep_gradle_files(machine: Machine, out: Path) -> None:
    """A model names the JARs of its Gradle home. Without one of them Kast uses the index alone, so a trial restores them."""
    for part in ("wrapper/dists", "caches/modules-2", "caches/*/transforms", "caches/*/generated-gradle-jars"):
        for made in (machine.home / GRADLE).glob(part):
            inside = made.relative_to(machine.home)
            # Kast refuses a store whose directories other users can read, and an upper layer sets their mode.
            for parent in reversed(inside.parents):
                (out / RESTORED / parent).mkdir(parents=True, exist_ok=True)
                shutil.copystat(machine.home / parent, out / RESTORED / parent)
            _ = shutil.copytree(made, out / RESTORED / inside, symlinks=True, ignore=shutil.ignore_patterns("*.lock"))


def trial(name: str, out: Path) -> dict[str, object]:
    # A deeper path than the producer's shows that neither the name nor the depth of the checkout matters.
    checkout = fixture(Path(setting("LAB")) / "checkouts/other/depth" / f"model-{name}", CASES[name].edit)
    with Machine(f"model-{name}", out, (out / RESTORED,)) as machine:
        return observe(machine, name, checkout, out)


def local(name: str, out: Path) -> dict[str, object]:
    """The same change without an archive. Kast then reuses its own model of this workspace or of a sibling."""
    case = CASES[name]
    lab = Path(setting("LAB")) / "checkouts"
    result: dict[str, object] = {"case": name, "expected": dict(case.expected)}

    def judged(machine: Machine, checkout: Path) -> dict[str, object]:
        _ = machine.run("wait", "kast", "workspace", "wait", "--workspace", str(checkout), allow_failure=True)
        state, found, _seconds = rows(machine, checkout)
        verdict = "NOT_COMPLETE" if state != "COMPLETE" else "CORRECT" if found == dict(case.expected) else "WRONG"
        return {"verdict": verdict, "state": state, "found": found, "host": host_log(machine)}

    def opened(machine: Machine, checkout: Path) -> None:
        generate(machine, checkout)
        _ = machine.run("wait", "kast", "workspace", "wait", "--workspace", str(checkout))

    def stopped(machine: Machine, checkout: Path) -> None:
        opened(machine, checkout)
        _ = machine.run("stop", "kast", "stop", "--workspace", str(checkout), allow_failure=True)

    def edited(machine: Machine, checkout: Path) -> dict[str, object]:
        case.edit(checkout)
        if case.regenerate:
            generate(machine, checkout)
        return judged(machine, checkout)

    first, donor, second, fresh = (lab / f"local-{name}-{role}" for role in ("first", "donor", "second", "fresh"))
    for checkout, edit in ((first, unchanged), (donor, unchanged), (second, case.edit), (fresh, case.edit)):
        _ = fixture(checkout, edit)
    with Machine(f"local-{name}-running", out) as machine:
        opened(machine, first)
        result["before"] = rows(machine, first)[0]
        result["running"] = edited(machine, first)
    with Machine(f"local-{name}-sibling", out) as machine:
        stopped(machine, donor)
        generate(machine, second)
        result["sibling"] = judged(machine, second)
        result["stopped"] = edited(machine, donor)
    with Machine(f"local-{name}-control", out) as machine:
        generate(machine, fresh)
        result["control"] = judged(machine, fresh)
    return result


def observe(machine: Machine, name: str, checkout: Path, out: Path) -> dict[str, object]:
    case = CASES[name]
    if case.archive is not Archive.NONE:
        _ = machine.run("import", "kast", "index", "import", "--workspace", str(checkout), "--input", str(out / case.archive), "--json")
    if case.generate:
        generate(machine, checkout)
    waited = machine.run("wait", "kast", "workspace", "wait", "--workspace", str(checkout))
    state, found, asked = rows(machine, checkout)
    host = host_log(machine)
    # A complete answer without an expected row is the only unsafe result. A partial answer or a refusal is safe.
    verdict = "NOT_COMPLETE" if state != "COMPLETE" else "CORRECT" if found == dict(case.expected) else "WRONG"
    return {
        "case": name, "verdict": verdict, "waitSeconds": waited.seconds, "askSeconds": asked, "state": state, "found": found,
        "expected": dict(case.expected), "queued": queued(machine), "host": host,
        "importAsPredicted": (host.get("gradleImports", 0) > 0) == case.imports,
    }  # fmt: skip


# Each use of this function in commonMain is in a lambda of the standard library. Its receiver has a type only when Kotlin
# can read the standard library of commonMain, which the Kotlin plugin writes below .kotlin/ in the checkout.
COMMON = Question("appendCodePoint", "kotlinpoet/src/commonMain/kotlin/com/squareup/kotlinpoet/CodePoint.kt", 34)


def move(name: str, base: Path, out: Path) -> dict[str, object]:
    subject = SUBJECTS[name]
    questions = (subject.question, COMMON) if name == "kotlinpoet" else (subject.question,)
    lab = Path(setting("LAB"))
    checkouts = [check_out(subject, name, BASE, lab / "checkouts" / f"{name}-{role}") for role in ("donor", "moved", "index", "control")]
    donor, moved, indexed, control = checkouts
    with Machine(f"{name}-donor", out) as machine:
        _ = machine.run("prepare", "kast", "workspace", "prepare", "--workspace", str(donor), "--from", f"oci:{base}", "--json")
        _ = machine.run(
            "export", "kast", "index", "export", "--workspace", str(donor), "--output", str(out / Archive.MODEL), "--json", "--include-project"
        )
        _ = machine.run("wait", "kast", "workspace", "wait", "--workspace", str(donor))
        _ = machine.run("export-index", "kast", "index", "export", "--workspace", str(donor), "--output", str(out / Archive.INDEX), "--json")
        keep_gradle_files(machine, out)

    def observed(role: str, checkout: Path, archive: Archive) -> dict[str, object]:
        with Machine(f"{name}-{role}", out, (out / RESTORED,)) as machine:
            if archive is not Archive.NONE:
                _ = machine.run("import", "kast", "index", "import", "--workspace", str(checkout), "--input", str(out / archive), "--json")
            waited = machine.run("wait", "kast", "workspace", "wait", "--workspace", str(checkout))
            answers = {
                question.name: ask(machine, dataclasses.replace(subject, question=question), checkout) for question in questions
            }
            klibs = len(list((checkout / ".kotlin").rglob("*.klib")))
            return {
                "waitSeconds": waited.seconds, "answers": answers, "queued": queued(machine), "host": host_log(machine), "klibs": klibs,
            }  # fmt: skip

    return {
        "moved": observed("moved", moved, Archive.MODEL),
        "index": observed("index", indexed, Archive.INDEX),
        "control": observed("control", control, Archive.NONE),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    _ = parser.add_argument("command", choices=("produce", "trial", "local", "move"))
    _ = parser.add_argument("--case", choices=sorted(CASES))
    _ = parser.add_argument("--subject", choices=sorted(SUBJECTS))
    _ = parser.add_argument("--base", type=Path)
    _ = parser.add_argument("--out", type=Path, required=True)
    options = parser.parse_args()
    out = cast(Path, options.out).resolve()
    if options.command == "produce":
        produce(out)
        return 0
    if options.command == "move":
        if options.base is None or options.subject is None:
            parser.error("--base and --subject are required")
        found = move(cast(str, options.subject), cast(Path, options.base).resolve(), out)
        _ = (out / "move.json").write_text(json.dumps(found, indent=1))
        print(json.dumps(found))
        return 0
    if options.case is None:
        parser.error("--case is required")
    result = (local if options.command == "local" else trial)(cast(str, options.case), out)
    _ = (out / f"{options.command}-{options.case}.json").write_text(json.dumps(result, indent=1))
    print(json.dumps(result))
    return os.EX_OK


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except LabError as error:
        print(error, file=sys.stderr)
        raise SystemExit(1) from None
