#!/usr/bin/env python3
"""Candidate admission binds a sealed product to one successful main run."""
from contextlib import redirect_stderr
from dataclasses import asdict, dataclass, replace
import io
import json
from pathlib import Path
import subprocess
import tempfile
import sys
import unittest
from unittest.mock import patch

import build_candidate as candidate
from validation_outcome import DocumentationValidated, Outcome, ProductValidated, SourceValidated, ValidationRecord
from validation_scope import Scope

REPOSITORY = "amichne/kast"
BUILD = "a" * 40
MERGED = "b" * 40
TREE = "c" * 40


@dataclass(frozen=True)
class Repository:
    full_name: str = REPOSITORY


@dataclass(frozen=True)
class Run:
    id: int = 123
    run_number: int = 123
    run_attempt: int = 1
    path: str = candidate.WORKFLOW
    event: str = "pull_request"
    head_sha: str = BUILD
    head_branch: str = "feature"
    status: str = "completed"
    conclusion: str = "success"
    repository: Repository = Repository()


@dataclass(frozen=True)
class Artifact:
    name: str
    expired: bool = False


def validation_record(scope, outcome=Outcome.DOCS_VALIDATED):
    return ValidationRecord(1, outcome, scope, REPOSITORY, MERGED, TREE, BUILD, 456, 123, 1, "push")


class ListingTest(unittest.TestCase):
    def test_incomplete_api_listing_is_never_missing_success(self):
        for document in ({}, {"total_count": True, "workflow_runs": []},
                         {"total_count": 1, "workflow_runs": []}):
            with self.subTest(document=document), self.assertRaises(candidate.Rejected):
                candidate.listing(document, "workflow_runs")


class ProducedArtifactTest(unittest.TestCase):
    """A rerun of failed jobs keeps artifacts named by the attempt that produced them."""

    PREFIX = f"ci-product-candidate-{BUILD}-"

    @staticmethod
    def live(*names: str, expired: tuple[str, ...] = ()) -> tuple[dict, ...]:
        return (*({"name": name, "expired": False} for name in names),
                *({"name": name, "expired": True} for name in expired))

    def test_an_artifact_kept_from_an_earlier_attempt_is_selected(self):
        artifacts = self.live(self.PREFIX + "1", f"ci-validation-outcome-{BUILD}-2")
        self.assertEqual((self.PREFIX + "1", 1), candidate.produced_artifact(artifacts, self.PREFIX, 2))

    def test_the_latest_producing_attempt_supersedes_an_earlier_one(self):
        artifacts = self.live(self.PREFIX + "1", self.PREFIX + "2")
        self.assertEqual((self.PREFIX + "2", 2), candidate.produced_artifact(artifacts, self.PREFIX, 3))

    def test_an_artifact_from_after_the_observed_attempt_is_not_evidence_for_it(self):
        artifacts = self.live(self.PREFIX + "1", self.PREFIX + "3")
        self.assertEqual((self.PREFIX + "1", 1), candidate.produced_artifact(artifacts, self.PREFIX, 2))

    def test_missing_expired_malformed_or_ambiguous_artifacts_reject(self):
        for artifacts in (
            (),
            self.live(expired=(self.PREFIX + "1",)),
            self.live(self.PREFIX + "01", self.PREFIX + "x", self.PREFIX, self.PREFIX + "1-extra"),
            self.live(self.PREFIX + "3"),
            self.live(self.PREFIX + "2", self.PREFIX + "2"),
            ({"name": self.PREFIX + "1"},),
        ):
            with self.subTest(artifacts=artifacts), self.assertRaises(candidate.Rejected) as rejection:
                candidate.produced_artifact(artifacts, self.PREFIX, 2)
            self.assertEqual(candidate.Failure.INVALID_RECORD, rejection.exception.failure)


