"""Admission of retained complete products; never builds or changes archive bytes."""

from __future__ import annotations

import hashlib
import json
import subprocess
import sys
import tarfile
import tempfile
import zipfile
from collections.abc import Callable
from dataclasses import asdict
from pathlib import Path

if not sys.flags.isolated:
    sys.path[:0] = [
        str(Path(__file__).resolve().parents[3] / "packaging/internal/verification"),
        str(Path(__file__).resolve().parents[3] / "packaging/internal/installation"),
        str(Path(__file__).resolve().parents[3] / "packaging/internal/runtime"),
        str(Path(__file__).resolve().parents[3] / "packaging/internal/composition"),
        str(Path(__file__).resolve().parents[3] / "packaging/internal/product"),
        str(Path(__file__).resolve().parents[3] / "packaging"),
    ]
import product_acceptance as acceptance

import build_candidate as candidate
import developer_catalog as catalog

product = catalog.product
type ObserveRun = Callable[[product.ProductProducer], object]


ASSET_ATTEMPTS = 3
_RETAINED = frozenset({"build-record.json", "payload"})
# `local_product_install.py build` keeps its qualification evidence and logs beside the product.
LOCAL_EVIDENCE = "evidence"
_READ_FAILURES = (
    OSError,
    ValueError,
    KeyError,
    UnicodeError,
    RecursionError,
    tarfile.TarError,
    zipfile.BadZipFile,
)


def _retained_layout(directory: Path, optional: frozenset[str]) -> bool:
    record_path = directory / "build-record.json"
    payload = directory / "payload"
    names = {path.name for path in directory.iterdir()}
    return not (
        directory.is_symlink()
        or record_path.is_symlink()
        or not record_path.is_file()
        or record_path.stat().st_size > product.MAXIMUM_RECORD_BYTES
        or payload.is_symlink()
        or not payload.is_dir()
        or not _RETAINED <= names <= _RETAINED | optional
    )


def read(directory: Path, *, accepted: bool = False) -> product.ProductRecord | candidate.Failure:
    try:
        if not _retained_layout(directory, frozenset()):
            return candidate.Failure.INVALID_RECORD
        record = product.decode_product_record((directory / "build-record.json").read_bytes())
        if isinstance(record, product.Failure):
            return candidate.Failure.INVALID_RECORD
        names = {path.name for path in (directory / "payload").iterdir()}
        expected = {asset.name for asset in record.assets()}
        detached = {acceptance.filename(item.target) for item in record.targets}
        if names != expected and names != expected | detached:
            return candidate.Failure.PAYLOAD_MISMATCH
        if accepted or names == expected | detached:
            try:
                _ = acceptance.assets(directory, record)
            except (OSError, ValueError):
                return candidate.Failure.GATE_NOT_COMPLETE
        return _retained_bytes(directory, record, record.targets)
    except _READ_FAILURES:
        return candidate.Failure.INVALID_RECORD


def read_sealed_target(directory: Path, target: str) -> product.ProductRecord | candidate.Failure:
    """Admit one target's view of a sealed CI record: the whole record, only `target`'s bytes.

    Installed acceptance installs only its native target, so its runner fetches only those
    bytes. The record is the sealed record's exact bytes, so a part receipt names the same
    digest, and the join still admits every target's bytes from the complete sealed candidate.
    """
    try:
        if not _retained_layout(directory, frozenset()):
            return candidate.Failure.INVALID_RECORD
        record = product.decode_product_record((directory / "build-record.json").read_bytes())
        if isinstance(record, product.Failure):
            return candidate.Failure.INVALID_RECORD
        selected = tuple(item for item in record.targets if item.target == target)
        if len(selected) != 1:
            return candidate.Failure.INVALID_RECORD
        names = {path.name for path in (directory / "payload").iterdir()}
        if names != {asset.name for asset in selected[0].assets()}:
            return candidate.Failure.PAYLOAD_MISMATCH
        return _retained_bytes(directory, record, selected)
    except _READ_FAILURES:
        return candidate.Failure.INVALID_RECORD


