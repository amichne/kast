"""Contract receipts run every publication obligation and preserve failures."""

from __future__ import annotations

import sys
from pathlib import Path

from prose_assessment import Command, Failure, ProcessResult, plan, run, run_command


def test_plan_keeps_every_publication_obligation(tmp_path: Path) -> None:
    steps = plan(tmp_path, "/tool/mint")
    assert {step.name for step in steps} == {
        "terminology",
        "examples",
        "mint-validate",
        "broken-links",
        "callable-parity",
        "glossary-parity",
    }
    assert all(
        "verify_documentation.py" not in part
        for step in steps
        for command in step.commands
        for part in command.arguments
    )


def test_installer_example_runs_in_locked_packaging_project(tmp_path: Path) -> None:
    steps = plan(tmp_path, "mint")
    examples = next(step for step in steps if step.name == "examples")
    assert examples.commands[1] == Command(
        (
            "uv",
            "run",
            "--locked",
            "--project",
            "packaging",
            "python",
            "packaging/tests/test-installer-entrypoint.py",
        )
    )


def test_real_process_adapter_preserves_nonzero_result(tmp_path: Path) -> None:
    result = run_command(
        tmp_path,
        Command((sys.executable, "-c", "import sys; print('reported failure'); sys.exit(3)")),
    )
    assert isinstance(result, ProcessResult)
    assert result.returncode == 3
    assert result.stdout == "reported failure\n"
    assert isinstance(run_command(tmp_path, Command(("kast-prose-no-such-executable",))), Failure)


def test_runner_rejects_evidence_writes_to_source(tmp_path: Path) -> None:
    result = run(tmp_path, tmp_path / "docs/prose", "mint")
    assert isinstance(result, Failure)
    assert result.stage == "output"
