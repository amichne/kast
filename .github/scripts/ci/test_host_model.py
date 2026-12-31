"""The gate passes only a tree that xchg checks with exactly the expected findings.

The reports are recorded outputs of the pinned xchg, and the executor is scripted, so no case uses the network.
`NOT_NORMAL` was recorded from a conformance case of xchg, the others from copies of this repository.
The `INGESTED` documents leave out the fields that the gate does not read.
"""

from __future__ import annotations

import io
import json
import subprocess
import tomllib
import unittest
from contextlib import redirect_stdout
from dataclasses import asdict, fields
from pathlib import Path, PurePosixPath
from typing import Never
from unittest.mock import patch

import yaml

from host_model import (
    BUDGET_SECONDS,
    PIN,
    ROOT,
    TREES,
    Checked,
    Completed,
    Finding,
    FindingCode,
    Host,
    LocalPlugin,
    MisplacedPlugin,
    MissingPlugin,
    NotNormal,
    Outcome,
    Pin,
    PluginDifference,
    RemotePlugin,
    TreeRejected,
    ToolFailed,
    ToolFailure,
    Tree,
    TreeDiffers,
    UnexpectedPlugin,
    decide,
    describe,
    execute,
    main,
    read_catalog,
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
INGESTED = """{
  "type": "XCHG_MARKETPLACE",
  "schemaVersion": 2,
  "origin": "codex",
  "name": "kast",
  "plugins": [
    {
      "name": "kast",
      "source": {
        "type": "LOCAL",
        "path": "agent-tools"
      },
      "version": "0.0.0"
    }
  ]
}
"""
INGESTED_NOTHING = """{
  "type": "XCHG_MARKETPLACE",
  "schemaVersion": 2,
  "origin": "codex",
  "name": "kast",
  "plugins": []
}
"""
INGESTED_REMOTE = """{
  "type": "XCHG_MARKETPLACE",
  "schemaVersion": 2,
  "origin": "codex",
  "name": "kast",
  "plugins": [
    {
      "name": "kast",
      "source": {
        "type": "REMOTE",
        "host": "codex",
        "spec": {
          "source": "url",
          "url": "https://github.com/amichne/kast.git"
        }
      }
    }
  ]
}
"""
INGESTED_SECOND = """{
  "type": "XCHG_MARKETPLACE",
  "schemaVersion": 2,
  "origin": "codex",
  "name": "kast",
  "plugins": [
    {
      "name": "kast",
      "source": {
        "type": "LOCAL",
        "path": "agent-tools"
      }
    },
    {
      "name": "kast-two",
      "source": {
        "type": "LOCAL",
        "path": "more-tools"
      }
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
NESTED = "[" * 100_000  # deeper than the JSON decoder can recurse
UV_NOTICE = "warning: The `UV_NATIVE_TLS` environment variable is deprecated.\n"

FINDING = Finding("", FindingCode.DUPLICATE_NAME, "kast", "Skill registered by kast and kast-two")
KAST = LocalPlugin("kast", "agent-tools")
SECOND = LocalPlugin("kast-two", "more-tools")
CODEX = Tree(Host.CODEX, PurePosixPath("."), (KAST,), ())
COMMIT = "25712ccfc2e43d614b50a96f08b1a8f4d0046d22"
REPOSITORY = "https://github.com/amichne/xchg.git"


def pin(**changes: object) -> bytes:
    return json.dumps({"schemaVersion": 1, "repository": REPOSITORY, "commit": COMMIT, **changes}).encode()


def judge(tree: Tree, ingested: Completed, checked: Completed) -> Outcome:
    return decide(tree, read_catalog(ingested), read_report(checked))


def printed(document: str) -> Completed:
    return Completed(0, document, "")


def kinds(differs: TreeDiffers) -> frozenset[str]:
    """The kinds of difference that are present: each field except the host is one kind."""
    return frozenset(name for name, value in asdict(differs).items() if name != "host" and value)


class DecisionTest(unittest.TestCase):
    def test_a_tree_in_the_model_with_the_expected_findings_passes(self) -> None:
        self.assertEqual(
            Checked(Host.CODEX, 1, ()),
            judge(CODEX, Completed(0, INGESTED, UV_NOTICE), Completed(0, CHECKED, UV_NOTICE)),
        )
        expected = Tree(Host.CODEX, CODEX.root, (SECOND, KAST), (FINDING,))
        self.assertEqual(Checked(Host.CODEX, 2, (FINDING,)), judge(expected, printed(INGESTED_SECOND), printed(DUPLICATE)))

    def test_a_tree_without_exactly_the_expected_local_plugins_fails(self) -> None:
        # xchg finds nothing wrong with any of these catalogs, because it never reads agent-tools.
        remote, elsewhere = RemotePlugin("kast"), LocalPlugin("kast", "more-tools")
        for name, ingested, difference in (
            ("no plugin", INGESTED_NOTHING, MissingPlugin(KAST)),
            ("a remote source", INGESTED_REMOTE, MisplacedPlugin(KAST, remote)),
            ("another directory", INGESTED.replace("agent-tools", "more-tools"), MisplacedPlugin(KAST, elsewhere)),
        ):
            with self.subTest(name=name):
                checked = CHECKED.replace('"plugins": 1', '"plugins": 0') if ingested == INGESTED_NOTHING else CHECKED
                self.assertEqual(
                    TreeDiffers(Host.CODEX, (difference,), (), ()), judge(CODEX, printed(ingested), printed(checked)))

    def test_a_renamed_plugin_is_both_missing_and_unexpected(self) -> None:
        cask = LocalPlugin("cask", "agent-tools")
        differences: tuple[PluginDifference, ...] = (MissingPlugin(KAST), UnexpectedPlugin(cask))
        renamed = INGESTED.replace('"name": "kast",\n      "source"', '"name": "cask",\n      "source"')
        self.assertEqual(TreeDiffers(Host.CODEX, differences, (), ()), judge(CODEX, printed(renamed), printed(CHECKED)))

    def test_a_tree_that_projection_changes_is_not_normal(self) -> None:
        self.assertEqual(
            NotNormal(Host.CODEX, 'A projection to claude changes the tree: ir.owner.name: absent -> "example-tools"'),
            judge(CODEX, printed(INGESTED), Completed(1, "", UV_NOTICE + NOT_NORMAL)),
        )

    def test_a_rejected_tree_keeps_its_code_and_message(self) -> None:
        rejected = Completed(1, "", CONFLICT)
        outcome = judge(CODEX, rejected, rejected)
        assert isinstance(outcome, TreeRejected), outcome
        self.assertEqual("CONFLICTING_POLICY", outcome.code)
        self.assertIn("two invocation policies", outcome.message)

    def assert_unreadable(self, outcome: Outcome) -> None:
        assert isinstance(outcome, ToolFailed), outcome
        self.assertIs(ToolFailure.UNREADABLE_REPORT, outcome.failure)

    def test_output_that_is_not_a_report_is_a_tool_failure(self) -> None:
        for name, completed in {
            "no output": Completed(0, "", ""),
            "not JSON": Completed(0, "checked", ""),
            "another type": Completed(0, CHECKED.replace("CHECKED", "VERIFIED"), ""),
            "unknown host": Completed(0, CHECKED.replace("codex", "emacs"), ""),
            "unknown finding": Completed(0, DUPLICATE.replace("DUPLICATE_NAME", "NEW_CODE"), ""),
            "unknown field": Completed(0, CHECKED.replace('"plugins"', '"skipped": 1, "plugins"'), ""),
            "a report nested too deeply": Completed(0, NESTED, ""),
            "a rejection nested too deeply": Completed(1, "", NESTED),
            "a rejection that exits 0": Completed(0, CONFLICT, ""),
            "a report that exits 1": Completed(1, CHECKED, CHECKED),
            "a uv error": Completed(1, "", "error: No interpreter found\n"),
            "a usage error": Completed(2, "", "usage: xchg check\n"),
            "another plugin count": Completed(0, CHECKED.replace('"plugins": 1', '"plugins": 2'), ""),
        }.items():
            with self.subTest(name=name):
                self.assert_unreadable(judge(CODEX, printed(INGESTED), completed))

    def test_output_that_is_not_a_marketplace_is_a_tool_failure(self) -> None:
        for name, document in {
            "no output": "",
            "nested too deeply": NESTED,
            "the other report": CHECKED,
            "another schema version": INGESTED.replace('"schemaVersion": 2', '"schemaVersion": 3'),
            "unknown host": INGESTED.replace("codex", "emacs"),
            "unknown source": INGESTED.replace("LOCAL", "COMPOSED"),
            "a source with another field": INGESTED.replace('"type": "LOCAL"', '"type": "LOCAL", "ref": "main"'),
            "a plugin without a source": INGESTED.replace('"source"', '"origin"'),
            "a repeated name": INGESTED_SECOND.replace("kast-two", "kast"),
        }.items():
            with self.subTest(name=name):
                self.assert_unreadable(judge(CODEX, printed(document), printed(CHECKED)))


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
    """Answer each command once, in order; a command beyond the script fails the test.

    The script also owns the clock. Each command takes `seconds` on it.
    """

    def __init__(self, *answers: Completed | ToolFailed, seconds: float = 0) -> None:
        self.answers = list(answers)
        self.commands: list[tuple[str, ...]] = []
        self.limits: list[float] = []
        self.seconds = seconds
        self.now = 1000.0

    def __call__(self, command: tuple[str, ...], cwd: Path, seconds: float) -> Completed | ToolFailed:
        self.commands.append(command)
        self.limits.append(seconds)
        self.now += self.seconds
        return self.answers.pop(0)

    def clock(self) -> float:
        return self.now


OK = Completed(0, "", "")
FETCHED = (OK, OK, OK)
PASSED = (printed(INGESTED), printed(CHECKED))


class GateTest(unittest.TestCase):
    def gate(self, script: Script, trees: tuple[Tree, ...] = TREES) -> tuple[int, str]:
        output = io.StringIO()
        with redirect_stdout(output):
            code = main(executor=script, clock=script.clock, trees=trees)
        self.assertEqual([], script.answers)
        return code, output.getvalue()

    def test_the_gate_fetches_the_pinned_commit_and_checks_each_tree(self) -> None:
        script = Script(*FETCHED, *PASSED)
        self.assertEqual((0, "host-model: codex CHECKED: plugins=1 findings=0\n"), self.gate(script))
        selected = read_pin((ROOT / PIN).read_bytes())
        assert isinstance(selected, Pin), selected
        self.assertEqual((selected.repository, selected.commit), script.commands[1][-2:])
        self.assertEqual(
            [(verb, "--from", "codex", "--source", str(ROOT)) for verb in ("ingest", "check")],
            [command[-5:] for command in script.commands[-2:]],
        )

    def test_a_nested_tree_is_checked_at_its_own_root(self) -> None:
        nested = Tree(Host.CODEX, PurePosixPath("examples/two"), (KAST,), ())
        self.assertEqual("examples/two/.agents/plugins/marketplace.json", nested.catalog)
        script = Script(*FETCHED, *PASSED, *PASSED)
        self.assertEqual(0, self.gate(script, (CODEX, nested))[0])
        self.assertEqual(
            [str(ROOT)] * 2 + [str(ROOT / "examples/two")] * 2, [command[-1] for command in script.commands[-4:]])

    def test_each_kind_of_difference_alone_fails_the_gate(self) -> None:
        both = Tree(Host.CODEX, CODEX.root, (KAST, SECOND), ())
        recorded = Tree(Host.CODEX, CODEX.root, (KAST,), (FINDING,))
        second = printed(INGESTED_SECOND)
        rows = (
            (CODEX, second, printed(CHECKED.replace('"plugins": 1', '"plugins": 2')),
             TreeDiffers(Host.CODEX, (UnexpectedPlugin(SECOND),), (), ())),
            (both, second, printed(DUPLICATE), TreeDiffers(Host.CODEX, (), (FINDING,), ())),
            # Otherwise the entry would admit the same finding again later.
            (recorded, printed(INGESTED), printed(CHECKED), TreeDiffers(Host.CODEX, (), (), (FINDING,))),
            (CODEX, second, printed(DUPLICATE), TreeDiffers(Host.CODEX, (UnexpectedPlugin(SECOND),), (FINDING,), ())),
        )
        # A new kind of difference needs its own row.
        alone = {kinds(expected) for *_, expected in rows if len(kinds(expected)) == 1}
        self.assertEqual({frozenset({field.name}) for field in fields(TreeDiffers) if field.name != "host"}, alone)
        for tree, ingested, checked, expected in rows:
            with self.subTest(kinds="+".join(sorted(kinds(expected)))):
                self.assertEqual(expected, judge(tree, ingested, checked))
                script = Script(*FETCHED, ingested, checked)
                self.assertEqual((1, describe(expected) + "\n"), self.gate(script, (tree,)))

    def test_each_failure_exits_1_and_names_its_cause(self) -> None:
        conflict, absent = Completed(1, "", CONFLICT), ToolFailed(ToolFailure.TOOL_MISSING, "uv")
        for expected, answers in {
            "UNEXPECTED_FINDING DUPLICATE_NAME": (printed(INGESTED_SECOND), printed(DUPLICATE)),
            "UNEXPECTED_PLUGIN kast-two: xchg read it from more-tools": (printed(INGESTED_SECOND), printed(DUPLICATE)),
            "MISSING_PLUGIN kast: expected in agent-tools": (
                printed(INGESTED_NOTHING), printed(CHECKED.replace('"plugins": 1', '"plugins": 0'))),
            "MISPLACED_PLUGIN kast: expected in agent-tools, but it has a remote source": (
                printed(INGESTED_REMOTE), printed(CHECKED)),
            "codex NOT_NORMAL": (printed(INGESTED), Completed(1, "", NOT_NORMAL)),
            "codex REJECTED CONFLICTING_POLICY": (conflict, conflict),
            "UNREADABLE_REPORT": (printed(INGESTED), Completed(2, "", "usage")),
            "TOOL_MISSING": (absent, absent),
        }.items():
            with self.subTest(expected=expected):
                code, output = self.gate(Script(*FETCHED, *answers))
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
            execute(("kast-absent-tool",), ROOT, BUDGET_SECONDS),
        )

    def test_all_commands_share_one_budget(self) -> None:
        tenth = BUDGET_SECONDS / 10
        script = Script(*FETCHED, *PASSED, seconds=tenth)
        self.assertEqual(0, self.gate(script)[0])
        self.assertEqual([BUDGET_SECONDS - tenth * used for used in range(5)], script.limits)

    def test_no_command_starts_after_the_budget_is_spent(self) -> None:
        script = Script(OK, OK, seconds=BUDGET_SECONDS / 2)
        code, output = self.gate(script)
        self.assertEqual(1, code)
        self.assertEqual(f"host-model: TIMED_OUT: git checkout: the check has {BUDGET_SECONDS} seconds in total\n", output)

    def test_a_command_that_outlives_its_time_is_a_timeout(self) -> None:
        def outlive(command: tuple[str, ...], *, timeout: float, **_: object) -> Never:
            raise subprocess.TimeoutExpired(command, timeout)

        with patch("host_model.subprocess.run", outlive):
            outcome = execute(("git", "fetch", "origin"), ROOT, 7)
        assert isinstance(outcome, ToolFailed), outcome
        self.assertIs(ToolFailure.TIMED_OUT, outcome.failure)


class RepositoryTest(unittest.TestCase):
    def test_the_budget_leaves_the_scope_job_four_minutes_for_its_other_steps(self) -> None:
        # Otherwise GitHub could cancel the job before the gate names its timeout.
        jobs = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_text())["jobs"]
        self.assertGreaterEqual(jobs["scope"]["timeout-minutes"] * 60 - BUDGET_SECONDS, 240)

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
