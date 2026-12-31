#!/usr/bin/env python3
"""Run the complete source gate with stable resources and no candidate authority."""

from __future__ import annotations

import argparse
import csv
import json
import os
import re
import subprocess
import time
from dataclasses import asdict, dataclass
from enum import Enum
from pathlib import Path
from typing import TypedDict

import gradle_graph
import verification_plan
from validation_scope import PRODUCT_MODULES, ROOT, select

VERSION = "0.0.0"
COMMAND = (
    "./gradlew",
    # A standard Linux runner has 4 vCPUs and 16 GB; the native fixture shards need a worker each.
    "--max-workers=4",
    "-Dorg.gradle.jvmargs=-Xmx6g",
    f"-Pversion={VERSION}",
    f"-PcontrolVersion={VERSION}",
    f"-PhostedPluginVersion={VERSION}",
    "sourceValidationGate",
    "--console=plain",
    # Optional HTML profiling can fail after successful tasks; it is not gate evidence.
    "--info",
    # Client cancellation must not leave a reusable daemon writing to this checkout.
    "--no-daemon",
    # The hosted source graph can stall in Gradle's parallel project configuration.
    "-Dorg.gradle.isolated-projects.diagnostics=true",
)
SOURCE_REQUIRED = frozenset(
    {
        ":sourceValidationGate",
        ":check",
        ":build-logic:check",
        ":verifyKastArchitecture",
        ":verifyJsonContracts",
        ":verifyClosedFlow",
        ":verifyFileLengthBaseline",
        ":verifyVerificationGraph",
        ":verifyConfigurationIngress",
        ":naturalTaskTest",
        ":answerTruthTest",
        ":siteMigrationTest",
        ":hostWorkTest",
        ":firstAnswerTest",
        ":macBaselineTest",
        ":managedInstallationTest",
        ":developerPublicationTest",
        ":verifyDocumentationGlossary",
        ":verifyDocumentationMarkdown",
        ":documentationToolingTest",
        ":verifyKotlinSemanticInputs",
        ":verifyKotlinSemanticCoverage",
        ":verifyKotlinSemanticInventory",
        ":relation:intellij:semanticCoverageFixtureTest",
        ":runtime:hosted:semanticCoverageFixtureTest",
        ":symbol:intellij:semanticCoverageFixtureTest",
        ":relation:intellij:dependencyFixtureTest",
        ":runtime:hosted:dependencyFixtureTest",
        ":relation:intellij:nativeFixtureShard1",
        ":relation:intellij:nativeFixtureShard2",
        ":relation:intellij:nativeFixtureShard3",
        ":runtime:hosted:nativeFixtureShard1",
        ":runtime:hosted:nativeFixtureShard2",
        ":symbol:intellij:nativeFixtureTest",
        ":cli:udsTest",
        ":coordinator:verifyPublicQueryGeneration",
        ":productGateVersionTest",
        ":installerFixtureTest",
        ":localInstallationTest",
        ":testCheckoutInstaller",
        ":installerEntrypointTest",
    }
) | frozenset(
    f"{module}:{task}"
    for module in PRODUCT_MODULES
    for task in ("scopedCheck", "check", "test")
)
# The native fixture suites are CPU-bound and run for minutes each. CI runs every one of them on its
# own runner (`--native-fixture`) while the source job runs the rest (`--defer-native-fixtures`).
NATIVE_FIXTURE_TASKS = (
    ":relation:intellij:nativeFixtureShard1",
    ":relation:intellij:nativeFixtureShard2",
    ":relation:intellij:nativeFixtureShard3",
    ":runtime:hosted:nativeFixtureShard1",
    ":runtime:hosted:nativeFixtureShard2",
    ":symbol:intellij:nativeFixtureTest",
)
FORBIDDEN = frozenset(
    {
        "stageKastControlProduct",
        "installedProductTest",
        "assembleRelease",
        "assembleKastControlDist",
        "verifyReleaseRuntimeAdmission",
        "hostedPlugin",
        "generateHostReleaseRecord",
    }
)


class Outcome(str, Enum):
    SOURCE_VALIDATED = "SOURCE_VALIDATED"
    GRAPH_REJECTED = "GRAPH_REJECTED"
    GRAPH_TIMED_OUT = "GRAPH_TIMED_OUT"
    GRAPH_CANCELLED = "GRAPH_CANCELLED"
    PROCESS_FAILED = "PROCESS_FAILED"
    SOURCE_CHANGED = "SOURCE_CHANGED"
    NOT_REQUIRED = "NOT_REQUIRED"


@dataclass(frozen=True)
class Graph:
    tasks: tuple[str, ...]
    missing: tuple[str, ...]
    forbidden: tuple[str, ...]

    @property
    def accepted(self) -> bool:
        return bool(self.tasks) and not self.missing and not self.forbidden


@dataclass(frozen=True)
class Evidence:
    schemaVersion: int
    outcome: Outcome
    sourceRevision: str
    sourceTree: str
    validationVersion: str
    elapsedMilliseconds: int
    exitCode: int
    graph: Graph
    compilerInvocations: int
    selection: verification_plan.Plan | None
    skippedTasks: tuple[str, ...]
    deferredTasks: tuple[str, ...]