def read_local(directory: Path, target: str) -> product.LocalProductRecord | candidate.Failure:
    """Admit one locally built product for exactly one target, never a sealed CI candidate.

    The record must name the local producer and only `target`. The payload holds exactly the
    record's assets, and the retained bytes pass the same checks as a sealed candidate's. No
    release reader admits this record, so nothing built on it can become CI qualification.
    """
    try:
        if not _retained_layout(directory, frozenset({LOCAL_EVIDENCE})):
            return candidate.Failure.INVALID_RECORD
        record = product.decode_installed_product_record(
            (directory / "build-record.json").read_bytes()
        )
        if not isinstance(record, product.LocalProductRecord) or tuple(
            item.target for item in record.targets
        ) != (target,):
            return candidate.Failure.INVALID_RECORD
        names = {path.name for path in (directory / "payload").iterdir()}
        if names != {asset.name for asset in record.assets()}:
            return candidate.Failure.PAYLOAD_MISMATCH
        return _retained_bytes(directory, record, record.targets)
    except _READ_FAILURES:
        return candidate.Failure.INVALID_RECORD


def _retained_bytes[Record: (product.ProductRecord, product.LocalProductRecord)](
    directory: Path, record: Record, targets: tuple[product.ProductTarget, ...]
) -> Record | candidate.Failure:
    """Bind each retained asset, native receipt, and runtime and bundle manifest of `targets`."""
    payload = directory / "payload"
    for asset in (item for target in targets for item in target.assets()):
        path = payload / asset.name
        if (
            path.is_symlink()
            or not path.is_file()
            or path.stat().st_size != asset.bytes
            or product.file_digest(path) != asset.sha256
        ):
            return candidate.Failure.PAYLOAD_MISMATCH
    for target in targets:
        receipt_path = payload / target.qualification.receipt.name
        if receipt_path.stat().st_size > 1_048_576:
            return candidate.Failure.INVALID_RECORD
        evidence = product.document(receipt_path.read_bytes())
        if (
            not product.mapping(evidence)
            or evidence.get("qualification") != "COMPLETE"
            or evidence.get("sourceRevision") != record.sourceRevision
            or evidence.get("bundleSha256") != target.bundle.sha256
        ):
            return candidate.Failure.GATE_NOT_COMPLETE
        if not product.native_receipt_matches(target, evidence):
            return candidate.Failure.PAYLOAD_MISMATCH
        if target.runtimeBase is not None:
            from runtime_base import admit_archives

            admit_archives(payload, target)
        with zipfile.ZipFile(payload / target.runtime.name) as archive:
            manifests = [item for item in archive.infolist() if item.filename == "manifest.json"]
            if len(manifests) != 1 or manifests[0].file_size > 16_777_216:
                return candidate.Failure.INVALID_RECORD
            manifest = product.document(archive.read(manifests[0]))
        if (
            not product.mapping(manifest)
            or manifest.get("schemaVersion") != 1
            or manifest.get("kind") != "KAST_RUNTIME_V1"
            or manifest.get("version") != record.version
            or manifest.get("platform") != target.target
        ):
            return candidate.Failure.PAYLOAD_MISMATCH
        with tarfile.open(payload / target.bundle.name, "r:gz") as archive:
            matches = [item for item in archive if item.name == "setup-kast/manifest.json"]
            if len(matches) != 1 or not matches[0].isreg() or matches[0].size > 16_777_216:
                return candidate.Failure.INVALID_RECORD
            stream = archive.extractfile(matches[0])
            if stream is None:
                return candidate.Failure.INVALID_RECORD
            with stream:
                manifest = product.document(stream.read())
        if (
            not product.mapping(manifest)
            or manifest.get("schemaVersion") != 2
            or manifest.get("kind") != "KAST_COMPOSED_SETUP_V2"
            or manifest.get("version") != record.version
            or manifest.get("platform") != target.target
            or manifest.get("sourceDistributionSha256") != target.inputs.donorSha256
        ):
            return candidate.Failure.PAYLOAD_MISMATCH
    return record


def read_baseline(directory: Path) -> product.ProductRecord | candidate.Failure:
    """Legacy native proof remains valid; assembly alone cannot qualify a baseline."""
    record = read(directory)
    if isinstance(record, candidate.Failure):
        return record
    for target in record.targets:
        receipt = product.document(
            (directory / "payload" / target.qualification.receipt.name).read_bytes()
        )
        if product.mapping(receipt) and receipt.get("schemaVersion") == 2:
            return read(directory, accepted=True)
    return record


def remote_targets(
    record: product.ProductRecord,
) -> tuple[tuple[product.ProductTarget, product.ProductProducer], ...] | candidate.Failure:
    """Preserve each target with its admitted remote producer before remote effects."""
    targets: list[tuple[product.ProductTarget, product.ProductProducer]] = []
    for target in record.targets:
        producer = target.qualification.producer
        if not isinstance(producer, product.ProductProducer):
            return candidate.Failure.WRONG_PRODUCER
        targets.append((target, producer))
    return tuple(targets)


