"""Scripted orchestration tests; they never download, install, or start a Host."""

from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import local_acceptance as local
import product_acceptance as acceptance

PIN = local.inputs.decode(
    json.dumps(
        {
            "schemaVersion": 1,
            "runId": 45714938504,
            "runAttempt": 2,
            "revision": "e" * 40,
            "recordSha256": "d" * 64,
            "platformBuild": "262.10315.125",
        }
    )
)


def observation() -> acceptance.LocalPartObservation:
    return acceptance.LocalPartObservation(
        acceptance.Part.FRESH,
        "c" * 64,
        "a" * 40,
        "macos-aarch64",
        "8" * 64,
        "d" * 64,
        "e" * 40,
        "1" * 64,
        "2" * 64,
        "3" * 64,
        acceptance.PART_CASES[acceptance.Part.FRESH],
    )


class LocalAcceptanceTest(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()

    def test_only_the_targets_ci_exercises_are_native_targets(self) -> None:
        self.assertEqual("macos-aarch64", local.native_target("Darwin", "arm64"))
        self.assertEqual("linux-x86_64", local.native_target("Linux", "x86_64"))
        for system, machine in (("Darwin", "x86_64"), ("Linux", "aarch64"), ("Windows", "AMD64")):
            with (
                self.subTest(system=system, machine=machine),
                self.assertRaises(local.Rejected) as raised,
            ):
                _ = local.native_target(system, machine)
            self.assertEqual(local.Failure.UNSUPPORTED_PLATFORM, raised.exception.failure)

    def test_the_gradle_home_is_discovered_as_gradle_does_and_never_created(self) -> None:
        home, selected, configured = (self.root / name for name in ("home", "chosen", "env"))
        for path in (home / ".gradle", selected, configured):
            path.mkdir(parents=True)
        environment = {"GRADLE_USER_HOME": str(configured)}
        self.assertEqual(selected, local.gradle_user_home(selected, environment, home))
        self.assertEqual(configured, local.gradle_user_home(None, environment, home))
        self.assertEqual(home / ".gradle", local.gradle_user_home(None, {}, home))
        self.assertEqual(
            home / ".gradle", local.gradle_user_home(None, {"GRADLE_USER_HOME": ""}, home)
        )
        missing = self.root / "missing"
        cases: tuple[tuple[Path | None, dict[str, str]], ...] = (
            (missing, {}),
            (None, {"GRADLE_USER_HOME": str(missing)}),
        )
        for arguments in cases:
            with self.subTest(arguments=arguments), self.assertRaises(local.Rejected) as raised:
                _ = local.gradle_user_home(arguments[0], arguments[1], home)
            self.assertEqual(local.Failure.GRADLE_HOME_UNAVAILABLE, raised.exception.failure)
            self.assertFalse(missing.exists())

    def test_the_baseline_artifact_is_the_one_the_pinned_attempt_uploaded(self) -> None:
        self.assertEqual("ci-product-candidate-" + "e" * 40 + "-2", local.artifact_name(PIN))

    def test_a_supplied_or_cached_baseline_is_never_downloaded_again(self) -> None:
        def no_download(run_id: int, name: str, destination: Path) -> None:
            raise AssertionError("unexpected download")

        supplied = self.root / "copy"
        supplied.mkdir()
        cache = self.root / "cache"
        self.assertEqual(supplied, local.obtain_baseline(PIN, supplied, cache, no_download))
        self.assertFalse(cache.exists())
        with self.assertRaises(local.Rejected) as raised:
            _ = local.obtain_baseline(PIN, self.root / "absent", cache, no_download)
        self.assertEqual(local.Failure.BASELINE_UNAVAILABLE, raised.exception.failure)
        (cache / PIN.record_sha256).mkdir(parents=True)
        self.assertEqual(
            cache / PIN.record_sha256, local.obtain_baseline(PIN, None, cache, no_download)
        )

    def test_one_download_fills_the_cache_and_a_failed_one_leaves_nothing(self) -> None:
        cache = self.root / "cache"
        calls: list[tuple[int, str]] = []

        def download(run_id: int, name: str, destination: Path) -> None:
            calls.append((run_id, name))
            _ = (destination / "build-record.json").write_text("{}")

        retained = local.obtain_baseline(PIN, None, cache, download)
        self.assertEqual(cache / PIN.record_sha256, retained)
        self.assertEqual([(45714938504, local.artifact_name(PIN))], calls)
        self.assertEqual(["build-record.json"], [path.name for path in retained.iterdir()])

        other = self.root / "other"

        def failed(run_id: int, name: str, destination: Path) -> None:
            _ = (destination / "partial").write_text("partial")
            raise local.Rejected(local.Failure.BASELINE_UNAVAILABLE, name)

        with self.assertRaises(local.Rejected):
            _ = local.obtain_baseline(PIN, None, other, failed)
        self.assertEqual([], list(other.iterdir()))

    def request(self) -> local.Request:
        return local.Request(
            acceptance.Part.FRESH,
            self.root / "candidate",
            self.root / "gradle",
            self.root / "run",
            "macos-aarch64",
        )

    def test_the_part_runs_only_after_admission_and_records_a_local_observation(self) -> None:
        request, baseline = self.request(), self.root / "baseline"
        events: list[str] = []

        def admit(pin: local.inputs.BaselinePin, target: str, path: Path, build: Path) -> None:
            self.assertEqual((PIN, "macos-aarch64", baseline), (pin, target, path))
            events.append("admit")
            for name in ("private-python.tar.gz", "defusedxml.whl"):
                _ = (build / name).write_bytes(b"pinned")

        def execute(*arguments: object) -> acceptance.LocalPartObservation:
            events.append("execute")
            self.assertEqual(
                (
                    request.candidate,
                    baseline,
                    request.output / "inputs/private-python.tar.gz",
                    request.output / "inputs/defusedxml.whl",
                    request.output / "evidence",
                    "macos-aarch64",
                    acceptance.Part.FRESH,
                    request.gradle_user_home,
                ),
                arguments,
            )
            return observation()

        encoded = local.run(request, PIN, baseline, admit, execute)
        self.assertEqual(["admit", "execute"], events)
        self.assertEqual(acceptance.encode(observation()), encoded)
        self.assertEqual(encoded, (request.output / "observation.json").read_bytes())
        self.assertEqual(
            ("LOCAL_SINGLE_TARGET_OBSERVATION", "NOT_ESTABLISHED"),
            (json.loads(encoded)["qualificationStage"], json.loads(encoded)["qualification"]),
        )
        self.assertFalse((request.output / "inputs").exists())
        with self.assertRaises(local.Rejected) as raised:
            _ = local.run(request, PIN, baseline, admit, execute)
        self.assertEqual(local.Failure.OUTPUT_EXISTS, raised.exception.failure)

    def test_rejected_inputs_never_run_the_part(self) -> None:
        def admit(pin: local.inputs.BaselinePin, target: str, path: Path, build: Path) -> None:
            raise local.inputs.Rejected(local.inputs.Failure.BASELINE_REJECTED, "WRONG_PRODUCER")

        def execute(*_: object) -> acceptance.LocalPartObservation:
            raise AssertionError("part ran without admitted inputs")

        request = self.request()
        with self.assertRaises(local.Rejected) as raised:
            _ = local.run(request, PIN, self.root / "baseline", admit, execute)
        self.assertEqual(local.Failure.INPUTS_REJECTED, raised.exception.failure)
        self.assertIn("WRONG_PRODUCER", str(raised.exception))
        self.assertFalse((request.output / "observation.json").exists())

    def test_a_failed_part_names_its_evidence_and_records_no_observation(self) -> None:
        def admit(pin: local.inputs.BaselinePin, target: str, path: Path, build: Path) -> None:
            pass

        def execute(*_: object) -> acceptance.LocalPartObservation:
            failure = ValueError("native product installation rejected")
            failure.add_note("retained /work: 1 processes still run from it")
            raise failure

        request = self.request()
        with self.assertRaises(local.Rejected) as raised:
            _ = local.run(request, PIN, self.root / "baseline", admit, execute)
        self.assertEqual(local.Failure.PART_REJECTED, raised.exception.failure)
        self.assertIn("native product installation rejected", str(raised.exception))
        self.assertIn("1 processes still run from it", str(raised.exception))
        self.assertIn(str(request.output), str(raised.exception))
        self.assertFalse((request.output / "observation.json").exists())
        self.assertFalse((request.output / "inputs").exists())


if __name__ == "__main__":
    _ = unittest.main()
