"""Retired entry points and Control admission bounds."""

import os
import re
import unittest
from pathlib import Path

try:
    import managed_release as release
except ModuleNotFoundError as missing:
    raise SystemExit(
        f"{Path(__file__).name}: module {missing.name} is unavailable; run "
        f"mise run suite packaging/tests/{Path(__file__).name}"
    ) from missing

ROOT = Path(__file__).resolve().parents[2]
ROOT_BUILD = ROOT / "build.gradle.kts"
CONTROL_LIMITS = (
    ROOT
    / "kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract"
    / "ControlDistributionLimits.kt"
)


class InstallerRetirementTest(unittest.TestCase):
    def test_obsolete_entry_points_cannot_be_reintroduced(self) -> None:
        for name in ("install-legacy.sh", "install-local.sh", "install-checkout.sh"):
            with self.subTest(name=name):
                self.assertFalse(os.path.lexists(ROOT / "packaging" / name))


class ControlDistributionLimitTest(unittest.TestCase):
    def test_admission_build_and_archive_entry_limits_are_identical(self) -> None:
        sources = (
            (ROOT_BUILD, r"controlDistributionMaximumEntries\s*=\s*([0-9_]+)"),
            (CONTROL_LIMITS, r"maximumEntryCount:\s*Int\s*=\s*([0-9_]+)"),
        )
        self.assertEqual(16_384, release.MAXIMUM_ENTRIES)
        for path, pattern in sources:
            match = re.search(pattern, path.read_text())
            self.assertIsNotNone(match, path)
            assert match is not None
            self.assertEqual(16_384, int(match.group(1).replace("_", "")))

    def test_admission_and_kotlin_payload_byte_limits_are_identical(self) -> None:
        self.assertEqual(1_073_741_824, release.MAXIMUM_PAYLOAD_BYTES)
        self.assertRegex(
            CONTROL_LIMITS.read_text(),
            r"maximumPayloadBytes:\s*Long\s*=\s*1_073_741_824L",
        )


if __name__ == "__main__":
    _ = unittest.main()