def admit_producer(
    record: product.ProductRecord, producer: product.ProductProducer, value: object
) -> candidate.Failure | product.Admission:
    identity = admit_producer_identity(record, producer, value)
    if isinstance(identity, candidate.Failure):
        return identity
    if (
        not product.mapping(value)
        or value.get("status") != "completed"
        or value.get("conclusion") != "success"
    ):
        return candidate.Failure.PRODUCER_NOT_SUCCESSFUL
    return product.Admission.ADMITTED


def admit_producer_identity(
    record: product.ProductRecord, producer: product.ProductProducer, value: object
) -> candidate.Failure | product.Admission:
    if not product.mapping(value):
        return candidate.Failure.WRONG_PRODUCER
    repository = value.get("repository")
    observed = value.get("run_attempt")
    if (
        not product.mapping(repository)
        or repository.get("full_name") != record.repository
        or not producer_workflow(record, producer, value)
        or value.get("id") != producer.runId
        or type(value.get("id")) is not int
        # isinstance narrows the type; the exact type check also rejects a boolean.
        or not isinstance(observed, int)
        or type(observed) is not int
        # The observed attempt may follow the producer's: a rerun of failed jobs keeps
        # the jobs it does not execute again, with their artifacts and attempt.
        or observed < producer.runAttempt
        or value.get("head_sha") != record.sourceRevision
        or value.get("head_branch") != "main"
        or value.get("event") not in ("push", "workflow_dispatch")
    ):
        return candidate.Failure.WRONG_PRODUCER
    if producer == record.producer and record.version != f"0.0.{value.get('run_number')}":
        return candidate.Failure.INVALID_IDENTITY
    return product.Admission.ADMITTED


def admit_baseline(
    directory: Path,
    digest: str,
    revision: str,
    producer: product.ProductProducer,
    observed_run: object,
    observed_jobs: object,
) -> product.ProductRecord | candidate.Failure:
    """Admit exact retained baseline proof without requiring public release status.

    Legacy native component receipts retain their original meaning. Assembly-only
    products additionally need installed acceptance; successful sealing is not enough.
    """
    record = read_baseline(directory)
    if isinstance(record, candidate.Failure):
        return record
    targets = remote_targets(record)
    if isinstance(targets, candidate.Failure):
        return targets
    if (
        record.producer != producer
        or record.sourceRevision != revision
        or product.file_digest(directory / "build-record.json") != digest
    ):
        return candidate.Failure.WRONG_PRODUCER
    # The pin names the sealing attempt; qualification may come from an earlier attempt.
    for owner in (record.producer, *(owner for _, owner in targets)):
        if owner.runId != producer.runId or owner.runAttempt > producer.runAttempt:
            return candidate.Failure.WRONG_PRODUCER
        admitted = admit_producer_identity(record, owner, observed_run)
        if isinstance(admitted, candidate.Failure):
            return admitted
    if not product.mapping(observed_jobs):
        return candidate.Failure.INCOMPLETE_OBSERVATION
    jobs = observed_jobs.get("jobs")
    if (
        not product.sequence(jobs)
        or type(observed_jobs.get("total_count")) is not int
        or observed_jobs.get("total_count") != len(jobs)
        or not all(product.mapping(item) for item in jobs)
    ):
        return candidate.Failure.INCOMPLETE_OBSERVATION
    sealed = [
        item
        for item in jobs
        if product.mapping(item)
        and item.get("name")
        in (
            ("Seal the qualified Mac product",)
            if record.schemaVersion == product.MACOS_PRODUCT_SCHEMA
            else (
                "Seal both native targets without rebuilding",
                "Seal both product targets without rebuilding",
            )
        )
    ]
    if (
        len(sealed) != 1
        or sealed[0].get("status") != "completed"
        or sealed[0].get("conclusion") != "success"
        or type(sealed[0].get("run_id")) is not int
        or sealed[0].get("run_id") != producer.runId
        or sealed[0].get("head_sha") != revision
    ):
        return candidate.Failure.GATE_NOT_COMPLETE
    return record


