"""`mise run generated` proves that `.gitattributes` names exactly what each generator writes.

The proof cases run real Git on a private repository with scripted generators, since the facts
under test are Git attributes, worktree status, and file times.
"""

from __future__ import annotations

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

from generated import (
    RECORDED,
    Artifact,
    AttributeViolation,
    Discrepancy,
    Finding,
    Generator,
    GitFailed,
    Proven,
    Disproven,
    Violation,
    classify,
    execute,
    generator,
    inventory,
    prove,
    read_inventory,
    scratch,
)

ROOT = Path(__file__).resolve().parents[3]


def triples(*rows: tuple[str, str, str]) -> bytes:
    return b"".join(f"{path}\0{attribute}\0{value}\0".encode() for path, attribute, value in rows)


class InventoryTest(unittest.TestCase):
    names = frozenset({"docs", RECORDED})

    def test_a_marked_file_belongs_to_its_generator(self) -> None:
        found = inventory(triples(
            ("a.md", "linguist-generated", "set"), ("a.md", "generator", "docs"),
            ("b.md", "linguist-generated", "true"), ("b.md", "generator", "docs"),
            ("c.md", "linguist-generated", "unspecified"), ("c.md", "generator", "unspecified"),
        ), self.names)
        self.assertEqual(frozenset({"a.md", "b.md"}), found.outputs["docs"])
        self.assertEqual((), found.violations)

    def test_every_inconsistent_attribute_is_a_named_violation(self) -> None:
        found = inventory(triples(
            ("mark-only", "linguist-generated", "true"), ("mark-only", "generator", "unspecified"),
            ("owner-only", "linguist-generated", "unspecified"), ("owner-only", "generator", "docs"),
            ("turned-off", "linguist-generated", "false"), ("turned-off", "generator", "docs"),
            ("unknown", "linguist-generated", "set"), ("unknown", "generator", "elsewhere"),
            ("odd", "linguist-generated", "maybe"), ("odd", "generator", "docs"),
        ), self.names)
        self.assertEqual((
            AttributeViolation(Violation.NO_GENERATOR, "mark-only", ""),
            AttributeViolation(Violation.UNREADABLE_MARK, "odd", "maybe"),
            AttributeViolation(Violation.NOT_MARKED, "owner-only", "docs"),
            AttributeViolation(Violation.NOT_MARKED, "turned-off", "docs"),
            AttributeViolation(Violation.UNKNOWN_GENERATOR, "unknown", "elsewhere"),
        ), found.violations)
        self.assertEqual(frozenset(), found.outputs["docs"])


class ClassifyTest(unittest.TestCase):
    def test_each_status_maps_to_its_finding(self) -> None:
        status = b" M owned\0 M other\0 D owned-gone\0 D other-gone\0?? new\0 T owned-link\0XY odd\0"
        outputs = frozenset({"owned", "owned-gone", "owned-link", "current"})
        found = classify(status, frozenset({"touched", "other"}), outputs)
        self.assertEqual((
            Discrepancy(Finding.STALE, "owned"),
            Discrepancy(Finding.WROTE_UNATTRIBUTED, "other"),
            Discrepancy(Finding.NOT_WRITTEN, "owned-gone"),
            Discrepancy(Finding.DELETED_UNATTRIBUTED, "other-gone"),
            Discrepancy(Finding.CREATED_UNTRACKED, "new"),
            Discrepancy(Finding.STALE, "owned-link"),
            Discrepancy(Finding.UNRECOGNIZED_STATUS, "'XY' odd"),
            Discrepancy(Finding.WROTE_UNATTRIBUTED, "touched"),
        ), found)


class RegistryTest(unittest.TestCase):
    def test_every_artifact_names_existing_sources_and_generator_scripts(self) -> None:
        for artifact in Artifact:
            with self.subTest(artifact=artifact):
                selected = generator(artifact)
                for source in selected.sources:
                    found = list(ROOT.glob(source)) if "*" in source else [ROOT / source]
                    self.assertTrue(found and all(path.exists() for path in found), source)
                scripts = [part for command in selected.write for part in command
                           if part.endswith((".py", ".mjs")) or part.startswith("docs/internal/tooling/")]
                gradle = [command for command in selected.write if command[0] == "./gradlew"]
                self.assertTrue(scripts or gradle)
                for script in scripts:
                    self.assertTrue((ROOT / script).exists(), script)

    def test_the_repository_attributes_are_consistent(self) -> None:
        found = read_inventory(ROOT, frozenset({*(artifact.value for artifact in Artifact), RECORDED}))
        assert not isinstance(found, GitFailed), found
        self.assertEqual((), found.violations)
        for artifact in Artifact:
            self.assertTrue(found.outputs[artifact.value], f"{artifact.value} has no attributed outputs")


