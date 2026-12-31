#!/usr/bin/env python3
"""Bind affected source obligations to a collected consumer graph and exact source identity."""

from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import re
from dataclasses import asdict, dataclass
from enum import Enum
from pathlib import Path
from typing import TypeGuard

GRAPH = "config/ci/verification-graph.json"
MANIFEST = "config/kotlin-semantic-coverage/cases.tsv"
# These direct JVM consumers read the hosted protocol without a Gradle dependency on the IDE host.
HOST_CONSUMERS = frozenset({":query:protocol", ":cli"})
SOURCE_GUARDS = frozenset(
    {
        ":verifyKastArchitecture",
        ":verifyJsonContracts",
        ":verifyClosedFlow",
        ":verifyFileLengthBaseline",
        ":verifyConfigurationIngress",
        ":verifyVerificationGraph",
    }
)
SEMANTIC_TASKS = frozenset(
    {
        ":verifyKotlinSemanticInputs",
        ":verifyKotlinSemanticInventory",
        ":verifySelectedKotlinSemanticCoverage",
    }
)
SHARED_INPUTS: dict[str, frozenset[str]] = {}
# File consumers without a Gradle project-dependency edge. Match exact paths so
# neighboring inputs keep their existing owner closure.
FILE_CONSUMERS = {
    # Public-query generation reads this CLI owner for its protocol header projections.
    "kotlin/apps/control/src/main/resources/query-delivery.schema.json": frozenset({":coordinator"}),
    # HostedFailureEncodingFixtureTest compares IntelliJ encoder output with this CLI fixture.
    "kotlin/apps/control/src/test/resources/hosted-read-failure-encodings.json": frozenset({":workspace:intellij-read"}),
    # HostedEndpointEncodingFixtureTest reads the CLI's endpoint failure examples.
    "kotlin/apps/control/src/test/resources/hosted-endpoint-failure-encodings.json": frozenset({":runtime:hosted"}),
    # KotlinCallOwnershipTest and the relation dependency compiler read these exact fixtures.
    "kotlin/apps/control/src/test/resources/stabilization/Fixture.kt": frozenset({":relation:intellij"}),
    "kotlin/host/intellij/src/nativeTest/resources/semantic-effects/DependencyEffects.kt": frozenset({":relation:intellij"}),
}

# Root tasks do not appear as project consumers in Gradle's graph. The Go gate
# compares these generated fields with the installed frontend's constants.
_CONTROL_SHELL = "kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell"
_COORDINATOR = "kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/coordinator"
_CONTROL_WIRE = "kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/wire"
_DISTRIBUTION = "kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract"
ROOT_TASKS_BY_INPUT = {
    f"{_CONTROL_WIRE}/CommandRecord.kt": ":frontendTest",
    f"{_CONTROL_WIRE}/GoContracts.kt": ":frontendTest",
    f"{_CONTROL_WIRE}/GoContractEmitter.kt": ":frontendTest",
    f"{_DISTRIBUTION}/InstallationManifest.kt": ":frontendTest",
    f"{_DISTRIBUTION}/RuntimeContentTime.kt": ":frontendTest",
    f"{_CONTROL_SHELL}/PublicFrontendCatalog.kt": ":frontendTest",
    f"{_CONTROL_SHELL}/PublicShellExit.kt": ":frontendTest",
    f"{_COORDINATOR}/PublicInvocationProtocol.kt": ":frontendTest",
    f"{_COORDINATOR}/CoordinatorOperationalLimits.kt": ":frontendTest",
}

# Files that can change module dependencies or source roots: a superset of the authored inputs
# that `generateVerificationGraph` reads. The graph records topology only, never file digests,
# so an edit that keeps the topology needs no regeneration. A diff that touches one of these
# paths cannot use the recorded graph: the plan fails closed, and the scope keeps every check.
# The `:verifyVerificationGraph` source guard, which every plan runs, rejects a recorded graph
# that differs from the collected topology.
GRAPH_INPUT_FILES = frozenset(
    {GRAPH, "settings.gradle.kts", "settings.gradle", "gradle.properties", "mise.toml", "gradle/libs.versions.toml"}
)
GRAPH_INPUT_PREFIXES = ("build-logic/", "buildSrc/", "gradle/")
GRAPH_INPUT_SUFFIXES = (".gradle.kts", ".gradle")


def graph_input(path: str) -> bool:
    return path in GRAPH_INPUT_FILES or path.startswith(GRAPH_INPUT_PREFIXES) or path.endswith(GRAPH_INPUT_SUFFIXES)


class Failure(str, Enum):
    # Only `--check-generated` reports this: the Gradle report differs from the recorded topology.
    STALE_GRAPH = "STALE_GRAPH"
    # The diff edits a file that can change the topology, so the recorded graph cannot narrow the plan.
    GRAPH_INPUT_CHANGED = "GRAPH_INPUT_CHANGED"
    INVALID_GRAPH = "INVALID_GRAPH"
    UNKNOWN_OWNER = "UNKNOWN_OWNER"
    INVALID_MANIFEST = "INVALID_MANIFEST"
    IDENTITY_MISMATCH = "IDENTITY_MISMATCH"


