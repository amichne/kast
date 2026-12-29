"""Prepare real Git inputs without a network, a Gradle build or a Host."""

from __future__ import annotations

import subprocess
import tempfile
import unittest
from pathlib import Path

import output_workspaces as workspaces


def git(root: Path, *args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=root, text=True).strip()


class WorkspaceTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.upstream = self.root / "example"
        self.workspace = self.root / "out" / "sample"
        self.package = self.upstream / "main" / "app"
        self.package.mkdir(parents=True)
        (self.package / "App.kt").write_bytes(b"package app\r\nclass App\r\n")
        (self.package / "Other.java").write_bytes(b"package app; class Other {}")
        (self.package / "stray.gradle.kts").write_bytes(b"error()")
        (self.upstream / "Test.kt").write_bytes(b"class Test")
        (self.upstream / "gradlew").write_bytes(b"exit 1")
        git(self.upstream, "init", "-q")

    def commit(self) -> workspaces.Project:
        git(self.upstream, "-c", "core.autocrlf=false", "add", "-A")
        git(
            self.upstream, "-c", "user.name=test", "-c", "user.email=test@invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-qm", "fixture",
        )
        return workspaces.Project("org/example", git(self.upstream, "rev-parse", "HEAD"), "main")

    def test_uses_only_the_pinned_source_blobs_and_kast_wrapper(self) -> None:
        project = self.commit()
        (self.package / "App.kt").write_bytes(b"class Changed")
        self.commit()
        (self.package / "Stray.java").touch()
        workspaces.stage(project, self.workspace, self.root)
        kotlin = self.workspace / "src/main/kotlin/app/App.kt"
        java = self.workspace / "src/main/java/app/Other.java"
        self.assertEqual(kotlin.read_bytes(), b"package app\r\nclass App\r\n")
        self.assertEqual(java.read_bytes(), b"package app; class Other {}")
        self.assertEqual(list(self.workspace.rglob("*.kt")), [kotlin])
        self.assertEqual(list(self.workspace.rglob("*.java")), [java])
        self.assertFalse(list(self.workspace.rglob("stray.gradle.kts")))
        self.assertEqual((self.workspace / "gradlew").read_bytes(), (workspaces.REPOSITORY / "gradlew").read_bytes())
        self.assertEqual(git(self.workspace, "status", "--porcelain"), "")
        self.assertIn(project.revision, git(self.workspace, "log", "-1", "--format=%s"))
        self.assertEqual(
            git(self.workspace, "rev-parse", "HEAD:src/main/kotlin/app/App.kt"),
            git(self.upstream, "rev-parse", f"{project.revision}:main/app/App.kt"),
        )

    def test_local_sources_require_the_selected_clone(self) -> None:
        with self.assertRaises(FileNotFoundError):
            workspaces.stage(self.commit(), self.workspace, self.root / "missing")

    def test_build_uses_only_the_declared_library(self) -> None:
        base = self.commit()
        project = workspaces.Project(base.repository, base.revision, base.source, ("org.example:thing:1",))
        workspaces.stage(project, self.workspace, self.root)
        self.assertEqual(
            (self.workspace / "build.gradle.kts").read_text().splitlines(),
            [
                'plugins { kotlin("jvm") version "2.5.0" }',
                'repositories { mavenCentral() }',
                'kotlin { jvmToolchain(25) }',
                'dependencies { implementation("org.example:thing:1") }',
            ],
        )

    def test_refuses_a_link_with_a_source_extension(self) -> None:
        (self.package / "Link.kt").symlink_to("../../Test.kt")
        with self.assertRaisesRegex(ValueError, "NOT_REGULAR"):
            workspaces.stage(self.commit(), self.workspace, self.root)

    def test_empty_sources_cannot_give_a_successful_empty_build(self) -> None:
        (self.package / "App.kt").unlink()
        (self.package / "Other.java").unlink()
        with self.assertRaisesRegex(ValueError, "NO_SOURCES"):
            workspaces.stage(self.commit(), self.workspace, self.root)

    def test_fixture_has_its_modules_and_refuses_reuse(self) -> None:
        project = workspaces.PROJECTS["jvm"]
        workspaces.stage(project, self.workspace, None)
        self.assertTrue((self.workspace / "app/build.gradle.kts").is_file())
        self.assertIn("gradle/wrapper/gradle-wrapper.jar", git(self.workspace, "ls-files").splitlines())
        self.assertEqual(git(self.workspace, "status", "--porcelain"), "")
        with self.assertRaises(FileExistsError):
            workspaces.stage(project, self.workspace, None)


if __name__ == "__main__":
    unittest.main()
