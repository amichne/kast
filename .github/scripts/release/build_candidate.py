#!/usr/bin/env python3
"""Admit the product that one successful main CI run sealed, before publication."""
from __future__ import annotations

import argparse
from dataclasses import asdict, dataclass
from enum import Enum
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

SHA = re.compile(r"[0-9a-f]{40}\Z")
REPOSITORY = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+\Z")
WORKFLOW = ".github/workflows/ci.yml"
ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / ".github/scripts/ci"))
import validation_outcome as validation


class PublicationState(str, Enum):
    PUBLISH = "PUBLISH"
    DOCS_VALIDATED = "DOCS_VALIDATED"


class ObservationStage(str, Enum):
    SOURCE_TREE = "SOURCE_TREE"
    RUN_ARTIFACTS = "RUN_ARTIFACTS"
    RETAINED_DOWNLOAD = "RETAINED_DOWNLOAD"
    WORKFLOW_RUN = "WORKFLOW_RUN"


class ObservationOutcome(str, Enum):
    OBSERVED = "OBSERVED"
    HTTP_REJECTED = "HTTP_REJECTED"
    PROCESS_FAILED = "PROCESS_FAILED"
    TIMED_OUT = "TIMED_OUT"
    UNAVAILABLE = "UNAVAILABLE"
    INVALID_RESPONSE = "INVALID_RESPONSE"


@dataclass(frozen=True)
class ObservationEvidence:
    stage: ObservationStage
    outcome: ObservationOutcome
    attempt: int
    httpStatus: int | None


class Failure(str, Enum):
    SOURCE_NOT_QUALIFIED = "SOURCE_NOT_QUALIFIED"
    INVALID_IDENTITY = "INVALID_IDENTITY"
    INVALID_RECORD = "INVALID_RECORD"
    INCOMPLETE_OBSERVATION = "INCOMPLETE_OBSERVATION"
    PRODUCER_NOT_SUCCESSFUL = "PRODUCER_NOT_SUCCESSFUL"
    WRONG_PRODUCER = "WRONG_PRODUCER"
    SOURCE_TREE_MISMATCH = "SOURCE_TREE_MISMATCH"
    PAYLOAD_MISMATCH = "PAYLOAD_MISMATCH"
    DESTINATION_NOT_EMPTY = "DESTINATION_NOT_EMPTY"
    OBSERVATION_FAILED = "OBSERVATION_FAILED"
    DOWNLOAD_FAILED = "DOWNLOAD_FAILED"
    GATE_NOT_COMPLETE = "GATE_NOT_COMPLETE"
    SELECTION_MISMATCH = "SELECTION_MISMATCH"
    CHECKOUT_MISMATCH = "CHECKOUT_MISMATCH"


class Rejected(Exception):
    def __init__(self, failure: Failure):
        self.failure = failure
        super().__init__(failure.value)


def identity(repository: str, revision: str) -> None:
    if not REPOSITORY.fullmatch(repository) or not SHA.fullmatch(revision) or revision == "0" * 40:
        raise Rejected(Failure.INVALID_IDENTITY)


def positive(value) -> bool:
    return type(value) is int and value > 0


def execute(command: list[str], failure: Failure, **kwargs) -> subprocess.CompletedProcess:
    try:
        result = subprocess.run(command, check=False, timeout=180, **kwargs)
    except (OSError, subprocess.TimeoutExpired):
        raise Rejected(failure) from None
    if result.returncode:
        raise Rejected(failure)
    return result