@dataclass(frozen=True)
class ConsumerGraph:
    consumers: tuple[tuple[str, tuple[str, ...]], ...]
    source_roots: tuple[tuple[str, tuple[str, ...]], ...]
    digest: str


@dataclass(frozen=True)
class SemanticCase:
    case_id: str
    test_result_id: str
    family: str
    verification_owner: str


@dataclass(frozen=True)
class Plan:
    schemaVersion: int
    sourceRevision: str
    sourceTree: str
    baseRevision: str
    comparisonBasis: str
    event: str
    graphDigest: str
    manifestDigest: str
    changedPaths: tuple[str, ...]
    owners: tuple[str, ...]
    consumers: tuple[str, ...]
    tasks: tuple[str, ...]
    caseIds: tuple[str, ...]
    testResultIds: tuple[str, ...]
    classes: tuple[str, ...]


def digest(raw: bytes) -> str:
    return hashlib.sha256(raw).hexdigest()


def mapping(value: object) -> TypeGuard[dict[object, object]]:
    return isinstance(value, dict)


def sequence(value: object) -> TypeGuard[list[object]]:
    return isinstance(value, list)


def strings(value: object) -> tuple[str, ...] | None:
    if not sequence(value) or not all(isinstance(item, str) for item in value):
        return None
    return tuple(item for item in value if isinstance(item, str))


def unique_object(pairs: list[tuple[str, object]]) -> dict[str, object]:
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicate field")
    return result


def graph(root: Path, modules: frozenset[str]) -> ConsumerGraph | Failure:
    try:
        raw = (root / GRAPH).read_bytes()
        document: object = json.loads(raw, object_pairs_hook=unique_object)
        if not mapping(document) or set(document) != {"schemaVersion", "evidence", "consumers"}:
            return Failure.INVALID_GRAPH
        if type(document["schemaVersion"]) is not int or document["schemaVersion"] != 2:
            return Failure.INVALID_GRAPH
        if document["evidence"] != "DECLARED_PRODUCTION_TEST_FIXTURE_CONSUMERS":
            return Failure.INVALID_GRAPH
        raw_consumers = document["consumers"]
        if not sequence(raw_consumers):
            return Failure.INVALID_GRAPH
        consumers: list[tuple[str, tuple[str, ...]]] = []
        source_roots: list[tuple[str, tuple[str, ...]]] = []
        for row in raw_consumers:
            if not mapping(row) or set(row) != {"owner", "affected", "sourceRoots"}:
                return Failure.INVALID_GRAPH
            owner, affected = row["owner"], strings(row["affected"])
            if not isinstance(owner, str) or owner not in modules or affected is None:
                return Failure.INVALID_GRAPH
            if (
                owner not in affected
                or set(affected) - modules
                or tuple(sorted(set(affected))) != affected
            ):
                return Failure.INVALID_GRAPH
            consumers.append((owner, affected))
            roots = strings(row["sourceRoots"])
            if (
                roots is None
                or tuple(sorted(set(roots))) != roots
                or any(
                    not re.fullmatch(r"[A-Za-z0-9_./-]+", path)
                    or any(part in {"", ".", ".."} for part in path.split("/"))
                    for path in roots
                )
            ):
                return Failure.INVALID_GRAPH
            source_roots.append((owner, roots))
        if len(consumers) != len(modules) or frozenset(owner for owner, _ in consumers) != modules:
            return Failure.INVALID_GRAPH
        return ConsumerGraph(tuple(consumers), tuple(source_roots), digest(raw))
    except (OSError, ValueError, UnicodeDecodeError):
        return Failure.INVALID_GRAPH


def cases(root: Path, modules: frozenset[str]) -> tuple[tuple[SemanticCase, ...], str] | Failure:
    try:
        raw = (root / MANIFEST).read_bytes()
        reader = csv.DictReader(io.StringIO(raw.decode()), delimiter="\t")
        required = {"case_id", "test_result_id", "family", "verification_owner"}
        if not required.issubset(reader.fieldnames or ()):
            return Failure.INVALID_MANIFEST
        rows = tuple(
            SemanticCase(
                row["case_id"], row["test_result_id"], row["family"], row["verification_owner"]
            )
            for row in reader
        )
        if not rows or any(
            not row.case_id
            or not row.family
            or row.verification_owner not in modules
            or not re.fullmatch(r"[A-Za-z0-9_.]+#[^#]+", row.test_result_id)
            for row in rows
        ):
            return Failure.INVALID_MANIFEST
        if len({row.case_id for row in rows}) != len(rows) or len(
            {row.test_result_id for row in rows}
        ) != len(rows):
            return Failure.INVALID_MANIFEST
        return rows, digest(raw)
    except (OSError, ValueError, KeyError, TypeError):
        return Failure.INVALID_MANIFEST