def skipped_semantic_tasks(root: Path) -> tuple[str, ...]:
    value = os.environ.get("KAST_SEMANTIC_FIXTURES", "false")
    if value == "true":
        return ()
    if value != "false":
        raise ValueError("KAST_SEMANTIC_FIXTURES must be true or false")
    tasks = tuple((root / "config/ci/semantic-fixture-tasks.txt").read_text().splitlines())
    if (
        not tasks
        or len(set(tasks)) != len(tasks)
        or not all(re.fullmatch(r":[A-Za-z][A-Za-z0-9:]*", task) for task in tasks)
    ):
        raise ValueError("Invalid semantic fixture task inventory")
    return tasks


def inspect_graph(
    output: str, required: frozenset[str] = SOURCE_REQUIRED, skipped: tuple[str, ...] = ()
) -> Graph:
    tasks = frozenset(re.findall(r"^(:\S+) SKIPPED$", output, re.MULTILINE))
    forbidden = tuple(sorted(task for task in tasks if forbidden_task(task) or task in skipped))
    return Graph(tuple(sorted(tasks)), tuple(sorted(required - tasks)), forbidden)


def obligations(plan: verification_plan.Plan) -> frozenset[str]:
    owners = tuple(owner + ":" for owner in plan.consumers)
    required = set(plan.tasks) | {task for task in SOURCE_REQUIRED if task.startswith(owners)}
    return frozenset(required)


def selected_command(
    root: Path, destination: Path, plan: verification_plan.Plan
) -> tuple[str, ...]:
    properties: tuple[str, ...] = ()
    if plan.caseIds:
        manifest = root / verification_plan.MANIFEST
        if verification_plan.digest(manifest.read_bytes()) != plan.manifestDigest:
            raise ValueError(verification_plan.Failure.IDENTITY_MISMATCH.value)
        with manifest.open() as source:
            reader = csv.DictReader(source, delimiter="\t")
            fields = reader.fieldnames
            rows = [row for row in reader if row["case_id"] in plan.caseIds]
        if (
            fields is None
            or tuple(sorted(row["case_id"] for row in rows)) != plan.caseIds
            or tuple(sorted(row["test_result_id"] for row in rows)) != plan.testResultIds
        ):
            raise ValueError(verification_plan.Failure.INVALID_MANIFEST.value)
        selected = destination / "selected-cases.tsv"
        with selected.open("w") as output:
            writer = csv.DictWriter(output, fields, delimiter="\t", lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)
        owners = sorted({row["verification_owner"] for row in rows})
        properties = (
            f"-PkastSemanticSelection={selected.resolve()}",
            f"-PkastSemanticOwners={','.join(owners)}",
        )
    return (*COMMAND[:6], *properties, *plan.tasks, *COMMAND[7:])


def forbidden_task(task: str) -> bool:
    name = task.rsplit(":", 1)[-1]
    return name in FORBIDDEN


def source_identity(root: Path) -> tuple[str, str]:
    revision, tree = subprocess.check_output(
        ["git", "rev-parse", "HEAD", "HEAD^{tree}"], cwd=root, text=True
    ).splitlines()
    subprocess.run(
        [
            "bash",
            ".github/scripts/release/admit-source.sh",
            "--repository-root",
            str(root),
            "--expected-source-revision",
            revision,
        ],
        cwd=root,
        check=True,
        stdout=subprocess.DEVNULL,
    )
    return revision, tree