def observe(endpoint: str, stage: ObservationStage):
    for attempt in range(1, 4):
        status = None
        retry = False
        try:
            result = subprocess.run(["gh", "api", "--include", endpoint], check=False, timeout=180,
                                    capture_output=True, text=True)
            headers, separator, payload = result.stdout.replace("\r\n", "\n").partition("\n\n")
            match = re.match(r"HTTP/\S+ ([1-5][0-9]{2})\b", headers)
            status = int(match[1]) if match else None
            if status is None or not separator:
                outcome = ObservationOutcome.PROCESS_FAILED if result.returncode else ObservationOutcome.INVALID_RESPONSE
            elif result.returncode or not 200 <= status < 300:
                outcome = ObservationOutcome.HTTP_REJECTED
                retry = status in {408, 429} or 500 <= status < 600
            else:
                try:
                    document = json.loads(payload)
                    outcome = ObservationOutcome.OBSERVED
                except ValueError:
                    outcome = ObservationOutcome.INVALID_RESPONSE
        except subprocess.TimeoutExpired:
            outcome = ObservationOutcome.TIMED_OUT
            retry = True
        except OSError:
            outcome = ObservationOutcome.UNAVAILABLE
        # Do not retain response bodies, headers, endpoints or process stderr.
        print(json.dumps(asdict(ObservationEvidence(stage, outcome, attempt, status))), file=sys.stderr, flush=True)
        if outcome is ObservationOutcome.OBSERVED:
            return document
        if outcome is ObservationOutcome.INVALID_RESPONSE:
            raise Rejected(Failure.INCOMPLETE_OBSERVATION)
        if not retry or attempt == 3:
            raise Rejected(Failure.OBSERVATION_FAILED)
        time.sleep(attempt)


def listing(document: dict, field: str) -> tuple[dict, ...]:
    if (not isinstance(document, dict) or type(document.get("total_count")) is not int
            or not isinstance(document.get(field), list)
            or document["total_count"] != len(document[field])
            or any(not isinstance(value, dict) for value in document[field])):
        raise Rejected(Failure.INCOMPLETE_OBSERVATION)
    return tuple(document[field])


def produced_artifact(artifacts: tuple[dict, ...], prefix: str, attempt: int) -> tuple[str, int]:
    """Select the artifact `prefix<n>` from the latest producing attempt no later than `attempt`.

    A rerun of failed jobs copies the jobs it does not execute again, outputs included, so
    their artifacts keep the attempt that produced them. A later execution supersedes an
    earlier one. Two live artifacts for the latest attempt are ambiguous and reject.
    """
    produced: dict[int, list[str]] = {}
    for artifact in artifacts:
        name = artifact.get("name")
        if artifact.get("expired") is not False or not isinstance(name, str) or not name.startswith(prefix):
            continue
        suffix = name.removeprefix(prefix)
        if suffix.isascii() and suffix.isdecimal() and suffix[0] != "0" and int(suffix) <= attempt:
            produced.setdefault(int(suffix), []).append(name)
    if not produced:
        raise Rejected(Failure.INVALID_RECORD)
    latest = max(produced)
    if len(produced[latest]) != 1:
        raise Rejected(Failure.INVALID_RECORD)
    return produced[latest][0], latest


def tree(repository: str, revision: str) -> str:
    document = observe(f"repos/{repository}/git/commits/{revision}", ObservationStage.SOURCE_TREE)
    value = document.get("tree", {}).get("sha") if isinstance(document, dict) else None
    if not isinstance(value, str) or not SHA.fullmatch(value) or document.get("sha") != revision:
        raise Rejected(Failure.INCOMPLETE_OBSERVATION)
    return value


def empty(bundle: Path) -> None:
    if bundle.is_symlink() or (bundle.exists() and (not bundle.is_dir() or any(bundle.iterdir()))):
        raise Rejected(Failure.DESTINATION_NOT_EMPTY)


def reusable_run(run: dict, repository: str, revision: str) -> bool:
    return (isinstance(run, dict) and isinstance(run.get("repository"), dict)
            and run["repository"].get("full_name") == repository and run.get("path") == WORKFLOW
            and run.get("head_sha") == revision and run.get("status") == "completed"
            and run.get("conclusion") == "success" and positive(run.get("id")) and positive(run.get("run_attempt")))


