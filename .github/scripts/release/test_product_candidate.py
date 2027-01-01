"""Scripted evidence tests admission rules, not native product qualification."""

from __future__ import annotations

import hashlib
import io
import json
import subprocess
import sys
import tarfile
import tempfile
import unittest
import zipfile
from contextlib import redirect_stderr
from dataclasses import asdict, dataclass, replace
from pathlib import Path
from unittest.mock import patch

import runtime_base
from composition_platform import HostPlatform
from runtime_archive import RuntimeFile
from runtime_archive import RuntimeManifest as FullRuntimeManifest
from validation_outcome import Outcome, ValidationRecord
from validation_scope import Scope

import developer_catalog as catalog
import product_candidate as candidate
import publish_developer as publisher
from test_developer_publication import (
    Release,
    RemoteAsset,
    Script,
    Step,
    discovery,
    inspection,
    response,
    tag_target,
)

product = catalog.product
NOTES = publisher.ReleaseNotes("## Kast 1.2.3\n\n- Reviewed change.\n")


@dataclass(frozen=True)
class RuntimeManifest:
    version: str
    platform: str
    schemaVersion: int = 1
    kind: str = "KAST_RUNTIME_V1"


@dataclass(frozen=True)
class BundleManifest:
    version: str
    platform: str
    sourceDistributionSha256: str = "4" * 64
    schemaVersion: int = 2
    kind: str = "KAST_COMPOSED_SETUP_V2"


@dataclass(frozen=True)
class ContainerReceipt:
    runtimeSha256: str
    controlSha256: str = "8" * 64


@dataclass(frozen=True)
class Probe:
    ordinaryQueryGrantAbsent: bool = True


@dataclass(frozen=True)
class Receipt:
    bundleSha256: str
    containers: ContainerReceipt
    sourceRevision: str = "a" * 40
    qualification: str = "COMPLETE"
    qualificationStage: str = "COMPONENT_NATIVE"
    harnessSha256: str = "d" * 64
    probe: Probe = Probe()
    composition: product.NativeCompositionEvidence | None = None


@dataclass(frozen=True)
class Repository:
    full_name: str = "amichne/kast"


@dataclass(frozen=True)
class Run:
    id: int = 123
    run_attempt: int = 1
    run_number: int = 123
    path: str = ".github/workflows/ci.yml"
    head_sha: str = "a" * 40
    head_branch: str = "main"
    event: str = "push"
    status: str = "completed"
    conclusion: str = "success"
    repository: Repository = Repository()


@dataclass(frozen=True)
class Artifact:
    name: str
    expired: bool = False


@dataclass(frozen=True)
class Artifacts:
    artifacts: list[Artifact]
    total_count: int


type TransferStep = bytes | product.TransferFailure


class ScriptedTransfers:
    """Writes each scripted body as the real source does; a short body raises no error."""

    def __init__(self, steps: tuple[TransferStep, ...]) -> None:
        self.steps = steps

    def read(self, url: str, limit: int) -> bytes | product.TransferRejection:
        raise AssertionError(f"unexpected read: {url} {limit}")

    def download(
        self, url: str, destination: Path, limit: int
    ) -> product.DownloadedFile | product.TransferRejection:
        step, self.steps = self.steps[0], self.steps[1:]
        if isinstance(step, product.TransferFailure):
            return step
        with destination.open("xb") as output:
            _ = output.write(step)
        return product.DownloadedFile(destination, hashlib.sha256(step).hexdigest(), len(step))


class RetainedRelease:
    """Serves one tag's assets from a sealed product directory; other addresses are absent."""

    def __init__(self, tag: str, directory: Path) -> None:
        self.base = f"{product.RELEASE_URL}/{tag}/"
        self.directory = directory

    def body(self, url: str) -> bytes | product.TransferRejection:
        name = url.removeprefix(self.base)
        paths = (self.directory / name, self.directory / "payload" / name)
        found = [path for path in paths if url.startswith(self.base) and path.is_file()]
        return found[0].read_bytes() if found else product.TransferFailure.NOT_FOUND

    def read(self, url: str, limit: int) -> bytes | product.TransferRejection:
        return self.body(url)

    def download(
        self, url: str, destination: Path, limit: int
    ) -> product.DownloadedFile | product.TransferRejection:
        body = self.body(url)
        if not isinstance(body, bytes):
            return body
        return ScriptedTransfers((body,)).download(url, destination, limit)


