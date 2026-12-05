from __future__ import annotations

import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

import acceptance_inputs as inputs

VALID = {
    "schemaVersion": 1,
    "runId": 43372523369,
    "runAttempt": 1,
    "revision": "f" * 40,
    "recordSha256": "a" * 64,
    "platformBuild": "262.10315.125",
}


def runtime(directory: Path, name: str, manifest: object) -> str:
    with zipfile.ZipFile(directory / name, "w") as archive:
        archive.writestr("manifest.json", json.dumps(manifest))
        archive.writestr("components/plugins/kast-ide-hosted/lib/host.jar", b"host")
    return name


class AcceptanceInputsTest(unittest.TestCase):
    def test_checked_in_pin_decodes(self) -> None:
        pin = inputs.read_pin()
        self.assertGreater(pin.run_id, 0)
        self.assertEqual(40, len(pin.revision))

    def test_valid_pin_projects_exact_outputs(self) -> None:
        pin = inputs.decode(json.dumps(VALID))
        self.assertEqual(
            {"run_id": "43372523369", "run_attempt": "1", "revision": "f" * 40, "record_sha256": "a" * 64},
            pin.outputs(),
        )

    def test_github_output_receives_one_line_per_field(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            destination = Path(temporary) / "output"
            inputs.write_outputs(inputs.decode(json.dumps(VALID)), destination)
            self.assertEqual(
                ["run_id=43372523369", "run_attempt=1", f"revision={'f' * 40}", f"record_sha256={'a' * 64}"],
                destination.read_text().splitlines(),
            )

    def test_malformed_pins_reject_with_pin_invalid(self) -> None:
        cases = {
            "missing field": {key: value for key, value in VALID.items() if key != "recordSha256"},
            "extra field": VALID | {"note": "x"},
            "schema version": VALID | {"schemaVersion": 2},
            "zero run": VALID | {"runId": 0},
            "boolean attempt": VALID | {"runAttempt": True},
            "short revision": VALID | {"revision": "abc"},
            "uppercase digest": VALID | {"recordSha256": "A" * 64},
            "missing platform build": {key: value for key, value in VALID.items() if key != "platformBuild"},
            "bare platform line": VALID | {"platformBuild": "262"},
            "numeric platform build": VALID | {"platformBuild": 262.1},
        }
        for name, document in cases.items():
            with self.subTest(name), self.assertRaises(inputs.Rejected) as raised:
                inputs.decode(json.dumps(document))
            self.assertIs(inputs.Failure.PIN_INVALID, raised.exception.failure)

    def test_every_baseline_runtime_must_record_the_pinned_platform_build(self) -> None:
        pin = inputs.decode(json.dumps(VALID))
        with tempfile.TemporaryDirectory() as temporary:
            payload = Path(temporary)
            pinned = {"kind": "KAST_RUNTIME_V1", "platformBuild": "262.10315.125"}
            names = (runtime(payload, "linux.zip", pinned), runtime(payload, "macos.zip", pinned))
            inputs.admit_platform_build(pin, payload, names)
            other = runtime(payload, "other.zip", pinned | {"platformBuild": "263.8311.190"})
            absent = runtime(payload, "absent.zip", {"kind": "KAST_RUNTIME_V1"})
            with zipfile.ZipFile(payload / "bare.zip", "w") as archive:
                archive.writestr("host.jar", b"host")
            (payload / "corrupt.zip").write_bytes(b"not a zip")
            for rejected in ((names[0], other), (absent,), ("bare.zip",), ("corrupt.zip",), ("missing.zip",), ()):
                with self.subTest(rejected), self.assertRaises(inputs.Rejected) as raised:
                    inputs.admit_platform_build(pin, payload, rejected)
                self.assertIs(inputs.Failure.BASELINE_REJECTED, raised.exception.failure)

    def test_non_json_rejects_with_pin_invalid(self) -> None:
        with self.assertRaises(inputs.Rejected) as raised:
            inputs.decode("not json")
        self.assertIs(inputs.Failure.PIN_INVALID, raised.exception.failure)

    def test_missing_pin_rejects_with_pin_unreadable(self) -> None:
        with self.assertRaises(inputs.Rejected) as raised:
            inputs.read_pin(Path("/nonexistent/acceptance-baseline.json"))
        self.assertIs(inputs.Failure.PIN_UNREADABLE, raised.exception.failure)


if __name__ == "__main__":
    unittest.main()