class ProductPromotionTest(unittest.TestCase):
    """Only a product outcome of a successful main run reaches the candidate download."""

    MAIN = replace(Run(), id=456, event="push", head_sha=MERGED, head_branch="main")

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.bundle = Path(self.temporary.name) / "candidate"
        self.output = Path(self.temporary.name) / "github-output"

    def promote(self):
        candidate.promote_product(REPOSITORY, MERGED, 456, 1, self.bundle, str(self.output))

    def rejects_before_download(self, failure, run, outcome):
        with patch.object(candidate, "observe", return_value=asdict(run)), \
                patch.object(candidate, "tree", return_value=TREE), \
                patch.object(candidate, "admit_validation", return_value=outcome), \
                patch.object(candidate, "execute") as execute, \
                self.assertRaises(candidate.Rejected) as rejected:
            self.promote()
        self.assertEqual(failure, rejected.exception.failure)
        execute.assert_not_called()
        self.assertFalse(self.bundle.exists())
        self.assertFalse(self.output.exists())

    def test_docs_result_emits_only_explicit_no_publication(self):
        arguments = ["build_candidate.py", "promote-product", "--repository", REPOSITORY, "--revision", MERGED,
                     "--run-id", "456", "--run-attempt", "1", "--bundle", str(self.bundle),
                     "--github-output", str(self.output)]
        with patch.object(sys, "argv", arguments), \
                patch.object(candidate, "observe", return_value=asdict(self.MAIN)), \
                patch.object(candidate, "tree", return_value=TREE), \
                patch.object(candidate, "admit_validation",
                             return_value=DocumentationValidated(validation_record(Scope.DOCUMENTATION))), \
                patch.object(candidate, "execute") as execute:
            candidate.main()
        execute.assert_not_called()
        self.assertEqual("publication=DOCS_VALIDATED\n", self.output.read_text())
        self.assertFalse(self.bundle.exists())

    def test_source_validation_rejects_before_candidate_download(self):
        for scope in (Scope.SOURCE, Scope.SOURCE_FULL):
            with self.subTest(scope=scope):
                self.rejects_before_download(
                    candidate.Failure.SOURCE_NOT_QUALIFIED, self.MAIN,
                    SourceValidated(validation_record(scope, Outcome.SOURCE_VALIDATED)))

    def test_every_unproven_producer_rejects_before_candidate_download(self):
        product = ProductValidated(validation_record(Scope.FULL, Outcome.PRODUCT_VALIDATED))
        for run in (replace(self.MAIN, conclusion="failure"), replace(self.MAIN, conclusion="cancelled"),
                    replace(self.MAIN, status="in_progress"), replace(self.MAIN, run_attempt=2),
                    replace(self.MAIN, head_branch="feature"), replace(self.MAIN, event="pull_request"),
                    replace(self.MAIN, head_sha=BUILD), replace(self.MAIN, repository=Repository("foreign/kast")),
                    replace(self.MAIN, path=".github/workflows/foreign.yml")):
            with self.subTest(run=run):
                self.rejects_before_download(candidate.Failure.PRODUCER_NOT_SUCCESSFUL, run, product)

    def test_product_result_without_one_sealed_candidate_rejects(self):
        product = ProductValidated(validation_record(Scope.FULL, Outcome.PRODUCT_VALIDATED))
        for artifacts in ((), (Artifact(f"ci-product-candidate-{BUILD}-1"),),
                          (Artifact(f"ci-product-candidate-{MERGED}-1", expired=True),)):
            listing = {"total_count": len(artifacts), "artifacts": [asdict(item) for item in artifacts]}
            with self.subTest(artifacts=artifacts), \
                    patch.object(candidate, "observe", side_effect=[asdict(self.MAIN), listing]), \
                    patch.object(candidate, "tree", return_value=TREE), \
                    patch.object(candidate, "admit_validation", return_value=product), \
                    patch.object(candidate, "execute") as execute, \
                    self.assertRaises(candidate.Rejected) as rejected:
                self.promote()
            self.assertEqual(candidate.Failure.INVALID_RECORD, rejected.exception.failure)
            execute.assert_not_called()

    def test_occupied_destination_rejects_before_external_observation(self):
        self.bundle.mkdir()
        (self.bundle / "build-record.json").write_text("{}")
        with patch.object(candidate, "observe") as observe, self.assertRaises(candidate.Rejected) as rejected:
            self.promote()
        self.assertEqual(candidate.Failure.DESTINATION_NOT_EMPTY, rejected.exception.failure)
        observe.assert_not_called()