def fixture(
    directory: Path, bundle_manifest: str = "setup-kast/manifest.json"
) -> product.ProductRecord:
    payload = directory / "payload"
    payload.mkdir(parents=True)
    targets: list[product.ProductTarget] = []

    def asset(path: Path) -> product.ProductAsset:
        return product.ProductAsset(path.name, product.file_digest(path), path.stat().st_size)

    for target in ("linux-x86_64", "macos-aarch64"):
        bundle = payload / f"kast-composed-setup-v0.0.123-{target}.tar.gz"
        raw = json.dumps(asdict(BundleManifest("0.0.123", target))).encode()
        with tarfile.open(bundle, "w:gz") as archive:
            member = tarfile.TarInfo(bundle_manifest)
            member.size = len(raw)
            archive.addfile(member, io.BytesIO(raw))
        runtime = payload / f"kast-runtime-v0.0.123-{target}.zip"
        with zipfile.ZipFile(runtime, "w") as archive:
            archive.writestr(
                "manifest.json", json.dumps(asdict(RuntimeManifest("0.0.123", target)))
            )
        bundle_asset, runtime_asset = asset(bundle), asset(runtime)
        receipt = payload / f"qualification-{target}.json"
        _ = receipt.write_text(
            json.dumps(asdict(Receipt(bundle_asset.sha256, ContainerReceipt(runtime_asset.sha256))))
        )
        targets.append(
            product.ProductTarget(
                target,
                product.ProductInputs("1" * 64, "2" * 64, "3" * 64, "4" * 64),
                bundle_asset,
                runtime_asset,
                product.NativeQualification(
                    asset(receipt),
                    product.ProductProducer(456, 2, ".github/workflows/composed-linux.yml"),
                    bundle_asset.sha256,
                    runtime_asset.sha256,
                    "8" * 64,
                ),
            )
        )
    record = product.ProductRecord(
        2,
        "amichne/kast",
        "a" * 40,
        "b" * 40,
        "0.0.123",
        product.ProductProducer(123, 1, ".github/workflows/ci.yml"),
        tuple(targets),
    )
    _ = (directory / "build-record.json").write_text(json.dumps(asdict(record)))
    return record


def local_fixture(directory: Path, target: str = "macos-aarch64") -> product.LocalProductRecord:
    """A `local_product_install.py build` export: one target, the local producer, evidence."""
    sealed = fixture(directory)
    kept = next(item for item in sealed.targets if item.target == target)
    for item in sealed.targets:
        if item is not kept:
            for asset in item.assets():
                (directory / "payload" / asset.name).unlink()
    local = replace(
        kept,
        qualification=replace(kept.qualification, producer=product.LocalProductProducer()),
    )
    record = product.LocalProductRecord(
        4,
        "amichne/kast",
        sealed.sourceRevision,
        sealed.sourceTree,
        sealed.version,
        product.LocalProductProducer(),
        (local,),
    )
    _ = (directory / "build-record.json").write_text(json.dumps(asdict(record)))
    (directory / candidate.LOCAL_EVIDENCE / "logs").mkdir(parents=True)
    return record


def accepted_fixture(directory: Path, record: product.ProductRecord) -> None:
    """Scripted receipts exercise admission only, never native qualification."""
    acceptance = candidate.acceptance
    for target in record.targets:
        receipt = acceptance.Receipt(
            product.file_digest(directory / "build-record.json"),
            record.sourceRevision,
            target.target,
            target.qualification.controlSha256,
            record.producer,
            "e" * 64,
            "f" * 40,
            "1" * 64,
            "2" * 64,
            "3" * 64,
            tuple(acceptance.Case),
        )
        _ = (directory / "payload" / acceptance.filename(target.target)).write_bytes(
            acceptance.encode(receipt)
        )


def parts_fixture(directory: Path, record: product.ProductRecord, parts: Path) -> None:
    """Scripted parts exercise the join only, never native qualification."""
    acceptance = candidate.acceptance
    for target in record.targets:
        for part in acceptance.Part:
            receipt = acceptance.PartReceipt(
                part,
                product.file_digest(directory / "build-record.json"),
                record.sourceRevision,
                target.target,
                target.qualification.controlSha256,
                record.producer,
                "e" * 64,
                "f" * 40,
                "1" * 64,
                "2" * 64,
                "3" * 64,
                acceptance.PART_CASES[part],
            )
            _ = (parts / acceptance.part_filename(target.target, part)).write_bytes(
                acceptance.encode(receipt)
            )


def split_fixture(directory: Path) -> product.ProductRecord:
    original = fixture(directory)
    payload = directory / "payload"
    targets: list[product.ProductTarget] = []
    for target in original.targets:
        platform = HostPlatform(target.target)
        prefix = runtime_base.prefix(platform)
        vendor = RuntimeFile(prefix + "/bin/java", 6, hashlib.sha256(b"vendor").hexdigest(), True)
        base_manifest = runtime_base.BaseManifest(
            target.target,
            "4" * 64,
            tuple(
                runtime_base.RecipeInput(name, hashlib.sha256(b"sealed input\n").hexdigest())
                for name in runtime_base.RECIPE_INPUTS
            ),
            (),
            (vendor,),
        )
        temporary = payload / "base.zip"
        runtime_base.write_zip(
            temporary,
            (
                (runtime_base.BASE_MANIFEST, runtime_base.encoded(base_manifest), 0o100444),
                (vendor.path, b"vendor", 0o100555),
            ),
        )
        base_digest = product.file_digest(temporary)
        base = product.ProductAsset(
            f"kast-runtime-base-{target.target}-{base_digest}.zip",
            base_digest,
            temporary.stat().st_size,
        )
        _ = temporary.rename(payload / base.name)
        marker = runtime_base.Composition(target.target, base)
        boot = RuntimeFile(
            prefix + "/third-party-plugins/kast-managed-headless/lib/kast-managed-headless.jar",
            4,
            hashlib.sha256(b"boot").hexdigest(),
            False,
        )
        host = RuntimeFile(
            "components/plugins/kast-ide-hosted/lib/host.jar",
            4,
            hashlib.sha256(b"host").hexdigest(),
            False,
        )
        manifest = FullRuntimeManifest(
            "0.0.123", platform, "263.1", "4" * 64, boot.sha256, (vendor, boot, host)
        )
        with zipfile.ZipFile(payload / target.runtime.name, "w") as archive:
            archive.writestr("manifest.json", json.dumps(asdict(manifest)))
            archive.writestr(runtime_base.MARKER, runtime_base.encoded(marker))
            archive.writestr(boot.path, b"boot")
            archive.writestr(host.path, b"host")
        with tarfile.open(payload / target.bundle.name, "w:gz") as archive:
            for name, raw in (
                (
                    "manifest.json",
                    json.dumps(asdict(BundleManifest("0.0.123", target.target))).encode(),
                ),
                (runtime_base.MARKER, runtime_base.encoded(marker)),
            ):
                member = tarfile.TarInfo("setup-kast/" + name)
                member.size = len(raw)
                archive.addfile(member, io.BytesIO(raw))

        def asset(name: str) -> product.ProductAsset:
            path = payload / name
            return product.ProductAsset(name, product.file_digest(path), path.stat().st_size)

        bundle_asset, runtime_asset = asset(target.bundle.name), asset(target.runtime.name)
        witness = product.NativeCompositionEvidence(
            base.sha256, "6" * 64, "7" * 64, runtime_asset.sha256
        )
        receipt = Receipt(
            bundle_asset.sha256, ContainerReceipt(witness.nativeRuntimeSha256), composition=witness
        )
        _ = (payload / target.qualification.receipt.name).write_text(json.dumps(asdict(receipt)))
        targets.append(
            replace(
                target,
                inputs=replace(
                    target.inputs,
                    compositionRecipeSha256=hashlib.sha256(b"sealed input\n").hexdigest(),
                ),
                bundle=bundle_asset,
                runtime=runtime_asset,
                runtimeBase=base,
                qualification=replace(
                    target.qualification,
                    receipt=asset(target.qualification.receipt.name),
                    bundleSha256=bundle_asset.sha256,
                    runtimeSha256=runtime_asset.sha256,
                    composition=witness,
                ),
            )
        )
    record = replace(original, schemaVersion=3, targets=tuple(targets))
    _ = (directory / "build-record.json").write_text(json.dumps(asdict(record)))
    return record


