"""The gate passes only a tree that xchg checks with exactly the expected findings.

The reports are recorded outputs of the pinned xchg, and the executor is scripted, so no case uses the network.
`NOT_NORMAL` was recorded from a conformance case of xchg, the others from copies of this repository.
"""

from __future__ import annotations

import io
import json
import subprocess
import tomllib
import unittest
from contextlib import redirect_stdout
from pathlib import Path, PurePosixPath

import yaml

from host_model import (
    PIN,
    ROOT,
    TREES,
    Checked,
    Completed,
    Finding,
    FindingCode,
    FindingsDiffer,
    Host,
    NotNormal,
    Pin,
    TreeRejected,
    ToolFailed,
    ToolFailure,
    Tree,
    decide,
    execute,
    main,
    read_pin,
    read_report,
)

CHECKED = """{
  "type": "CHECKED",
  "host": "codex",
  "marketplace": "kast",
  "plugins": 1,
  "findings": []
}
"""
DUPLICATE = """{
  "type": "CHECKED",
  "host": "codex",
  "marketplace": "kast",
  "plugins": 2,
  "findings": [
    {
      "plugin": "",
      "code": "DUPLICATE_NAME",
      "subject": "kast",
      "detail": "Skill registered by kast and kast-two"
    }
  ]
}
"""
NOT_NORMAL = (
    '{"type": "REJECTED", "code": "NOT_NORMAL", "message": '
    '"A projection to claude changes the tree: ir.owner.name: absent -> \\"example-tools\\""}\n'
)
CONFLICT = (
    '{"type": "REJECTED", "code": "CONFLICTING_POLICY", "message": "kast: skill \'kast\' has two invocation '
    "policies: skills/kast/SKILL.md says EXPLICIT_ONLY, but skills/kast/agents/openai.yaml allows implicit "
    'invocation"}\n'
)
UV_NOTICE = "warning: The `UV_NATIVE_TLS` environment variable is deprecated.\n"

FINDING = Finding("", FindingCode.DUPLICATE_NAME, "kast", "Skill registered by kast and kast-two")
CODEX = Tree(Host.CODEX, PurePosixPath("."), ())
COMMIT = "25712ccfc2e43d614b50a96f08b1a8f4d0046d22"
REPOSITORY = "https://github.com/amichne/xchg.git"


def pin(**changes: object) -> bytes:
    return json.dumps({"schemaVersion": 1, "repository": REPOSITORY, "commit": COMMIT, **changes}).encode()


class DecisionTest(unittest.TestCase):
    def test_a_tree_in_the_model_with_the_expected_findings_passes(self) -> None:
        self.assertEqual(Checked(Host.CODEX, 1, ()), decide(CODEX, read_report(Completed(0, CHECKED, UV_NOTICE))))
        expected = Tree(Host.CODEX, CODEX.root, (FINDING,))
        self.assertEqual(Checked(Host.CODEX, 2, (FINDING,)), decide(expected, read_report(Completed(0, DUPLICATE, ""))))

    def test_an_unexpected_finding_fails(self) -> None:
        self.assertEqual(FindingsDiffer(Host.CODEX, (FINDING,), ()), decide(CODEX, read_report(Completed(0, DUPLICATE, ""))))

    def test_an_expected_finding_that_is_gone_fails(self) -> None:
        # Otherwise the entry would admit the same finding again later.
        expected = Tree(Host.CODEX, CODEX.root, (FINDING,))
        self.assertEqual(FindingsDiffer(Host.CODEX, (), (FINDING,)), decide(expected, read_report(Completed(0, CHECKED, ""))))

    def test_a_tree_that_projection_changes_is_not_normal(self) -> None:
        self.assertEqual(
            NotNormal(Host.CODEX, 'A projection to claude changes the tree: ir.owner.name: absent -> "example-tools"'),
            decide(CODEX, read_report(Completed(1, "", UV_NOTICE + NOT_NORMAL))),
        )

    def test_a_rejected_tree_keeps_its_code_and_message(self) -> None:
        outcome = decide(CODEX, read_report(Completed(1, "", CONFLICT)))
        assert isinstance(outcome, TreeRejected), outcome
        self.assertEqual("CONFLICTING_POLICY", outcome.code)
        self.assertIn("two invocation policies", outcome.message)

    def test_output_that_is_not_a_report_is_a_tool_failure(self) -> None:
        for name, completed in {
            "no output": Completed(0, "", ""),
            "not JSON": Completed(0, "checked", ""),
            "another type": Completed(0, CHECKED.replace("CHECKED", "VERIFIED"), ""),
            "unknown host": Completed(0, CHECKED.replace("codex", "emacs"), ""),
            "unknown finding": Completed(0, DUPLICATE.replace("DUPLICATE_NAME", "NEW_CODE"), ""),
            "unknown field": Completed(0, CHECKED.replace('"plugins"', '"skipped": 1, "plugins"'), ""),
            "a rejection that exits 0": Completed(0, CONFLICT, ""),
            "a report that exits 1": Completed(1, CHECKED, CHECKED),
            "a uv error": Completed(1, "", "error: No interpreter found\n"),
            "a usage error": Completed(2, "", "usage: xchg check\n"),
        }.items():
            with self.subTest(name=name):
                outcome = decide(CODEX, read_report(completed))
                assert isinstance(outcome, ToolFailed), outcome
                self.assertIs(ToolFailure.UNREADABLE_REPORT, outcome.failure)