def plan(
    root: Path,
    modules: frozenset[str],
    paths: tuple[str, ...],
    revision: str,
    tree: str,
    base: str,
    basis: str,
    event: str,
) -> Plan | Failure:
    if event not in {"pull_request", "push"} or any(
        not re.fullmatch(r"[0-9a-f]{40}", item) or item == "0" * 40
        for item in (revision, tree, base, basis)
    ):
        return Failure.IDENTITY_MISMATCH
    admitted = graph(root, modules)
    if isinstance(admitted, Failure):
        return admitted
    manifest = cases(root, modules)
    if isinstance(manifest, Failure):
        return manifest
    rows, manifest_digest = manifest
    if any(
        not re.fullmatch(r"[A-Za-z0-9_./-]+", path) or any(part in {"", ".", ".."} for part in path.split("/"))
        for path in paths
    ):
        return Failure.UNKNOWN_OWNER
    if any(graph_input(path) for path in paths):
        return Failure.GRAPH_INPUT_CHANGED
    owners: set[str] = set()
    for path in paths:
        owners.update(FILE_CONSUMERS.get(path, ()))
        shared = next(
            (value for prefix, value in SHARED_INPUTS.items() if path.startswith(prefix)), None
        )
        if shared is not None:
            owners.update(shared)
            continue
        matched = {
            owner
            for owner, roots in admitted.source_roots
            if any(path.startswith(source_root + "/") for source_root in roots)
        }
        if not matched:
            return Failure.UNKNOWN_OWNER
        owners.update(matched)
    if not owners:
        return Failure.UNKNOWN_OWNER
    closure = dict(admitted.consumers)
    affected = {consumer for owner in owners for consumer in closure[owner]}
    if ":runtime:hosted" in affected:
        affected.update(HOST_CONSUMERS)
    tasks = set(SOURCE_GUARDS) | {
        f"{owner}:{task}" for owner in affected for task in ("check", "scopedCheck")
    }
    tasks.update(ROOT_TASKS_BY_INPUT[path] for path in paths if path in ROOT_TASKS_BY_INPUT)
    # Each selectable family is an owner's whole fixture population, including its oracles and rejection controls.
    selected = tuple(row for row in rows if row.verification_owner in affected)
    if selected:
        tasks.update(SEMANTIC_TASKS)
    if any(path.startswith("experiments/natural-tasks/") for path in paths):
        tasks.update((":naturalTaskTest", ":answerTruthTest", ":siteMigrationTest"))
    if any(path.startswith("experiments/answer-truth/") for path in paths):
        tasks.update((":answerTruthTest", ":siteMigrationTest"))
    if any(path.startswith("experiments/site-migration/") for path in paths):
        tasks.add(":siteMigrationTest")
    if any(path.startswith("experiments/host-work/") for path in paths):
        tasks.update((":hostWorkTest", ":firstAnswerTest"))
    if any(path.startswith(("experiments/first-answer/", "fixtures/prepared-checkout/")) for path in paths):
        tasks.add(":firstAnswerTest")
    if any(path.startswith("experiments/mac-baseline/") for path in paths):
        tasks.add(":macBaselineTest")
    return Plan(
        1,
        revision,
        tree,
        base,
        basis,
        event,
        admitted.digest,
        manifest_digest,
        tuple(sorted(set(paths))),
        tuple(sorted(owners)),
        tuple(sorted(affected)),
        tuple(sorted(tasks)),
        tuple(sorted(row.case_id for row in selected)),
        tuple(sorted(row.test_result_id for row in selected)),
        tuple(sorted({row.test_result_id.split("#")[0] for row in selected})),
    )


def admit(document: object, expected: Plan) -> Plan | Failure:
    # Exact independently recomputed plans reject unknown fields, stale bases, omitted cases, and altered tasks.
    canonical: object = json.loads(json.dumps(asdict(expected)))
    return (
        expected
        if mapping(document)
        and type(document.get("schemaVersion")) is int
        and document == canonical
        else Failure.IDENTITY_MISMATCH
    )


# ship.py names this command when a check prints STALE_GRAPH.
REGENERATE = "mise run generated --write verification-graph"


def main(arguments: list[str] | None = None, root: Path = Path(__file__).resolve().parents[3]) -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    report = parser.add_mutually_exclusive_group(required=True)
    report.add_argument("--check-generated", type=Path, help="reject a graph that differs from this report")
    report.add_argument("--write-generated", type=Path, help="record this report as the graph")
    args = parser.parse_args(arguments)
    if args.write_generated is not None:
        (root / GRAPH).write_bytes(args.write_generated.read_bytes())
        print(f"verification-plan: recorded {GRAPH}")
        return
    if (root / GRAPH).read_bytes() != args.check_generated.read_bytes():
        raise SystemExit(f"verification-plan: {Failure.STALE_GRAPH.value}; run `{REGENERATE}`, review the diff, and commit")
    print("verification-plan: generated graph matches authored build inputs")


if __name__ == "__main__":
    main()