class ProductCandidateTest(unittest.TestCase):
    def test_isolated_release_helpers_keep_shipped_owner_and_reject_source_fallback(self) -> None:
        repository = Path(__file__).resolve().parents[3]
        assert product.__file__ is not None
        owner = Path(product.__file__)
        with tempfile.TemporaryDirectory(prefix="kast isolated release ") as temporary:
            coordinator = Path(temporary)
            _ = (coordinator / owner.name).write_bytes(owner.read_bytes())
            # managed_release reads the launch line from this declaration.
            platform = repository / "packaging/internal/composition/composition_platform.py"
            _ = (coordinator / platform.name).write_bytes(platform.read_bytes())
            command = (
                sys.executable,
                "-I",
                "-B",
                "-c",
                "import pathlib,sys; c,r=sys.argv[1:3]; "
                "v=str(pathlib.Path(r)/'packaging/internal/verification'); "
                "sys.path[:0]=[c,v,str(pathlib.Path(r)/'.github/scripts/release')]; "
                "import product_candidate as candidate; "
                "assert pathlib.Path(candidate.product.__file__).parent == pathlib.Path(c); "
                "assert not any(pathlib.Path(p).is_relative_to(pathlib.Path(r)/'packaging') "
                "for p in sys.path if p != v); "
                "print('shipped owner retained')",
                str(coordinator),
                str(repository),
            )
            accepted = subprocess.run(command, capture_output=True, check=False, timeout=30)
            self.assertEqual(0, accepted.returncode, accepted.stderr.decode())
            self.assertEqual(b"shipped owner retained\n", accepted.stdout)
            (coordinator / "managed_release.py").unlink()
            rejected = subprocess.run(command, capture_output=True, check=False, timeout=30)
            self.assertNotEqual(0, rejected.returncode)
            self.assertIn(b"No module named 'managed_release'", rejected.stderr)

    def test_remote_targets_preserve_owners_and_reject_local_qualifications(self) -> None:
        targets = tuple(
            product.ProductTarget(
                target,
                product.ProductInputs("1" * 64, "2" * 64, "3" * 64, "4" * 64),
                product.ProductAsset(f"kast-composed-setup-v0.0.123-{target}.tar.gz", "5" * 64, 7),
                product.ProductAsset(f"kast-runtime-v0.0.123-{target}.zip", "6" * 64, 11),
                product.NativeQualification(
                    product.ProductAsset(f"qualification-{target}.json", "7" * 64, 13),
                    product.ProductProducer(run_id, 2, ".github/workflows/composed-linux.yml"),
                    "5" * 64,
                    "6" * 64,
                    "8" * 64,
                ),
            )
            for target, run_id in (("linux-x86_64", 456), ("macos-aarch64", 123))
        )
        record = product.ProductRecord(
            2,
            "amichne/kast",
            "a" * 40,
            "b" * 40,
            "0.0.123",
            product.ProductProducer(123, 1, ".github/workflows/ci.yml"),
            targets,
        )
        self.assertEqual(
            (
                (
                    targets[0],
                    product.ProductProducer(456, 2, ".github/workflows/composed-linux.yml"),
                ),
                (
                    targets[1],
                    product.ProductProducer(123, 2, ".github/workflows/composed-linux.yml"),
                ),
            ),
            candidate.remote_targets(record),
        )
        for index in (0, 1):
            with self.subTest(local_target=index):
                local = replace(
                    targets[index],
                    qualification=replace(
                        targets[index].qualification,
                        producer=product.LocalProductProducer(),
                    ),
                )
                changed = replace(
                    record, targets=((local, targets[1]) if index == 0 else (targets[0], local))
                )
                self.assertEqual(
                    candidate.candidate.Failure.WRONG_PRODUCER, candidate.remote_targets(changed)
                )

    def test_a_local_single_target_build_is_admitted_only_as_a_local_record(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "local"
            record = local_fixture(directory)
            self.assertEqual(record, candidate.read_local(directory, "macos-aarch64"))
            # A sealed-candidate reader never admits it, with or without its local evidence.
            self.assertEqual(candidate.candidate.Failure.INVALID_RECORD, candidate.read(directory))
            (directory / candidate.LOCAL_EVIDENCE / "logs").rmdir()
            (directory / candidate.LOCAL_EVIDENCE).rmdir()
            self.assertEqual(candidate.candidate.Failure.INVALID_RECORD, candidate.read(directory))
            self.assertEqual(record, candidate.read_local(directory, "macos-aarch64"))
            self.assertEqual(
                candidate.candidate.Failure.INVALID_RECORD,
                candidate.read_local(directory, "linux-x86_64"),
            )
            (directory / "unrelated").mkdir()
            self.assertEqual(
                candidate.candidate.Failure.INVALID_RECORD,
                candidate.read_local(directory, "macos-aarch64"),
            )
            (directory / "unrelated").rmdir()
            extra = directory / "payload" / "acceptance-macos-aarch64.json"
            _ = extra.write_text("{}")
            self.assertEqual(
                candidate.candidate.Failure.PAYLOAD_MISMATCH,
                candidate.read_local(directory, "macos-aarch64"),
            )
            extra.unlink()
            _ = (directory / "payload" / record.targets[0].runtime.name).write_bytes(b"other")
            self.assertEqual(
                candidate.candidate.Failure.PAYLOAD_MISMATCH,
                candidate.read_local(directory, "macos-aarch64"),
            )

    def test_a_sealed_candidate_is_not_a_local_single_target_build(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            self.assertEqual(record, candidate.read(directory))
            for target in ("macos-aarch64", "linux-x86_64"):
                with self.subTest(target=target):
                    self.assertEqual(
                        candidate.candidate.Failure.INVALID_RECORD,
                        candidate.read_local(directory, target),
                    )

    def test_component_candidate_cannot_be_promoted_without_installed_acceptance(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            self.assertEqual(record, candidate.read(directory))
            self.assertIsInstance(
                publisher.prepare_stable(
                    directory, "1.2.3", product.file_digest(directory / "build-record.json"), NOTES
                ),
                publisher.Rejected,
            )
            self.assertFalse((directory.parent / "release-mapping.json").exists())

    def test_split_product_requires_both_compositions_and_retained_base_bytes(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            record = split_fixture(directory)
            with (
                patch.object(
                    runtime_base,
                    "project_native",
                    side_effect=AssertionError("promotion cannot compose"),
                ),
                patch.object(
                    runtime_base,
                    "extract_base",
                    side_effect=AssertionError("promotion cannot extract"),
                ),
            ):
                self.assertEqual(record, candidate.read(directory))
            target = record.targets[0]
            assert target.runtimeBase is not None
            (directory / "payload" / target.runtimeBase.name).unlink()
            self.assertEqual(
                candidate.candidate.Failure.PAYLOAD_MISMATCH, candidate.read(directory)
            )
            incomplete = replace(
                target, qualification=replace(target.qualification, composition=None)
            )
            self.assertIsInstance(
                product.decode_product_record(
                    json.dumps(
                        asdict(replace(record, targets=(incomplete, record.targets[1])))
                    ).encode()
                ),
                product.Failure,
            )

    def test_root_level_bundle_manifest_is_not_the_composed_archive_contract(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            _ = fixture(directory, "manifest.json")
            self.assertEqual(candidate.candidate.Failure.INVALID_RECORD, candidate.read(directory))

    def test_retained_inventory_and_native_receipt_bind_the_same_runtime(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            self.assertEqual(record, candidate.read(directory))
            runtime = directory / "payload" / record.targets[0].runtime.name
            _ = runtime.write_bytes(b"other runtime")
            self.assertEqual(
                candidate.candidate.Failure.PAYLOAD_MISMATCH, candidate.read(directory)
            )

    def test_rebound_runtime_digest_cannot_change_qualification(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            target = record.targets[0]
            changed = replace(
                target, qualification=replace(target.qualification, controlSha256="9" * 64)
            )
            _ = (directory / "build-record.json").write_text(
                json.dumps(asdict(replace(record, targets=(changed, record.targets[1]))))
            )
            self.assertEqual(
                candidate.candidate.Failure.PAYLOAD_MISMATCH, candidate.read(directory)
            )

    def test_untrusted_attempt_source_workflow_event_and_failed_producer_reject(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            record = fixture(Path(temporary) / "candidate")
            self.assertEqual(
                product.Admission.ADMITTED,
                candidate.admit_producer(record, record.producer, asdict(Run())),
            )
            # After a rerun of failed jobs, the successful final attempt covers this producer.
            self.assertEqual(
                product.Admission.ADMITTED,
                candidate.admit_producer(
                    record, record.producer, asdict(replace(Run(), run_attempt=2))
                ),
            )
            for run in (
                # An observed attempt cannot precede the producing attempt.
                replace(Run(), run_attempt=0),
                replace(Run(), head_sha="c" * 40),
                replace(Run(), event="pull_request"),
                replace(Run(), path="other.yml"),
                replace(Run(), repository=Repository("foreign/kast")),
                replace(Run(), conclusion="failure"),
            ):
                with self.subTest(run=run):
                    self.assertIsInstance(
                        candidate.admit_producer(record, record.producer, asdict(run)),
                        candidate.candidate.Failure,
                    )

    def test_missing_record_is_not_a_complete_product_and_has_no_remote_effect(self) -> None:
        with (
            tempfile.TemporaryDirectory() as temporary,
            patch.object(candidate, "observe") as remote,
        ):
            self.assertIsInstance(candidate.admit(Path(temporary)), candidate.candidate.Failure)
            remote.assert_not_called()

    def test_stable_promotion_only_adds_mapping_and_retries_same_sealed_bytes(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            accepted_fixture(directory, record)
            original = {path.name: path.read_bytes() for path in (directory / "payload").iterdir()}
            record_bytes = (directory / "build-record.json").read_bytes()
            digest = hashlib.sha256(record_bytes).hexdigest()
            first = publisher.prepare_stable(directory, "1.2.3", digest, NOTES)
            assert isinstance(first, publisher.PreparedPublication)
            self.assertEqual("v1.2.3", first.build.releaseTag)
            self.assertEqual("0.0.123", first.build.version)
            self.assertEqual(first, publisher.prepare_stable(directory, "1.2.3", digest, NOTES))
            self.assertEqual(
                {"schemaVersion": 1, "publicVersion": "1.2.3", "buildRecordSha256": digest},
                json.loads((directory.parent / "release-mapping.json").read_bytes()),
            )
            self.assertEqual(record_bytes, (directory / "build-record.json").read_bytes())
            self.assertEqual(
                original,
                {path.name: path.read_bytes() for path in (directory / "payload").iterdir()},
            )
            self.assertIsInstance(
                publisher.prepare_stable(directory, "1.2.4", digest, NOTES), publisher.Rejected
            )
            (directory / "payload" / record.targets[1].runtime.name).unlink()
            self.assertIsInstance(
                publisher.prepare_stable(directory, "1.2.3", digest, NOTES), publisher.Rejected
            )

    def test_stable_release_body_carries_its_reviewed_notes_and_byte_provenance(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            accepted_fixture(directory, record)
            digest = product.file_digest(directory / "build-record.json")
            prepared = publisher.prepare_stable(directory, "1.2.3", digest, NOTES)
            assert isinstance(prepared, publisher.PreparedPublication)
            name, body = publisher.release_text(prepared)
            self.assertEqual("Kast 1.2.3", name)
            self.assertTrue(body.startswith(NOTES.text.rstrip() + "\n\n---\n\n"))
            self.assertTrue(
                body.endswith(
                    f"Retained build 0.0.123 from {prepared.build.buildRevision}. "
                    "Publication does not rebuild or change archive bytes."
                )
            )

    def test_stable_promotion_refuses_absent_empty_or_oversized_notes(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            accepted = root / "accepted.md"
            _ = accepted.write_text("## Kast 1.2.3\n")
            empty = root / "empty.md"
            _ = empty.write_text(" \n\n")
            large = root / "large.md"
            _ = large.write_text("x" * (publisher.MAXIMUM_RELEASE_BODY_CHARACTERS + 1))
            invalid = root / "invalid.md"
            _ = invalid.write_bytes(b"\xff\xfe")
            link = root / "link.md"
            link.symlink_to(accepted)
            for path, expected in (
                (accepted, publisher.ReleaseNotes("## Kast 1.2.3\n")),
                (root / "absent.md", publisher.ReleaseNotesFailure.ABSENT),
                (root, publisher.ReleaseNotesFailure.ABSENT),
                (link, publisher.ReleaseNotesFailure.ABSENT),
                (empty, publisher.ReleaseNotesFailure.EMPTY),
                (large, publisher.ReleaseNotesFailure.TOO_LARGE),
                (invalid, publisher.ReleaseNotesFailure.UNREADABLE),
            ):
                with self.subTest(path=path.name):
                    self.assertEqual(expected, publisher.read_release_notes(path))

    def test_stable_promotion_refuses_notes_whose_rendered_body_exceeds_the_limit(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            accepted_fixture(directory, record)
            digest = product.file_digest(directory / "build-record.json")
            notes = publisher.ReleaseNotes("x" * publisher.MAXIMUM_RELEASE_BODY_CHARACTERS)
            notes_path = Path(temporary) / "notes.md"
            _ = notes_path.write_text(notes.text)
            # The notes alone fit, so only the rendered body can refuse them.
            self.assertEqual(notes, publisher.read_release_notes(notes_path))
            self.assertEqual(
                publisher.Rejected(publisher.Stage.INPUT, publisher.ReleaseNotesFailure.TOO_LARGE),
                publisher.prepare_stable(directory, "1.2.3", digest, notes),
            )
            self.assertFalse((directory.parent / "release-mapping.json").exists())
            prepared = publisher.prepare_stable(directory, "1.2.3", digest, NOTES)
            assert isinstance(prepared, publisher.PreparedPublication)
            self.assertLessEqual(
                len(publisher.release_text(prepared)[1]), publisher.MAXIMUM_RELEASE_BODY_CHARACTERS
            )

    def test_stable_command_refuses_an_invalid_version_before_reading_notes(self) -> None:
        with (
            patch.dict("os.environ", {"GITHUB_REPOSITORY": product.REPOSITORY, "GH_TOKEN": "t"}),
            patch.object(
                publisher, "read_release_notes", side_effect=AssertionError("version precedes read")
            ),
            patch.object(
                candidate, "fetch_release", side_effect=AssertionError("version precedes download")
            ),
            redirect_stderr(io.StringIO()) as errors,
        ):
            for version in ("../x", "1.0", "v1.0.0", "1.0.0/../../etc"):
                with self.subTest(version=version):
                    arguments = [
                        "stable",
                        "--source-tag",
                        "developer-v0.0.123",
                        "--record-sha256",
                        "a" * 64,
                        "--public-version",
                        version,
                        "--release-notes",
                        f"distribution/release/notes/{version}.txt",
                    ]
                    self.assertEqual(1, publisher.main(arguments))
            self.assertEqual(4, errors.getvalue().count("INVALID_IDENTITY"))

    def test_stable_command_refuses_missing_notes_before_any_download(self) -> None:
        with (
            tempfile.TemporaryDirectory() as temporary,
            patch.dict("os.environ", {"GITHUB_REPOSITORY": product.REPOSITORY, "GH_TOKEN": "t"}),
            patch.object(
                candidate, "fetch_release", side_effect=AssertionError("notes precede download")
            ),
            redirect_stderr(io.StringIO()) as errors,
        ):
            arguments = [
                "stable",
                "--source-tag",
                "developer-v0.0.123",
                "--record-sha256",
                "a" * 64,
                "--public-version",
                "1.2.3",
            ]
            self.assertEqual(1, publisher.main(arguments))
            self.assertEqual(
                1,
                publisher.main([*arguments, "--release-notes", str(Path(temporary) / "1.2.3.md")]),
            )
            self.assertEqual(2, errors.getvalue().count("RELEASE_NOTES_ABSENT"))

    def test_successful_runs_require_the_exact_retained_record_and_target_bytes(self) -> None:
        def run_case(fault: str) -> None:
            with self.subTest(fault=fault), tempfile.TemporaryDirectory() as temporary:
                directory = Path(temporary) / "candidate"
                record = fixture(directory)
                accepted_fixture(directory, record)
                ci_name = f"ci-product-candidate-{'a' * 40}-1"
                validation_name = f"ci-validation-outcome-{'a' * 40}-1"
                validation = ValidationRecord(
                    1,
                    Outcome.SOURCE_VALIDATED
                    if fault == "source-only"
                    else Outcome.PRODUCT_VALIDATED,
                    Scope.SOURCE_FULL if fault == "source-only" else Scope.FULL,
                    "amichne/kast",
                    "a" * 40,
                    "b" * 40,
                    "c" * 40,
                    123,
                    123,
                    1,
                    "push",
                )
                retained = {
                    validation_name: {"validation.json": json.dumps(asdict(validation)).encode()},
                    ci_name: {
                        "build-record.json": (directory / "build-record.json").read_bytes(),
                        **{
                            f"payload/{asset.name}": (
                                directory / "payload" / asset.name
                            ).read_bytes()
                            for asset in candidate.acceptance.assets(directory, record)
                        },
                    },
                }
                for target in record.targets:
                    name = f"kast-qualified-product-{target.target}-{'a' * 40}-456-2"
                    retained[name] = {
                        asset.name: (directory / "payload" / asset.name).read_bytes()
                        for asset in (target.bundle, target.runtime, target.qualification.receipt)
                    }
                if fault == "toolchain":
                    first = record.targets[0]
                    changed = replace(
                        first, inputs=replace(first.inputs, javaReleaseSha256="9" * 64)
                    )
                    _ = (directory / "build-record.json").write_text(
                        json.dumps(asdict(replace(record, targets=(changed, record.targets[1]))))
                    )
                    accepted_fixture(directory, record)
                if fault == "acceptance":
                    retained[ci_name]["payload/acceptance-linux-x86_64.json"] = b"other receipt"
                downloads = (
                    list(retained)
                    if fault in ("none", "missing-native")
                    else (
                        [validation_name, ci_name]
                        if fault in ("toolchain", "acceptance", "timeout", "unavailable", "process")
                        else [validation_name]
                    )
                )
                if fault == "missing-native":
                    retained[downloads[-1]].pop(record.targets[-1].runtime.name)
                observations = (
                    [123, 123, 456, 456]
                    if fault in ("none", "missing-native")
                    else [123]
                    if fault == "source-only"
                    else [123, 123]
                )

                def observe_artifacts(
                    route: str, stage: candidate.candidate.ObservationStage
                ) -> object:
                    self.assertEqual(candidate.candidate.ObservationStage.RUN_ARTIFACTS, stage)
                    run_id = observations.pop(0)
                    self.assertEqual(
                        f"repos/amichne/kast/actions/runs/{run_id}/artifacts?per_page=100", route
                    )
                    names = [validation_name, ci_name] if run_id == 123 else list(retained)[2:]
                    return asdict(
                        Artifacts(
                            [
                                Artifact(name, fault == "expired" and name == ci_name)
                                for name in names
                            ],
                            len(names),
                        )
                    )

                def download(
                    arguments: list[str], *, check: bool, timeout: int, capture_output: bool = False
                ) -> subprocess.CompletedProcess[bytes]:
                    name = downloads.pop(0)
                    self.assertEqual(
                        [
                            "gh",
                            "run",
                            "download",
                            "123" if name in (validation_name, ci_name) else "456",
                            "--repo",
                            "amichne/kast",
                            "--name",
                            name,
                            "--dir",
                        ],
                        arguments[:-1],
                    )
                    self.assertEqual(
                        (False, 180 if name == validation_name else 600, name != validation_name),
                        (check, timeout, capture_output),
                    )
                    if name == ci_name:
                        if fault == "timeout":
                            raise subprocess.TimeoutExpired(arguments, timeout)
                        if fault == "unavailable":
                            raise OSError("private adapter detail")
                        if fault == "process":
                            return subprocess.CompletedProcess(arguments, 1, b"", b"private detail")
                    for filename, raw in retained[name].items():
                        path = Path(arguments[-1]) / filename
                        path.parent.mkdir(parents=True, exist_ok=True)
                        _ = path.write_bytes(raw)
                    return subprocess.CompletedProcess(arguments, 0, b"", b"")

                runs = [
                    Run(),
                    replace(
                        Run(), id=456, run_attempt=2, path=".github/workflows/composed-linux.yml"
                    ),
                ]
                expected_runs = [123] if fault == "source-only" else [123, 456, 456]

                def observe_run(producer: product.ProductProducer) -> object:
                    self.assertEqual(expected_runs.pop(0), producer.runId)
                    return asdict(runs[0 if producer.runId == 123 else 1])

                evidence = io.StringIO()
                with (
                    redirect_stderr(evidence),
                    patch.object(candidate.candidate, "tree", return_value="b" * 40) as tree,
                    patch.object(candidate.candidate, "observe", side_effect=observe_artifacts),
                    patch.object(candidate.subprocess, "run", side_effect=download),
                ):
                    result = candidate.admit(directory, observe_run)
                signals = [json.loads(line) for line in evidence.getvalue().splitlines()]
                expected_outcomes = {
                    "none": ["OBSERVED"] * 3,
                    "timeout": ["TIMED_OUT"],
                    "unavailable": ["UNAVAILABLE"],
                    "process": ["PROCESS_FAILED"],
                }
                if fault in expected_outcomes:
                    self.assertEqual(
                        [
                            {
                                "stage": "RETAINED_DOWNLOAD",
                                "outcome": outcome,
                                "attempt": 1,
                                "httpStatus": None,
                            }
                            for outcome in expected_outcomes[fault]
                        ],
                        signals,
                    )
                if fault == "source-only":
                    tree.assert_not_called()
                else:
                    tree.assert_called_once_with("amichne/kast", "a" * 40)
                self.assertEqual([], observations)
                self.assertEqual([], downloads)
                self.assertEqual([], expected_runs)
                self.assertEqual(
                    record
                    if fault == "none"
                    else (
                        candidate.candidate.Failure.INVALID_RECORD
                        if fault == "expired"
                        else candidate.candidate.Failure.SOURCE_NOT_QUALIFIED
                        if fault == "source-only"
                        else candidate.candidate.Failure.DOWNLOAD_FAILED
                        if fault in ("timeout", "unavailable", "process")
                        else candidate.candidate.Failure.PAYLOAD_MISMATCH
                    ),
                    result,
                )

        for fault in (
            "none",
            "toolchain",
            "acceptance",
            "expired",
            "missing-native",
            "source-only",
            "timeout",
            "unavailable",
            "process",
        ):
            run_case(fault)

    def test_stable_publication_retry_reads_exact_inventory_without_catalog_or_build_effects(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            accepted_fixture(directory, record)
            prepared = publisher.prepare_stable(
                directory, "1.2.3", product.file_digest(directory / "build-record.json"), NOTES
            )
            assert isinstance(prepared, publisher.PreparedPublication)
            assets = tuple(
                RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
                for asset in prepared.assets
            )
            document = Release("v1.2.3", "a" * 40, assets, prerelease=False)
            script = Script(
                *discovery(document),
                *inspection(document),
                tag_target(document.tag_name, published=True),
            )
            result = publisher.publish(
                prepared, publisher.RemotePublisher("amichne/kast", prepared.build, script.run)
            )
            self.assertEqual(catalog.CommitResult.UNCHANGED, result)
            script.consumed()

    def test_resumed_stable_draft_is_published_with_its_reviewed_notes(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            accepted_fixture(directory, record)
            prepared = publisher.prepare_stable(
                directory, "1.2.3", product.file_digest(directory / "build-record.json"), NOTES
            )
            assert isinstance(prepared, publisher.PreparedPublication)
            assets = tuple(
                RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
                for asset in prepared.assets
            )
            # An interrupted earlier promotion left a complete draft without the notes.
            draft = Release("v1.2.3", "a" * 40, assets, draft=True, prerelease=False, body="")
            published = replace(draft, draft=False)
            script = Script(
                *discovery(draft),
                *inspection(draft),
                tag_target(draft.tag_name, published=True),
                Step("PATCH", f"releases/{draft.id}", response(published)),
                *inspection(published),
                tag_target(draft.tag_name, published=True),
            )
            remote = publisher.RemotePublisher("amichne/kast", prepared.build, script.run)
            self.assertNotIsInstance(remote.release(prepared), catalog.Failure)
            script.consumed()
            name, body = publisher.release_text(prepared)
            patches = [value for arguments, value in script.requests if arguments[4] == "PATCH"]
            self.assertEqual(
                [{"name": name, "body": body, "make_latest": "true", "draft": False}], patches
            )

    def test_stable_release_never_creates_its_own_tag(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            accepted_fixture(directory, record)
            prepared = publisher.prepare_stable(
                directory, "1.2.3", product.file_digest(directory / "build-record.json"), NOTES
            )
            assert isinstance(prepared, publisher.PreparedPublication)
            assets = tuple(
                RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
                for asset in prepared.assets
            )
            draft = Release("v1.2.3", "a" * 40, assets, draft=True, prerelease=False)
            for steps in (
                (*discovery(), tag_target("v1.2.3")),
                (*discovery(draft), *inspection(draft), tag_target("v1.2.3")),
            ):
                with self.subTest(steps=len(steps)):
                    script = Script(*steps)
                    remote = publisher.RemotePublisher("amichne/kast", prepared.build, script.run)
                    self.assertEqual(catalog.Failure.RELEASE_TAG_ABSENT, remote.release(prepared))
                    script.consumed()

    def test_stable_release_uses_the_tag_that_a_maintainer_pushed(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            accepted_fixture(directory, record)
            prepared = publisher.prepare_stable(
                directory, "1.2.3", product.file_digest(directory / "build-record.json"), NOTES
            )
            assert isinstance(prepared, publisher.PreparedPublication)
            assets = tuple(
                RemoteAsset(asset.source.name, f"sha256:{asset.sha256}", asset.bytes)
                for asset in prepared.assets
            )
            complete = Release("v1.2.3", "a" * 40, assets, draft=True, prerelease=False)
            published = replace(complete, draft=False)
            tag = tag_target("v1.2.3", published=True)
            script = Script(
                *discovery(),
                tag,
                Step("POST", "releases", response(complete, 201)),
                *inspection(complete),
                tag,
                Step("PATCH", f"releases/{complete.id}", response(published)),
                *inspection(published),
                tag,
            )
            remote = publisher.RemotePublisher("amichne/kast", prepared.build, script.run)
            self.assertIsInstance(remote.release(prepared), publisher.PublishedRelease)
            script.consumed()

    def test_asset_fetch_retries_bytes_that_differ_from_the_record(self) -> None:
        body = b"recorded archive"
        asset = product.ProductAsset("asset.zip", hashlib.sha256(body).hexdigest(), len(body))
        rejection = product.TransferFailure.UNAVAILABLE
        mismatch = candidate.candidate.Failure.PAYLOAD_MISMATCH
        failed = candidate.candidate.Failure.DOWNLOAD_FAILED
        cases: tuple[tuple[tuple[TransferStep, ...], object], ...] = (
            ((body,), body),
            ((body[:4], rejection, body), body),
            ((body[:4], body[:4], body[:4]), mismatch),
            ((body[:4], body[:4], rejection), failed),
        )
        for steps, expected in cases:
            with self.subTest(steps=steps), tempfile.TemporaryDirectory() as temporary:
                destination = Path(temporary) / asset.name
                source = ScriptedTransfers(steps)
                result = candidate.fetch_asset("https://e.test/a", destination, asset, source)
                self.assertEqual((), source.steps)
                self.assertEqual(
                    expected,
                    destination.read_bytes()
                    if isinstance(result, product.DownloadedFile)
                    else result,
                )

    def test_a_public_release_supplies_the_baseline_that_its_digest_names(self) -> None:
        failure = candidate.candidate.Failure
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            sealed = root / "sealed"
            record = fixture(sealed)
            accepted_fixture(sealed, record)
            digest = product.file_digest(sealed / "build-record.json")
            source = RetainedRelease("v1.2.3", sealed)
            fetched = root / "fetched"
            self.assertEqual(record, candidate.fetch_baseline("v1.2.3", digest, fetched, source))
            self.assertEqual(
                {path.name for path in (sealed / "payload").iterdir()},
                {path.name for path in (fetched / "payload").iterdir()},
            )
            # A developer release must name its version; a public tag never does.
            rejected = (
                ("v1.2.3", "0" * 64, failure.PAYLOAD_MISMATCH),
                ("v1.2.4", digest, failure.DOWNLOAD_FAILED),
                ("developer-v0.0.123", digest, failure.INVALID_IDENTITY),
                ("1.2.3", digest, failure.INVALID_IDENTITY),
            )
            for tag, expected, result in rejected:
                with self.subTest(tag=tag, digest=expected):
                    self.assertEqual(
                        result, candidate.fetch_baseline(tag, expected, root / "none", source)
                    )
                    self.assertFalse((root / "none").exists())
            self.assertEqual(
                failure.INVALID_IDENTITY,
                candidate.fetch_release("v1.2.3", digest, root / "none", source),
            )
            self.assertEqual(
                failure.INVALID_IDENTITY,
                candidate.fetch_baseline("v1.2.3", digest, fetched, source),
            )

    def test_catalog_preserves_complete_targets(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary) / "candidate"
            record = fixture(directory)
            entry = catalog.ProductBuild(
                "a" * 40,
                "developer-v0.0.123",
                record,
                product.file_digest(directory / "build-record.json"),
            )
            document = catalog.Catalog(2, (entry,))
            self.assertEqual(document, catalog.decode(catalog.encode(document)))
            self.assertEqual(document, catalog.merge(catalog.Catalog(2, ()), entry, ("a" * 40,)))
            self.assertFalse(catalog.valid(replace(entry, mainRevision="c" * 40)))


if __name__ == "__main__":
    unittest.main()