def producer_workflow(
    record: product.ProductRecord, producer: product.ProductProducer, run: dict[object, object]
) -> bool:
    if run.get("path") == producer.workflow:
        return True
    # A local reusable workflow runs under its caller's run identity. Require the
    # exact reusable source reference; caller success alone is not native proof.
    references = run.get("referenced_workflows")
    if (
        producer.workflow != ".github/workflows/composed-linux.yml"
        or run.get("path") != ".github/workflows/ci.yml"
        or producer.runId != record.producer.runId
        # Qualification precedes the seal that admits it, in the same run.
        or producer.runAttempt > record.producer.runAttempt
        or not product.sequence(references)
    ):
        return False
    matches = [
        item
        for item in references
        if product.mapping(item)
        and isinstance(item.get("path"), str)
        and str(item["path"]).startswith(f"{record.repository}/{producer.workflow}@")
        and item.get("sha") == record.sourceRevision
    ]
    return len(matches) == 1


def observe(producer: product.ProductProducer) -> object:
    """The producer's run at its final attempt, whose success covers every retained job.

    A producing attempt need not succeed as a whole: after a rerun of failed jobs, the
    final attempt reuses the producer's successful jobs and must itself succeed.
    """
    return candidate.observe(
        f"repos/{product.REPOSITORY}/actions/runs/{producer.runId}",
        candidate.ObservationStage.WORKFLOW_RUN,
    )


def admit(
    directory: Path, observe_run: ObserveRun = observe
) -> product.ProductRecord | candidate.Failure:
    record = read(directory, accepted=True)
    if isinstance(record, candidate.Failure):
        return record
    targets = remote_targets(record)
    if isinstance(targets, candidate.Failure):
        return targets
    for producer in (
        record.producer,
        *(owner for _, owner in targets),
    ):
        observed_run = observe_run(producer)
        result = admit_producer(record, producer, observed_run)
        if isinstance(result, candidate.Failure):
            return result
        if producer == record.producer:
            if not product.mapping(observed_run):
                return candidate.Failure.WRONG_PRODUCER
            try:
                outcome = candidate.admit_validation(
                    record.repository, record.sourceRevision, observed_run, record.sourceTree
                )
            except candidate.Rejected as rejection:
                return rejection.failure
            if not isinstance(outcome, candidate.validation.ProductValidated):
                return candidate.Failure.SOURCE_NOT_QUALIFIED
    if candidate.tree(record.repository, record.sourceRevision) != record.sourceTree:
        return candidate.Failure.SOURCE_TREE_MISMATCH
    # Successful runs cannot attest caller-supplied toolchain or qualification fields.
    # Compare the sealed CI record and each target's exact retained native bytes.
    record_path = directory / "build-record.json"
    retained = [
        (
            record.producer,
            f"ci-product-candidate-{record.sourceRevision}-{record.producer.runAttempt}",
            (
                product.ProductAsset(
                    "build-record.json",
                    product.file_digest(record_path),
                    record_path.stat().st_size,
                ),
                *acceptance.assets(directory, record),
            ),
        ),
        *(
            (
                producer,
                f"kast-qualified-product-{target.target}-{record.sourceRevision}-"
                f"{producer.runId}-{producer.runAttempt}",
                target.assets(),
            )
            for target, producer in targets
        ),
    ]
    for producer, name, assets in retained:
        observed: object = candidate.observe(
            f"repos/{record.repository}/actions/runs/{producer.runId}/artifacts?per_page=100",
            candidate.ObservationStage.RUN_ARTIFACTS,
        )
        if not product.mapping(observed):
            return candidate.Failure.INCOMPLETE_OBSERVATION
        artifacts = observed.get("artifacts")
        if (
            not product.sequence(artifacts)
            or type(observed.get("total_count")) is not int
            or observed.get("total_count") != len(artifacts)
        ):
            return candidate.Failure.INCOMPLETE_OBSERVATION
        matches = 0
        for artifact in artifacts:
            if not product.mapping(artifact):
                return candidate.Failure.INCOMPLETE_OBSERVATION
            if artifact.get("name") == name and artifact.get("expired") is False:
                matches += 1
        if matches != 1:
            return candidate.Failure.INVALID_RECORD
        with tempfile.TemporaryDirectory(prefix="kast-native-evidence-") as temporary:
            destination = Path(temporary)
            try:
                downloaded = subprocess.run(
                    [
                        "gh",
                        "run",
                        "download",
                        str(producer.runId),
                        "--repo",
                        record.repository,
                        "--name",
                        name,
                        "--dir",
                        temporary,
                    ],
                    check=False,
                    timeout=600,
                    capture_output=True,
                )
                outcome = (
                    candidate.ObservationOutcome.PROCESS_FAILED
                    if downloaded.returncode
                    else candidate.ObservationOutcome.OBSERVED
                )
            except subprocess.TimeoutExpired:
                outcome = candidate.ObservationOutcome.TIMED_OUT
            except OSError:
                outcome = candidate.ObservationOutcome.UNAVAILABLE
            print(
                json.dumps(
                    asdict(
                        candidate.ObservationEvidence(
                            candidate.ObservationStage.RETAINED_DOWNLOAD, outcome, 1, None
                        )
                    )
                ),
                file=sys.stderr,
                flush=True,
            )
            if outcome is not candidate.ObservationOutcome.OBSERVED:
                return candidate.Failure.DOWNLOAD_FAILED
            for asset in assets:
                path = (
                    destination
                    / ("payload" if asset.name.startswith("acceptance-") else "")
                    / asset.name
                )
                if (
                    path.is_symlink()
                    or not path.is_file()
                    or path.stat().st_size != asset.bytes
                    or product.file_digest(path) != asset.sha256
                ):
                    return candidate.Failure.PAYLOAD_MISMATCH
    return record


