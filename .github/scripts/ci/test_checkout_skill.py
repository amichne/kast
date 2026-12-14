"""The checkout projection copies the authored skill exactly, or refuses and leaves the target alone.

The cases use a private directory, since the facts under test are file bytes, modes, and entry kinds.
"""

from __future__ import annotations

import os
import stat
import tempfile
import unittest
from pathlib import Path, PurePosixPath

from checkout_skill import SOURCE, TARGETS, Member, Projected, Refusal, Refused, main, project


class CheckoutSkillTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory(prefix="kast checkout skill ")
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.source = self.root / SOURCE
        self.targets = tuple(self.root / target for target in TARGETS)
        self.target = self.targets[0]
        (self.source / "scripts").mkdir(parents=True)
        _ = (self.source / "SKILL.md").write_bytes(b"---\nname: kast\n---\n\n# Kast\n")
        _ = (self.source / "recipes.md").write_bytes(b"# Recipes\n")
        _ = (self.source / "scripts/kast-recipe").write_bytes(b"#!/bin/sh\n")
        (self.source / "scripts/kast-recipe").chmod(0o755)
        (self.source / "recipes.md").chmod(0o600)

    def mode(self, path: str, target: Path | None = None) -> int:
        return stat.S_IMODE(((target or self.target) / path).stat().st_mode)

    def files(self, target: Path) -> dict[str, bytes]:
        return {path.relative_to(target).as_posix(): path.read_bytes() for path in target.rglob("*") if path.is_file()}

    def test_each_file_is_copied_byte_for_byte_with_its_executable_bit(self) -> None:
        outcome = project(self.root)
        self.assertEqual(Projected((
            Member(PurePosixPath("SKILL.md"), False),
            Member(PurePosixPath("recipes.md"), False),
            Member(PurePosixPath("scripts/kast-recipe"), True),
        )), outcome)
        self.assertEqual([".agents/skills/kast", ".claude/skills/kast"], [str(target) for target in TARGETS])
        expected = {"SKILL.md": b"---\nname: kast\n---\n\n# Kast\n", "recipes.md": b"# Recipes\n",
                    "scripts/kast-recipe": b"#!/bin/sh\n"}
        for target in self.targets:
            with self.subTest(target=target):
                self.assertEqual(expected, self.files(target))
                self.assertEqual(0o755, self.mode("scripts/kast-recipe", target))
                # Git records only 644 and 755, so a private source mode becomes 644.
                self.assertEqual(0o644, self.mode("recipes.md", target))

    def test_a_file_removed_from_the_source_leaves_the_projection(self) -> None:
        for target in self.targets:
            target.mkdir(parents=True)
            _ = (target / "retired.md").write_bytes(b"old\n")
        self.assertIsInstance(project(self.root), Projected)
        for target in self.targets:
            with self.subTest(target=target):
                self.assertEqual({"SKILL.md", "recipes.md", "scripts/kast-recipe"}, set(self.files(target)))

    def test_a_symbolic_link_in_the_source_is_refused_before_any_write(self) -> None:
        os.symlink("recipes.md", self.source / "linked.md")
        self.target.mkdir(parents=True)
        _ = (self.target / "SKILL.md").write_bytes(b"kept\n")
        self.assertEqual(Refused(Refusal.NOT_REGULAR, f"{SOURCE}/linked.md"), project(self.root))
        self.assertEqual(b"kept\n", (self.target / "SKILL.md").read_bytes())

    def test_a_source_without_a_skill_is_refused(self) -> None:
        (self.source / "SKILL.md").unlink()
        self.assertEqual(Refused(Refusal.NO_SKILL, f"{SOURCE}/SKILL.md"), project(self.root))
        self.assertFalse(any(target.exists() for target in self.targets))

    def test_an_absent_source_is_refused(self) -> None:
        for path in sorted(self.source.rglob("*"), reverse=True):
            _ = path.unlink() if path.is_file() else path.rmdir()
        self.source.rmdir()
        self.assertEqual(Refused(Refusal.SOURCE_ABSENT, str(SOURCE)), project(self.root))

    def test_a_target_that_is_not_a_directory_is_refused_before_any_target_is_written(self) -> None:
        first, last = self.targets
        first.mkdir(parents=True)
        _ = (first / "SKILL.md").write_bytes(b"kept\n")
        last.parent.mkdir(parents=True)
        _ = last.write_bytes(b"not a directory\n")
        self.assertEqual(Refused(Refusal.TARGET_NOT_DIRECTORY, str(TARGETS[1])), project(self.root))
        self.assertEqual({"SKILL.md": b"kept\n"}, self.files(first))
        self.assertEqual(b"not a directory\n", last.read_bytes())

    def test_a_refusal_exits_nonzero_and_an_argument_is_rejected(self) -> None:
        (self.source / "SKILL.md").unlink()
        self.assertEqual(1, main([], self.root))
        self.assertEqual(64, main(["--write"], self.root))


if __name__ == "__main__":
    _ = unittest.main()