def run(
    root: Path,
    destination: Path,
    plan: verification_plan.Plan | None = None,
    gradle_arguments: tuple[str, ...] = (),
    *,
    graph_budget: gradle_graph.Budget = gradle_graph.DEFAULT_BUDGET,
    deferred: tuple[str, ...] = (),
    target: str | None = None,
) -> Evidence:
    """Run the source gate, or with `target` one native fixture suite of it.

    `deferred` suites leave this invocation and its required graph; another invocation runs them.
    A `target` outside the selected obligations records NOT_REQUIRED and starts no Gradle process.
    """
    if target is not None and (deferred or target not in NATIVE_FIXTURE_TASKS):
        raise ValueError("A native fixture target must be one undeferred native fixture task")
    if any(task not in NATIVE_FIXTURE_TASKS for task in deferred):
        raise ValueError("Only native fixture tasks may be deferred")
    started = time.monotonic()
    revision, tree = source_identity(root)
    if plan is not None and (plan.sourceRevision, plan.sourceTree) != (revision, tree):
        raise ValueError(verification_plan.Failure.IDENTITY_MISMATCH.value)
    destination.mkdir(parents=True, exist_ok=True)
    skipped = skipped_semantic_tasks(root)
    required = (SOURCE_REQUIRED if plan is None else obligations(plan)) - frozenset(skipped)
    if target is None:
        command = (
            *(COMMAND if plan is None else selected_command(root, destination, plan)),
            *gradle_arguments,
            *(argument for task in deferred for argument in ("-x", task)),
        )
        required -= frozenset(deferred)
    else:
        command = (*COMMAND[:6], target, *COMMAND[7:], *gradle_arguments)
        if target not in required:
            for log_name in (*gradle_graph.REPORTS, "gradle.log", "source-execution.json"):
                (destination / log_name).unlink(missing_ok=True)
            return _record(destination, Evidence(
                3, Outcome.NOT_REQUIRED, revision, tree, VERSION,
                round((time.monotonic() - started) * 1000), 0, Graph((), (), ()), 0, plan, skipped, (),
            ))
        required = frozenset({target})
    for log_name in (*gradle_graph.REPORTS, "gradle.log", "source-execution.json"):
        (destination / log_name).unlink(missing_ok=True)
    invocations = 0
    graph_log = destination / "task-graph.log"
    planned = gradle_graph.run((*command, "--dry-run"), root, destination, graph_budget)
    graph = inspect_graph(graph_log.read_text(errors="replace"), required, skipped)
    code = planned.exitCode
    match planned.outcome:
        case gradle_graph.Outcome.TIMED_OUT:
            outcome = Outcome.GRAPH_TIMED_OUT
        case gradle_graph.Outcome.CANCELLED:
            outcome = Outcome.GRAPH_CANCELLED
        case gradle_graph.Outcome.START_FAILED:
            outcome = Outcome.PROCESS_FAILED
        case gradle_graph.Outcome.SUCCEEDED | gradle_graph.Outcome.PROCESS_FAILED:
            outcome = Outcome.GRAPH_REJECTED
    if code == 0 and graph.accepted:
        with (destination / "gradle.log").open("w") as log:
            process = subprocess.Popen(
                command, cwd=root, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT
            )
            if process.stdout is None:
                raise RuntimeError("Source process has no output pipe")
            for line in process.stdout:
                log.write(line)
                print(line, end="", flush=True)
                invocations += int(line.startswith("Dependency fixture compiler invocation:"))
            code = process.wait()
        outcome = Outcome.SOURCE_VALIDATED if code == 0 else Outcome.PROCESS_FAILED
        try:
            if source_identity(root) != (revision, tree):
                outcome, code = Outcome.SOURCE_CHANGED, 1
        except (OSError, subprocess.CalledProcessError, ValueError):
            outcome, code = Outcome.SOURCE_CHANGED, 1
    else:
        code = code or 1
    evidence = Evidence(
        3,
        outcome,
        revision,
        tree,
        VERSION,
        round((time.monotonic() - started) * 1000),
        code,
        graph,
        invocations,
        plan,
        skipped,
        deferred,
    )
    return _record(destination, evidence)


def _record(destination: Path, evidence: Evidence) -> Evidence:
    (destination / "source-execution.json").write_text(
        json.dumps(asdict(evidence), indent=2) + "\n"
    )
    return evidence


class NativeSelection(TypedDict, total=False):
    deferred: tuple[str, ...]
    target: str


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report-directory", type=Path, default=ROOT / "build/reports/ci/source")
    parser.add_argument(
        "--graph-timeout-seconds",
        type=int,
        default=gradle_graph.DEFAULT_BUDGET.seconds,
        help="graph/configuration deadline, 1..3600 seconds (default: %(default)s)",
    )
    parser.add_argument("--affected", action="store_true")
    native = parser.add_mutually_exclusive_group()
    native.add_argument(
        "--defer-native-fixtures",
        action="store_true",
        help="leave the native fixture suites to separate --native-fixture invocations",
    )
    native.add_argument("--native-fixture", choices=NATIVE_FIXTURE_TASKS, help="run only this native fixture suite")
    parser.add_argument("--base", default="")
    parser.add_argument(
        "--event",
        choices=("pull_request", "push", "merge_group", "workflow_dispatch"),
        default="pull_request",
    )
    args = parser.parse_args()
    try:
        graph_budget = gradle_graph.Budget(args.graph_timeout_seconds)
        plan = None
        if args.affected:
            revision, _ = source_identity(ROOT)
            selection = select(args.event, args.base, revision, affected=True)
            plan = selection.plan
            supplied = os.environ.get("CI_VERIFICATION_PLAN")
            if supplied:
                document: object = json.loads(
                    supplied, object_pairs_hook=verification_plan.unique_object
                )
                if plan is None or isinstance(
                    verification_plan.admit(document, plan), verification_plan.Failure
                ):
                    raise ValueError(verification_plan.Failure.IDENTITY_MISMATCH.value)
        selection_arguments: NativeSelection = {}
        if args.defer_native_fixtures:
            selection_arguments["deferred"] = NATIVE_FIXTURE_TASKS
        if args.native_fixture:
            selection_arguments["target"] = args.native_fixture
        evidence = run(ROOT, args.report_directory, plan, graph_budget=graph_budget, **selection_arguments)
    except (OSError, subprocess.CalledProcessError, ValueError, KeyError) as failure:
        raise SystemExit(f"source-validation: {failure}") from None
    print(f"source-validation: {evidence.outcome.value}", flush=True)
    raise SystemExit(evidence.exitCode)


if __name__ == "__main__":
    main()