GENERATOR = """#!/bin/sh
# Writes the files named in $OUTPUTS, each with the text in $TEXT.
for path in $OUTPUTS; do mkdir -p "$(dirname "$path")"; printf '%s\\n' "$TEXT" > "$path"; done
"""


class ProofTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory(prefix="kast generated ")
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve() / "repo"
        self.root.mkdir()
        self.environment = {
            "GIT_CONFIG_GLOBAL": str(self.root.parent / "gitconfig"),
            "GIT_CONFIG_NOSYSTEM": "1",
        }
        _ = (self.root.parent / "gitconfig").write_text("[user]\n\tname = Fixture\n\temail = fixture@example.invalid\n")
        self.saved = {name: os.environ.get(name) for name in self.environment}
        os.environ.update(self.environment)
        self.addCleanup(self.restore_environment)
        self.git("init", "-q")
        script = self.root / "gen.sh"
        _ = script.write_text(GENERATOR)
        script.chmod(0o755)
        _ = (self.root / ".gitattributes").write_text("/out/** linguist-generated generator=docs\n")
        _ = (self.root / "README").write_text("authored\n")
        (self.root / "out").mkdir()
        for name in ("a.txt", "b.txt"):
            _ = (self.root / "out" / name).write_text("v1\n")
        self.git("add", ".")
        self.git("commit", "-qm", "initial")

    def restore_environment(self) -> None:
        for name, value in self.saved.items():
            if value is None:
                _ = os.environ.pop(name, None)
            else:
                os.environ[name] = value

    def git(self, *arguments: str) -> None:
        result = subprocess.run(("git", *arguments), cwd=self.root, capture_output=True, text=True, check=False)
        self.assertEqual(0, result.returncode, result.stderr)

    def writer(self, outputs: str, text: str = "v1") -> Generator:
        return Generator(("src",), (), (("env", f"OUTPUTS={outputs}", f"TEXT={text}", "./gen.sh"),))

    def proof(self, selected: Generator) -> Proven | Disproven:
        with scratch(self.root) as tree:
            assert isinstance(tree, Path), tree
            found = read_inventory(tree, frozenset({"docs"}))
            assert not isinstance(found, GitFailed), found
            outcome = prove(tree, "docs", selected, found.outputs["docs"], execute)
            assert isinstance(outcome, (Proven, Disproven)), outcome
            return outcome

    def test_a_generator_that_writes_exactly_its_current_outputs_is_proven(self) -> None:
        self.assertEqual(Proven("docs", 2), self.proof(self.writer("out/a.txt out/b.txt")))

    def test_a_stale_output_is_reported(self) -> None:
        outcome = self.proof(self.writer("out/a.txt out/b.txt", "v2"))
        self.assertEqual(Disproven("docs", (Discrepancy(Finding.STALE, "out/a.txt"),
                                            Discrepancy(Finding.STALE, "out/b.txt"))), outcome)

    def test_an_attributed_file_the_generator_does_not_write_is_reported(self) -> None:
        outcome = self.proof(self.writer("out/a.txt"))
        self.assertEqual(Disproven("docs", (Discrepancy(Finding.NOT_WRITTEN, "out/b.txt"),)), outcome)

    def test_rewriting_an_unattributed_file_is_reported_even_with_identical_bytes(self) -> None:
        _ = (self.root / "README").write_text("v1\n")
        self.git("commit", "-qam", "readme matches the generator text")
        outcome = self.proof(self.writer("out/a.txt out/b.txt README"))
        self.assertEqual(Disproven("docs", (Discrepancy(Finding.WROTE_UNATTRIBUTED, "README"),)), outcome)

    def test_a_new_untracked_output_is_reported(self) -> None:
        outcome = self.proof(self.writer("out/a.txt out/b.txt extra/c.txt"))
        self.assertEqual(Disproven("docs", (Discrepancy(Finding.CREATED_UNTRACKED, "extra/c.txt"),)), outcome)

    def test_the_proof_sees_uncommitted_changes_and_leaves_the_checkout_alone(self) -> None:
        _ = (self.root / ".gitattributes").write_text("/out/a.txt linguist-generated generator=docs\n")
        outcome = self.proof(self.writer("out/a.txt out/b.txt"))
        self.assertEqual(Disproven("docs", (Discrepancy(Finding.WROTE_UNATTRIBUTED, "out/b.txt"),)), outcome)
        self.assertEqual("v1\n", (self.root / "out/b.txt").read_text())
        self.assertEqual("/out/a.txt linguist-generated generator=docs\n", (self.root / ".gitattributes").read_text())


if __name__ == "__main__":
    _ = unittest.main()
