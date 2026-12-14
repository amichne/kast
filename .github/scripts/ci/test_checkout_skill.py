"""The checkout projection copies the authored skill exactly, or refuses and leaves the target alone.

The cases use a private directory, since the facts under test are file bytes, modes, and entry kinds.
"""

from __future__ import annotations

import os
import stat
import tempfile
import unittest
from pathlib import Path, PurePosixPath

from checkout_skill import SOURCE, TARGET, Member, Projected, Refusal, Refused, main, project


class CheckoutSkillTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory(prefix="kast checkout skill ")
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.source = self.root / SOURCE
        self.target = self.root / TARGET
        (self.source / "scripts").mkdir(parents=True)
        _ = (self.source / "SKILL.md").write_bytes(b"---\nname: kast\n---\n\n# Kast\n")
        _ = (self.source / "recipes.md").write_bytes(b"# Recipes\n")
        _ = (self.source / "scripts/kast-recipe").write_bytes(b"#!/bin/sh\n")
        (self.source / "scripts/kast-recipe").chmod(0o755)
        (self.source / "recipes.md").chmod(0o600)

    def mode(self, path: str) -> int:
        return stat.S_IMODE((self.target / path).stat().st_mode)

    def test_each_file_is_copied_byte_for_byte_with_its_executable_bit(self) -> None:
        outcome = project(self.root)
        self.assertEqual(Projected((
            Member(PurePosixPath("SKILL.md"), False),
            Member(PurePosixPath("recipes.md"), False),
            Member(PurePosixPath("scripts/kast-recipe"), True),
        )), outcome)
        self.assertEqual(b"---\nname: kast\n---\n\n# Kast\n", (self.target / "SKILL.md").read_bytes())
        self.assertEqual(b"#!/bin/sh\n", (self.target / "scripts/kast-recipe").read_bytes())
        self.assertEqual(0o755, self.mode("scripts/kast-recipe"))
        # Git records only 644 and 755, so a private source mode becomes 644.
        self.assertEqual(0o644, self.mode("recipes.md"))

    def test_a_file_removed_from_the_source_leaves_the_projection(self) -> None:
        self.target.mkdir(parents=True)
        _ = (self.target / "retired.md").write_bytes(b"old\n")
        self.assertIsInstance(project(self.root), Projected)
        self.assertEqual({"SKILL.md", "recipes.md", "scripts/kast-recipe"},
                         {path.relative_to(self.target).as_posix() for path in self.target.rglob("*") if path.is_file()})

    def test_a_symbolic_link_in_the_source_is_refused_before_any_write(self) -> None:
        os.symlink("recipes.md", self.source / "linked.md")
        self.target.mkdir(parents=True)
        _ = (self.target / "SKILL.md").write_bytes(b"kept\n")
        self.assertEqual(Refused(Refusal.NOT_REGULAR, f"{SOURCE}/linked.md"), project(self.root))
        self.assertEqual(b"kept\n", (self.target / "SKILL.md").read_bytes())

    def test_a_source_without_a_skill_is_refused(self) -> None:
        (self.source / "SKILL.md").unlink()
        self.assertEqual(Refused(Refusal.NO_SKILL, f"{SOURCE}/SKILL.md"), project(self.root))
        self.assertFalse(self.target.exists())

    def test_an_absent_source_is_refused(self) -> None:
        for path in sorted(self.source.rglob("*"), reverse=True):
            _ = path.unlink() if path.is_file() else path.rmdir()
        self.source.rmdir()
        self.assertEqual(Refused(Refusal.SOURCE_ABSENT, str(SOURCE)), project(self.root))

    def test_a_target_that_is_not_a_directory_is_refused_and_kept(self) -> None:
        self.target.parent.mkdir(parents=True)
        _ = self.target.write_bytes(b"not a directory\n")
        self.assertEqual(Refused(Refusal.TARGET_NOT_DIRECTORY, str(TARGET)), project(self.root))
        self.assertEqual(b"not a directory\n", self.target.read_bytes())

    def test_a_refusal_exits_nonzero_and_an_argument_is_rejected(self) -> None:
        (self.source / "SKILL.md").unlink()
        self.assertEqual(1, main([], self.root))
        self.assertEqual(64, main(["--write"], self.root))


if __name__ == "__main__":
    _ = unittest.main()
