from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

import directory_toolchains as contract
from directory_toolchains import Failure, Toolchain

DECLARED = {
    "engine": Toolchain.GRADLE,
    "control-go": Toolchain.GO,
    "release": Toolchain.PYTHON,
    "docs": Toolchain.SUPPORT,
}
ADMITTED = (
    "README.md",
    "build.gradle.kts",
    "engine/relation/build.gradle.kts",
    "engine/relation/src/main/kotlin/Relation.kt",
    "control-go/go.mod",
    "control-go/cmd/kast/main.go",
    "control-go/check",
    "release/pyproject.toml",
    "release/assemble.py",
    "docs/tooling/pyproject.toml",
    "docs/samples/Sample.kt",
)


def found(*paths: str, without: str | None = None) -> set[tuple[Failure, str]]:
    tracked = tuple(path for path in ADMITTED if path != without) + paths
    return {(item.failure, item.location) for item in contract.violations(tracked, DECLARED)}


class DirectoryToolchainsTest(unittest.TestCase):
    def test_each_directory_with_its_own_toolchain_is_admitted(self) -> None:
        self.assertEqual(set(), found())

    def test_a_new_top_level_directory_needs_a_declaration(self) -> None:
        self.assertEqual({(Failure.UNDECLARED_DIRECTORY, "frontend")}, found("frontend/notes.md", "frontend/check"))

    def test_a_declared_directory_without_tracked_files_is_rejected(self) -> None:
        self.assertEqual(
            {(Failure.ABSENT_DIRECTORY, "control-go")},
            {
                (item.failure, item.location)
                for item in contract.violations(
                    tuple(path for path in ADMITTED if not path.startswith("control-go/")), DECLARED
                )
            },
        )

    def test_a_declared_toolchain_needs_its_build_file(self) -> None:
        for path, directory in (
            ("engine/relation/build.gradle.kts", "engine"),
            ("control-go/go.mod", "control-go"),
            ("release/pyproject.toml", "release"),
        ):
            with self.subTest(path):
                self.assertEqual({(Failure.ABSENT_BUILD, directory)}, found(without=path))

    def test_a_second_toolchain_is_rejected_by_its_build_file_or_source(self) -> None:
        for path in (
            "engine/tool/go.mod",
            "engine/tool/main.go",
            "engine/tool/pyproject.toml",
            "control-go/build.gradle.kts",
            "control-go/settings.gradle",
            "control-go/src/Main.kt",
            "control-go/src/Main.java",
            "release/go.work",
            "release/src/Main.kt",
        ):
            with self.subTest(path):
                self.assertEqual({(Failure.FOREIGN_TOOLCHAIN, path)}, found(path))

    def test_the_checkout_declares_one_go_owner(self) -> None:
        owners = [name for name, tool in contract.DIRECTORIES.items() if tool is Toolchain.GO]
        self.assertEqual(["control-go"], owners)

    def test_nested_modules_and_workspaces_cannot_hide_packages_from_the_go_gate(self) -> None:
        for path in ("control-go/go.work", "control-go/internal/extra/go.mod", "control-go/nested/go.work"):
            with self.subTest(path=path):
                self.assertEqual({(Failure.UNEXPECTED_GO_BUILD, path)}, found(path))

    def test_go_has_no_support_exception(self) -> None:
        for path in ("docs/tooling/go.mod", "docs/samples/main.go"):
            with self.subTest(path):
                self.assertEqual({(Failure.FOREIGN_TOOLCHAIN, path)}, found(path))

    def test_go_at_the_repository_root_is_rejected(self) -> None:
        for path in ("go.mod", "go.work", "main.go"):
            with self.subTest(path):
                self.assertEqual({(Failure.FOREIGN_TOOLCHAIN, path)}, found(path))

    def test_python_scripts_are_tools_of_any_directory(self) -> None:
        self.assertEqual(set(), found("control-go/acceptance.py", "engine/release/record.py"))

    def test_the_repository_is_admitted(self) -> None:
        self.assertEqual([], contract.violations(contract.tracked(), contract.DIRECTORIES))


if __name__ == "__main__":
    unittest.main()