def admit_validation(repository: str, revision: str, run: dict[object, object], expected_tree: str):
    artifacts = listing(observe(f"repos/{repository}/actions/runs/{run['id']}/artifacts?per_page=100", ObservationStage.RUN_ARTIFACTS), "artifacts")
    name, produced = produced_artifact(artifacts, f"ci-validation-outcome-{revision}-", run["run_attempt"])
    with tempfile.TemporaryDirectory(prefix="kast-validation-") as temporary:
        destination = Path(temporary)
        execute(["gh", "run", "download", str(run["id"]), "--repo", repository, "--name", name,
                 "--dir", str(destination)], Failure.DOWNLOAD_FAILED)
        if {path.name for path in destination.iterdir()} != {"validation.json"}:
            raise Rejected(Failure.INVALID_RECORD)
        outcome = validation.read(destination / "validation.json")
    if isinstance(outcome, validation.Failure):
        raise Rejected(Failure(outcome.value))
    if outcome.runAttempt != produced:
        raise Rejected(Failure.WRONG_PRODUCER)
    admitted = validation.admit(outcome, run, repository, revision, expected_tree)
    if isinstance(admitted, validation.Failure):
        raise Rejected(Failure(admitted.value))
    if isinstance(admitted, validation.DocumentationValidated) and any(
        artifact.get("expired") is False and str(artifact.get("name", "")).startswith("ci-product-candidate-")
        for artifact in artifacts
    ):
        raise Rejected(Failure.INVALID_RECORD)
    return admitted


def output(path: str | None, **values: str) -> None:
    if path:
        with Path(path).open("a") as destination:
            for name, value in values.items():
                destination.write(f"{name}={value}\n")


def promote_product(repository: str, revision: str, run_id: int, run_attempt: int, bundle: Path, github_output: str | None) -> None:
    import product_candidate

    identity(repository, revision)
    empty(bundle)
    if not positive(run_id) or not positive(run_attempt):
        raise Rejected(Failure.INVALID_IDENTITY)
    run = observe(f"repos/{repository}/actions/runs/{run_id}/attempts/{run_attempt}", ObservationStage.WORKFLOW_RUN)
    if (not reusable_run(run, repository, revision) or run.get("head_branch") != "main"
            or run.get("event") not in validation.MAIN_PUBLICATION_EVENTS
            or run.get("run_attempt") != run_attempt):
        raise Rejected(Failure.PRODUCER_NOT_SUCCESSFUL)
    expected_tree = tree(repository, revision)
    outcome = admit_validation(repository, revision, run, expected_tree)
    if isinstance(outcome, validation.DocumentationValidated):
        output(github_output, publication=PublicationState.DOCS_VALIDATED.value)
        return
    if not isinstance(outcome, validation.ProductValidated):
        raise Rejected(Failure.SOURCE_NOT_QUALIFIED)
    artifacts = listing(observe(f"repos/{repository}/actions/runs/{run_id}/artifacts?per_page=100",
                                ObservationStage.RUN_ARTIFACTS), "artifacts")
    # The join names the candidate after its sealed record's attempt, which a partial rerun keeps.
    name, sealed = produced_artifact(artifacts, f"ci-product-candidate-{revision}-", run["run_attempt"])
    bundle.mkdir(parents=True, exist_ok=True)
    execute(["gh", "run", "download", str(run_id), "--repo", repository, "--name", name,
             "--dir", str(bundle)], Failure.DOWNLOAD_FAILED)
    try:
        record = product_candidate.admit(bundle)
    except product_candidate.candidate.Rejected as rejection:
        raise Rejected(Failure(rejection.failure.value)) from None
    if isinstance(record, product_candidate.candidate.Failure):
        raise Rejected(Failure(record.value))
    if (record.sourceRevision != revision or record.sourceTree != expected_tree
            or record.producer.runId != run_id or record.producer.runAttempt != sealed):
        raise Rejected(Failure.WRONG_PRODUCER)
    output(github_output, publication=PublicationState.PUBLISH.value,
           version=record.version, source_revision=record.sourceRevision)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("promote-product",))
    parser.add_argument("--repository", required=True)
    parser.add_argument("--revision", required=True)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--run-id", type=int, required=True)
    parser.add_argument("--run-attempt", type=int, required=True)
    parser.add_argument("--github-output")
    args = parser.parse_args()
    try:
        promote_product(args.repository, args.revision, args.run_id, args.run_attempt, args.bundle, args.github_output)
    except Rejected as rejection:
        raise SystemExit(f"build-candidate: {rejection.failure.value}") from None
    except (OSError, KeyError, TypeError, ValueError, AttributeError):
        raise SystemExit(f"build-candidate: {Failure.INVALID_RECORD.value}") from None


if __name__ == "__main__":
    main()
