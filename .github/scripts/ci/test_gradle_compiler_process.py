"""Each Gradle build compiles Kotlin inside its daemon, so one heap limit covers the whole build.

A build reads this property from its own root only. Without it, an included build starts a Kotlin daemon
that takes the heap limit of the Gradle daemon as a second limit.
"""

import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
IN_PROCESS = "kotlin.compiler.execution.strategy=in-process"
# Fixtures and experiments hold the builds of a user's project.
FOREIGN = ("fixtures", "experiments")


def build_roots() -> list[Path]:
    """The directory of each tracked settings script of the repository's own build."""
    tracked = subprocess.run(
        ["git", "ls-files", "--", "settings.gradle.kts", "*/settings.gradle.kts"],
        cwd=ROOT,
        text=True,
        capture_output=True,
        check=True,
    ).stdout.splitlines()
    return [ROOT / script.parent for script in map(Path, tracked) if script.parts[0] not in FOREIGN]


class GradleCompilerProcessTest(unittest.TestCase):
    def test_the_inventory_finds_the_root_build_and_its_included_builds(self):
        names = {root.relative_to(ROOT).as_posix() for root in build_roots()}
        self.assertLessEqual({".", "build-logic", "build-logic/kotlin-rules", "buildSrc"}, names)

    def test_every_build_compiles_kotlin_in_the_gradle_daemon(self):
        for root in build_roots():
            with self.subTest(build=root.relative_to(ROOT).as_posix()):
                properties = root / "gradle.properties"
                self.assertTrue(properties.is_file(), f"{properties} is missing")
                self.assertIn(IN_PROCESS, properties.read_text().splitlines())


if __name__ == "__main__":
    unittest.main()
