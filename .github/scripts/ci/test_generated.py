"""`mise run generated` proves that `.gitattributes` names exactly what each generator writes.

The proof cases run real Git on a private repository with scripted generators, since the facts
under test are Git attributes, worktree status, and file times.
"""

from __future__ import annotations

import os
import subprocess
import tempfile
import unittest
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path

import verification_plan
import yaml
from generated import (
    RECORDED,
    Artifact,
    AttributeViolation,
    Discrepancy,
    Finding,
    GateTask,
    Generator,
    GitFailed,
    Proof,
    Proven,
    Disproven,
    Violation,
    ci_proofs,
    classify,
    execute,
    generator,
    inventory,
    main,
    prove,
    read_inventory,
    scratch,
)
from validation_scope import PRODUCT_MODULES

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


class CiCheckTest(unittest.TestCase):
    def test_the_scope_job_always_proves_the_artifacts(self) -> None:
        # `Pull request checks` needs the scope job, and no condition can omit the job or the step.
        jobs = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_text())["jobs"]
        self.assertNotIn("if", jobs["scope"])
        self.assertIn("scope", jobs["required"]["needs"])
        steps = [step for step in jobs["scope"]["steps"] if step.get("run") == "mise run ci:generated"]
        self.assertEqual(1, len(steps))
        self.assertEqual({"name", "run"}, set(steps[0]))

    def test_an_artifact_is_proven_in_the_scope_job_unless_its_generator_needs_gradle(self) -> None:
        for artifact in Artifact:
            with self.subTest(artifact=artifact):
                selected = generator(artifact)
                gradle = any(command[0] == "./gradlew" for command in (*selected.prepare, *selected.write))
                self.assertEqual(gradle, isinstance(selected.ci, GateTask))

    def test_each_source_of_a_gradle_artifact_selects_the_task_that_checks_it(self) -> None:
        listed = subprocess.run(("git", "ls-files", "-z"), cwd=ROOT, capture_output=True, text=True, check=True)
        tracked = [path for path in listed.stdout.split("\0") if path]
        revision, tree, base, basis = (digit * 40 for digit in "1234")
        for artifact in Artifact:
            selected = generator(artifact)
            if isinstance(selected.ci, Proof):
                continue
            for path in (path for path in tracked if path.startswith(selected.sources)):
                with self.subTest(artifact=artifact, path=path):
                    planned = verification_plan.plan(
                        ROOT, PRODUCT_MODULES, (path,), revision, tree, base, basis, "pull_request")
                    # A rejected plan selects the complete gate, which contains every such task.
                    if isinstance(planned, verification_plan.Plan):
                        self.assertIn(selected.ci.task, planned.tasks)

    def test_a_stale_checkout_copy_fails_the_ci_command(self) -> None:
        def stale(command: tuple[str, ...], *, cwd: Path) -> int:
            # Each generator restores its outputs, and the checkout copy differs from the committed one.
            restored = subprocess.run(("git", "checkout", "-q", "--", "."), cwd=cwd, check=False).returncode
            if command[-1].endswith("checkout_skill.py"):
                _ = (cwd / ".agents/skills/kast/recipes.md").write_text("changed\n")
            return restored

        output = StringIO()
        with redirect_stdout(output):
            code = main(["--ci"], ROOT, stale)
        self.assertEqual(1, code)
        self.assertIn("GENERATED_REJECTED checkout-skill", output.getvalue())
        self.assertIn("STALE .agents/skills/kast/recipes.md", output.getvalue())

    def test_ci_selects_its_own_artifacts(self) -> None:
        self.assertIn(Artifact.CHECKOUT_SKILL, ci_proofs())
        with self.assertRaises(SystemExit), redirect_stdout(StringIO()):
            _ = main(["--ci", "glossary"], ROOT)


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
        return Generator(("src",), (), (("env", f"OUTPUTS={outputs}", f"TEXT={text}", "./gen.sh"),), Proof())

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