class PinTest(unittest.TestCase):
    def test_the_checked_in_pin_names_one_full_commit(self) -> None:
        self.assertIsInstance(read_pin((ROOT / PIN).read_bytes()), Pin)

    def test_a_floating_or_malformed_pin_is_rejected(self) -> None:
        self.assertEqual(Pin(REPOSITORY, COMMIT), read_pin(pin()))
        for name, document in {
            "branch": pin(commit="main"),
            "short commit": pin(commit=COMMIT[:12]),
            "local path": pin(repository="/tmp/xchg"),
            "another version": pin(schemaVersion=2),
            "unknown field": pin(branch="main"),
            "not JSON": b"{",
        }.items():
            with self.subTest(name=name):
                outcome = read_pin(document)
                assert isinstance(outcome, ToolFailed), outcome
                self.assertIs(ToolFailure.INVALID_PIN, outcome.failure)


class Script:
    """Answer each command once, in order; a command beyond the script fails the test."""

    def __init__(self, *answers: Completed | ToolFailed) -> None:
        self.answers = list(answers)
        self.commands: list[tuple[str, ...]] = []

    def __call__(self, command: tuple[str, ...], cwd: Path) -> Completed | ToolFailed:
        self.commands.append(command)
        return self.answers.pop(0)


OK = Completed(0, "", "")
FETCHED = (OK, OK, OK)


class GateTest(unittest.TestCase):
    def gate(self, script: Script, trees: tuple[Tree, ...] = TREES) -> tuple[int, str]:
        output = io.StringIO()
        with redirect_stdout(output):
            code = main(executor=script, trees=trees)
        self.assertEqual([], script.answers)
        return code, output.getvalue()

    def test_the_gate_fetches_the_pinned_commit_and_checks_each_tree(self) -> None:
        script = Script(*FETCHED, Completed(0, CHECKED, ""))
        self.assertEqual((0, "host-model: codex CHECKED: plugins=1 findings=0\n"), self.gate(script))
        selected = read_pin((ROOT / PIN).read_bytes())
        assert isinstance(selected, Pin), selected
        self.assertEqual((selected.repository, selected.commit), script.commands[1][-2:])
        self.assertEqual(("check", "--from", "codex", "--source", str(ROOT)), script.commands[-1][-5:])

    def test_a_nested_tree_is_checked_at_its_own_root(self) -> None:
        nested = Tree(Host.CODEX, PurePosixPath("examples/two"), ())
        self.assertEqual("examples/two/.agents/plugins/marketplace.json", nested.catalog)
        script = Script(*FETCHED, Completed(0, CHECKED, ""), Completed(0, CHECKED, ""))
        self.assertEqual(0, self.gate(script, (CODEX, nested))[0])
        self.assertEqual([str(ROOT), str(ROOT / "examples/two")], [command[-1] for command in script.commands[-2:]])

    def test_each_failure_exits_1_and_names_its_cause(self) -> None:
        for expected, answer in {
            "UNEXPECTED_FINDING DUPLICATE_NAME": Completed(0, DUPLICATE, ""),
            "codex NOT_NORMAL": Completed(1, "", NOT_NORMAL),
            "codex REJECTED CONFLICTING_POLICY": Completed(1, "", CONFLICT),
            "UNREADABLE_REPORT": Completed(2, "", "usage"),
            "TOOL_MISSING": ToolFailed(ToolFailure.TOOL_MISSING, "uv"),
        }.items():
            with self.subTest(expected=expected):
                code, output = self.gate(Script(*FETCHED, answer))
                self.assertEqual(1, code)
                self.assertIn(expected, output)

    def test_a_failed_fetch_stops_the_gate(self) -> None:
        code, output = self.gate(Script(OK, Completed(128, "", "fatal: not our ref\n")))
        self.assertEqual(1, code)
        self.assertIn("FETCH_FAILED", output)
        self.assertIn("fatal: not our ref", output)

    def test_an_absent_tool_is_named(self) -> None:
        self.assertEqual(
            ToolFailed(ToolFailure.TOOL_MISSING, "kast-absent-tool: No such file or directory"),
            execute(("kast-absent-tool",), ROOT),
        )


class RepositoryTest(unittest.TestCase):
    def test_each_authored_catalog_is_checked(self) -> None:
        listed = subprocess.run(("git", "ls-files", "-z"), cwd=ROOT, capture_output=True, text=True, check=True)
        catalogs = {path for path in listed.stdout.split("\0") if Path(path).name == "marketplace.json"}
        self.assertEqual(catalogs, {tree.catalog for tree in TREES})

    def test_the_scope_job_and_the_local_aggregate_always_run_the_gate(self) -> None:
        # `Pull request checks` needs the scope job, and no condition can omit the job or the step.
        jobs = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_text())["jobs"]
        self.assertNotIn("if", jobs["scope"])
        self.assertIn("scope", jobs["required"]["needs"])
        steps = [step for step in jobs["scope"]["steps"] if step.get("run") == "mise run ci:host-model"]
        self.assertEqual([{"name", "run"}], [set(step) for step in steps])
        tasks = tomllib.loads((ROOT / "config/ci/tasks/ci.toml").read_text())
        self.assertIn({"task": "ci:host-model"}, tasks["ci:pr"]["run"])


if __name__ == "__main__":
    unittest.main()