def fetch_asset(
    url: str, destination: Path, asset: product.ProductAsset, source: product.ReleaseSource
) -> product.DownloadedFile | candidate.Failure:
    """Admit only the recorded bytes.

    A connection that closes early ends a read without an error. So each transfer is compared
    with the record, and an incomplete one starts again from an empty destination.
    """
    failure = candidate.Failure.DOWNLOAD_FAILED
    for _ in range(ASSET_ATTEMPTS):
        destination.unlink(missing_ok=True)
        result = source.download(url, destination, asset.bytes)
        if isinstance(result, product.TRANSFER_REJECTIONS):
            failure = candidate.Failure.DOWNLOAD_FAILED
        elif (result.sha256, result.bytes) != (asset.sha256, asset.bytes):
            failure = candidate.Failure.PAYLOAD_MISMATCH
        else:
            return result
    return failure


def fetch_release(
    tag: str, expected_digest: str, directory: Path, source: product.ReleaseSource
) -> product.ProductRecord | candidate.Failure:
    """Fetch one developer release, whose tag names the version in its record."""
    if not catalog.VERSION.fullmatch(tag.removeprefix("developer-v")) or not tag.startswith(
        "developer-v"
    ):
        return candidate.Failure.INVALID_IDENTITY
    return _fetch_tagged(
        tag,
        expected_digest,
        directory,
        source,
        lambda record: tag == f"developer-v{record.version}",
    )


def fetch_baseline(
    tag: str, expected_digest: str, directory: Path, source: product.ReleaseSource
) -> product.ProductRecord | candidate.Failure:
    """Fetch the sealed product that a public release promoted.

    Its record keeps the build version, so only the reviewed digest binds the record to the tag.
    """
    if not product.VERSION.fullmatch(tag.removeprefix("v")) or not tag.startswith("v"):
        return candidate.Failure.INVALID_IDENTITY
    return _fetch_tagged(tag, expected_digest, directory, source, lambda _: True)


def _fetch_tagged(
    tag: str,
    expected_digest: str,
    directory: Path,
    source: product.ReleaseSource,
    named: Callable[[product.ProductRecord], bool],
) -> product.ProductRecord | candidate.Failure:
    if not catalog.DIGEST.fullmatch(expected_digest) or directory.exists():
        return candidate.Failure.INVALID_IDENTITY
    base = f"{product.RELEASE_URL}/{tag}"
    raw = source.read(f"{base}/build-record.json", product.MAXIMUM_RECORD_BYTES)
    if isinstance(raw, product.TRANSFER_REJECTIONS):
        return candidate.Failure.DOWNLOAD_FAILED
    if hashlib.sha256(raw).hexdigest() != expected_digest:
        return candidate.Failure.PAYLOAD_MISMATCH
    record = product.decode_product_record(raw)
    if isinstance(record, product.Failure) or not named(record):
        return candidate.Failure.INVALID_RECORD
    directory.mkdir()
    (directory / "payload").mkdir()
    _ = (directory / "build-record.json").write_bytes(raw)
    for asset in record.assets():
        fetched = fetch_asset(
            f"{base}/{asset.name}", directory / "payload" / asset.name, asset, source
        )
        if isinstance(fetched, candidate.Failure):
            return fetched
    for item in record.targets:
        name = acceptance.filename(item.target)
        raw = source.read(f"{base}/{name}", acceptance.MAXIMUM_RECEIPT_BYTES)
        if isinstance(raw, product.TRANSFER_REJECTIONS):
            return candidate.Failure.DOWNLOAD_FAILED
        _ = (directory / "payload" / name).write_bytes(raw)
    return read(directory, accepted=True)