class EffectBoundaryTest(unittest.TestCase):
    def test_retained_outcome_is_bound_to_exact_main_artifact_and_attempt(self):
        main = asdict(replace(Run(), id=456, event="push", head_sha=MERGED, head_branch="main"))
        expected_name = f"ci-validation-outcome-{MERGED}-1"
        def download(command, *arguments, **keywords):
            self.assertEqual(["gh", "run", "download", "456", "--repo", REPOSITORY,
                              "--name", expected_name, "--dir"], command[:-1])
            (Path(command[-1]) / "validation.json").write_text(json.dumps(asdict(validation_record(Scope.DOCUMENTATION))))
        with patch.object(candidate, "observe", return_value={"total_count": 1, "artifacts": [
                {"name": expected_name, "expired": False}]}), patch.object(candidate, "execute", side_effect=download):
            self.assertEqual(DocumentationValidated(validation_record(Scope.DOCUMENTATION)),
                             candidate.admit_validation(REPOSITORY, MERGED, main, TREE))

    def test_missing_wrong_attempt_expired_duplicate_and_docs_with_candidate_reject(self):
        main = asdict(replace(Run(), id=456, event="push", head_sha=MERGED, head_branch="main"))
        artifact = {"name": f"ci-validation-outcome-{MERGED}-1", "expired": False}
        cases = ([], [artifact | {"name": f"ci-validation-outcome-{MERGED}-2"}],
                 [artifact | {"expired": True}], [artifact, artifact],
                 [artifact, {"name": f"ci-product-candidate-{MERGED}-1", "expired": False}])
        for artifacts in cases:
            with self.subTest(artifacts=artifacts), patch.object(candidate, "observe", return_value={
                    "total_count": len(artifacts), "artifacts": artifacts}), \
                    patch.object(candidate, "execute") as execute, \
                    patch.object(candidate.validation, "read", return_value=validation_record(Scope.DOCUMENTATION)), \
                    patch.object(candidate.Path, "iterdir", return_value=iter([Path("validation.json")])), \
                    self.assertRaises(candidate.Rejected):
                candidate.admit_validation(REPOSITORY, MERGED, main, TREE)
            if len(artifacts) != 2 or artifacts[0] == artifacts[1]:
                execute.assert_not_called()

    def test_transient_api_failure_retries_and_retains_bounded_stage_evidence(self):
        responses = [subprocess.CompletedProcess([], 1, "HTTP/2.0 503 Service Unavailable\r\n\r\nsecret body", "secret error"),
                     subprocess.CompletedProcess([], 0, "HTTP/2.0 200 OK\r\n\r\n" + json.dumps(asdict(Run())), "")]
        evidence = io.StringIO()
        with patch.object(candidate.subprocess, "run", side_effect=responses) as execute, \
                patch.object(candidate.time, "sleep"), redirect_stderr(evidence):
            self.assertEqual(asdict(Run()), candidate.observe("repos/amichne/kast/actions/runs/123",
                                                            candidate.ObservationStage.WORKFLOW_RUN))
        self.assertEqual(len(responses), execute.call_count)
        self.assertEqual([
            {"stage": "WORKFLOW_RUN", "outcome": "HTTP_REJECTED", "attempt": 1, "httpStatus": 503},
            {"stage": "WORKFLOW_RUN", "outcome": "OBSERVED", "attempt": 2, "httpStatus": 200},
        ], [json.loads(line) for line in evidence.getvalue().splitlines()])

    def test_api_rejection_never_becomes_an_observation(self):
        for status, attempts in ((403, 1), (404, 1), (429, 3), (502, 3)):
            responses = [subprocess.CompletedProcess([], 1, f"HTTP/2.0 {status} Rejected\n\nsecret", "secret")] * attempts
            evidence = io.StringIO()
            with self.subTest(status=status), \
                    patch.object(candidate.subprocess, "run", side_effect=responses) as execute, \
                    patch.object(candidate.time, "sleep"), redirect_stderr(evidence), \
                    self.assertRaises(candidate.Rejected) as rejection:
                candidate.observe("repos/amichne/kast/actions/runs/123", candidate.ObservationStage.WORKFLOW_RUN)
            self.assertEqual(candidate.Failure.OBSERVATION_FAILED, rejection.exception.failure)
            self.assertEqual(attempts, execute.call_count)
            self.assertEqual([
                {"stage": "WORKFLOW_RUN", "outcome": "HTTP_REJECTED", "attempt": attempt, "httpStatus": status}
                for attempt in range(1, attempts + 1)
            ], [json.loads(line) for line in evidence.getvalue().splitlines()])

    def test_timeout_recovers_but_unavailable_process_and_invalid_response_reject(self):
        success = subprocess.CompletedProcess([], 0, "HTTP/2.0 200 OK\n\n" + json.dumps(asdict(Run())), "")
        evidence = io.StringIO()
        with patch.object(candidate.subprocess, "run", side_effect=[subprocess.TimeoutExpired("gh", 180), success]) as execute, \
                patch.object(candidate.time, "sleep"), redirect_stderr(evidence):
            self.assertEqual(asdict(Run()), candidate.observe("unused", candidate.ObservationStage.WORKFLOW_RUN))
        self.assertEqual(2, execute.call_count)
        self.assertEqual("TIMED_OUT", json.loads(evidence.getvalue().splitlines()[0])["outcome"])
        for response, failure, outcome in (
                (OSError("secret"), candidate.Failure.OBSERVATION_FAILED, "UNAVAILABLE"),
                (subprocess.CompletedProcess([], 1, "", "secret"),
                 candidate.Failure.OBSERVATION_FAILED, "PROCESS_FAILED"),
                (subprocess.CompletedProcess([], 0, "HTTP/2.0 200 OK\n\n{", ""),
                 candidate.Failure.INCOMPLETE_OBSERVATION, "INVALID_RESPONSE"),
                (subprocess.CompletedProcess([], 0, "{}", ""),
                 candidate.Failure.INCOMPLETE_OBSERVATION, "INVALID_RESPONSE")):
            evidence = io.StringIO()
            with self.subTest(outcome=outcome), patch.object(candidate.subprocess, "run", side_effect=[response]) as execute, \
                    redirect_stderr(evidence), self.assertRaises(candidate.Rejected) as rejection:
                candidate.observe("unused", candidate.ObservationStage.WORKFLOW_RUN)
            self.assertEqual(failure, rejection.exception.failure)
            self.assertEqual(1, execute.call_count)
            self.assertEqual(outcome, json.loads(evidence.getvalue())["outcome"])
            self.assertNotIn("secret", evidence.getvalue())


if __name__ == "__main__":
    unittest.main()
