"""Complete product records retain target-local evidence, not platform promises."""

import hashlib
import json
import unittest
from dataclasses import asdict, replace
from pathlib import Path

try:
    import managed_release as release
except ModuleNotFoundError as missing:
    raise SystemExit(
        f"{Path(__file__).name}: module {missing.name} is unavailable; run "
        f"mise run suite packaging/tests/{Path(__file__).name}"
    ) from missing


def encoded(record: release.LocalProductRecord) -> bytes:
    return json.dumps(asdict(record)).encode()


def product() -> release.ProductRecord:
    targets = tuple(
        release.ProductTarget(
            target,
            release.ProductInputs("1" * 64, "2" * 64, "3" * 64, "4" * 64),
            release.ProductAsset(f"kast-composed-setup-v0.0.123-{target}.tar.gz", "5" * 64, 17),
            release.ProductAsset(f"kast-runtime-v0.0.123-{target}.zip", "6" * 64, 19),
            release.NativeQualification(
                release.ProductAsset(f"qualification-{target}.json", "7" * 64, 23),
                release.ProductProducer(456, 2, ".github/workflows/composed-linux.yml"),
                "5" * 64,
                "6" * 64,
                "8" * 64,
            ),
        )
        for target in ("linux-x86_64", "macos-aarch64")
    )
    return release.ProductRecord(
        2,
        "amichne/kast",
        "a" * 40,
        "b" * 40,
        "0.0.123",
        release.ProductProducer(123, 1, ".github/workflows/ci.yml"),
        targets,
    )


class Source:
    def __init__(self, values: dict[str, bytes]):
        self.values = values
        self.calls: list[str] = []

    def read(self, url: str, limit: int) -> bytes | release.TransferFailure:
        self.calls.append(url)
        value = self.values.get(url)
        if value is None:
            return release.TransferFailure.NOT_FOUND
        assert len(value) <= limit
        return value

    def download(
        self, url: str, destination: Path, limit: int
    ) -> release.DownloadedFile | release.TransferFailure:
        value = self.read(url, limit)
        if isinstance(value, release.TransferFailure):
            return value
        with destination.open("xb") as output:
            _ = output.write(value)
        return release.DownloadedFile(destination, hashlib.sha256(value).hexdigest(), len(value))


class ProductRecordTest(unittest.TestCase):
    def test_complete_record_has_target_local_artifacts_and_native_evidence(self) -> None:
        record = product()
        raw = json.dumps(asdict(record)).encode()
        self.assertEqual(record, release.decode_product_record(raw))
        wire = json.loads(raw)
        self.assertEqual(
            {
                "schemaVersion",
                "repository",
                "sourceRevision",
                "sourceTree",
                "version",
                "producer",
                "targets",
            },
            set(wire),
        )
        self.assertNotIn("platformTargets", wire)
        self.assertEqual("NATIVE", wire["targets"][0]["qualification"]["kind"])
        self.assertEqual("COMPLETE", wire["targets"][0]["qualification"]["outcome"])

    def test_local_records_require_one_native_target_and_never_enter_release_admission(
        self,
    ) -> None:
        published = product()
        for target in published.targets:
            native = replace(
                target,
                qualification=replace(
                    target.qualification, producer=release.LocalProductProducer()
                ),
            )
            local = release.LocalProductRecord(
                4,
                published.repository,
                published.sourceRevision,
                published.sourceTree,
                published.version,
                release.LocalProductProducer(),
                (native,),
            )
            raw = encoded(local)
            self.assertEqual(local, release.decode_installed_product_record(raw))
            self.assertEqual(release.Failure.ARTIFACT_INVALID, release.decode_product_record(raw))
            for invalid in (
                replace(local, schemaVersion=2),
                replace(local, targets=()),
                replace(local, targets=(native, native)),
                replace(local, targets=(target,)),
                replace(local, targets=(replace(native, target="linux-aarch64"),)),
                replace(
                    local,
                    targets=(
                        replace(
                            native, qualification=replace(native.qualification, outcome="NOT_RUN")
                        ),
                    ),
                ),
            ):
                with self.subTest(target=target.target, invalid=invalid):
                    self.assertEqual(
                        release.Failure.ARTIFACT_INVALID,
                        release.decode_installed_product_record(encoded(invalid)),
                    )

    def test_missing_duplicate_unsupported_runtime_mismatch_and_scripted_evidence_reject(
        self,
    ) -> None:
        original = product()
        target = original.targets[0]
        for targets in (
            original.targets[:1],
            (target, target),
            (replace(target, target="linux-aarch64"), original.targets[1]),
            (
                replace(target, runtime=replace(target.runtime, sha256="9" * 64)),
                original.targets[1],
            ),
            (
                replace(target, qualification=replace(target.qualification, kind="SCRIPTED")),
                original.targets[1],
            ),
            (
                replace(target, qualification=replace(target.qualification, outcome="NOT_RUN")),
                original.targets[1],
            ),
        ):
            with self.subTest(targets=targets):
                self.assertEqual(
                    release.Failure.ARTIFACT_INVALID,
                    release.decode_product_record(
                        json.dumps(asdict(replace(original, targets=targets))).encode()
                    ),
                )

    def test_unknown_fields_duplicates_boolean_attempt_and_foreign_workflow_reject(self) -> None:
        raw = json.dumps(asdict(product())).encode()
        for invalid in (
            raw.replace(b'"runAttempt": 1', b'"runAttempt": true'),
            raw.replace(b'"schemaVersion": 2', b'"schemaVersion": 2, "schemaVersion": 2'),
            raw.replace(b'"producer":', b'"unknown": 1, "producer":', 1),
            raw.replace(b"composed-linux.yml", b"untrusted.yml"),
        ):
            with self.subTest(raw=invalid):
                self.assertEqual(
                    release.Failure.ARTIFACT_INVALID, release.decode_product_record(invalid)
                )

    def test_public_version_maps_to_embedded_version_without_substitution(
        self,
    ) -> None:
        raw = json.dumps(asdict(product())).encode()
        digest = hashlib.sha256(raw).hexdigest()
        base = f"{release.RELEASE_URL}/v1.2.3"
        source = Source(
            {
                f"{base}/release-mapping.json": json.dumps(
                    asdict(release.ReleaseMapping(1, "1.2.3", digest))
                ).encode(),
                f"{base}/build-record.json": raw,
            }
        )
        selection = release.StableSelection("1.2.3", "v1.2.3", release.StablePolicy.PIN)
        selected = release.resolve_product_mapping(selection, source)
        assert isinstance(selected, release.ProductSelection)
        self.assertEqual("0.0.123", selected.version)
        self.assertEqual("1.2.3", selected.publicVersion)
        self.assertTrue(all(url.startswith(base) for url in source.calls))


if __name__ == "__main__":
    _ = unittest.main()
