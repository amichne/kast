import argparse
import json
import os
import tempfile
import unittest
from unittest import mock
from pathlib import Path

import episode_runner as runner
import support
from episode_runner import Arm, End, Harness
from site_oracle import TaskError

LIMITS = {"time_seconds": 600, "total_tokens": 1000, "kast_ready_seconds": 5}
# Claude Code repeats an assistant line for each part of a response, with the usage of the response's start.
# The response's whole usage is on the one message_delta line of the stream.
CLAUDE_CALL = json.dumps({"type": "assistant", "message": {"id": "m1", "usage": {
    "input_tokens": 3, "output_tokens": 1, "cache_read_input_tokens": 7, "cache_creation_input_tokens": 11},
    "content": [{"type": "tool_use", "name": "Bash", "input": {"command": "grep -rn old src"}}]}})
CLAUDE_USAGE = json.dumps({"type": "stream_event", "event": {"type": "message_delta", "usage": {
    "input_tokens": 3, "output_tokens": 5, "cache_read_input_tokens": 7, "cache_creation_input_tokens": 11}}})
CLAUDE_LINE = CLAUDE_CALL + "\n" + CLAUDE_USAGE
PI_LINE = json.dumps({"type": "message_end", "message": {"role": "assistant", "usage": {
    "input": 3, "output": 5, "cacheRead": 7, "cacheWrite": 11},
    "content": [{"type": "toolCall", "name": "bash", "arguments": {"command": "kast uses --name old"}}]}})
# A stand-in harness: it prints one response, edits a file and, if asked, writes the account or waits.
AGENT = """#!/bin/sh
[ "$1" = "--version" ] && {{ echo stand-in 1.0; exit 0; }}
echo '{line}'
sed -i 's/val a = old()/val a = fresh()/' src/A.kt
{extra}
"""


class TraceTest(unittest.TestCase):
    def test_each_harness_gives_the_same_step(self):
        call, usage = runner.read_step(Harness.CLAUDE_CODE, CLAUDE_CALL), runner.read_step(Harness.CLAUDE_CODE, CLAUDE_USAGE)
        pi = runner.read_step(Harness.PI, PI_LINE)
        self.assertEqual((None, runner.Usage(3, 5, 7, 11)), (call.usage, usage.usage))
        self.assertEqual(usage.usage, pi.usage)
        self.assertEqual(26, pi.usage.total)
        self.assertEqual((1, 0, 1), (len(call.tool_inputs), len(usage.tool_inputs), len(pi.tool_inputs)))

    def test_other_lines_add_nothing(self):
        for line in ("not json", "[]", '{"type": "system"}', '{"type": "result", "usage": {"input_tokens": 9}}'):
            self.assertEqual(runner.Step(None, ()), runner.read_step(Harness.CLAUDE_CODE, line))

    def test_claude_code_counts_a_response_once_and_each_tool_call(self):
        summary = runner.summarize_trace(Harness.CLAUDE_CODE, "\n".join([CLAUDE_CALL, CLAUDE_CALL, CLAUDE_USAGE]))
        self.assertEqual(5, summary["output_tokens"])
        self.assertEqual((1, 26, 2, 0), (summary["responses"], summary["total_tokens"], summary["tool_calls"], summary["kast_tool_calls"]))

    def test_a_kast_call_is_counted_and_a_longer_word_is_not(self):
        self.assertEqual(1, runner.summarize_trace(Harness.PI, PI_LINE)["kast_tool_calls"])
        other = PI_LINE.replace("kast uses", "podkast-tool uses")
        self.assertEqual(0, runner.summarize_trace(Harness.PI, other)["kast_tool_calls"])

    def test_a_kast_call_voids_only_the_source_arm(self):
        summary = runner.summarize_trace(Harness.PI, PI_LINE)
        self.assertEqual("KAST_IN_SOURCE_ARM", runner.void_reason(Arm.SOURCE, summary, End.COMPLETED))
        self.assertIsNone(runner.void_reason(Arm.KAST, summary, End.TIME_LIMIT))
        self.assertEqual("HARNESS_ERROR", runner.void_reason(Arm.KAST, summary, End.HARNESS_ERROR))


class PromptTest(unittest.TestCase):
    def test_the_source_prompt_holds_the_task_and_nothing_about_kast(self):
        prompt = runner.render_prompt(support.task("0" * 40), Arm.SOURCE, LIMITS, None)
        self.assertIn("Replace each use of `old` with `fresh`.", prompt)
        self.assertIn("./gradlew --offline compileKotlin", prompt)
        self.assertIn("You have 10 minutes", prompt)
        self.assertNotRegex(prompt, r"\{[a-z_]+\}")
        self.assertNotRegex(prompt.lower(), "kast|site-account|residue")

    def test_the_kast_prompt_adds_the_command_the_account_and_the_skill(self):
        source = runner.render_prompt(support.task("0" * 40), Arm.SOURCE, LIMITS, None)
        prompt = runner.render_prompt(support.task("0" * 40), Arm.KAST, LIMITS, "SKILL TEXT")
        self.assertTrue(prompt.startswith(source))
        self.assertIn("kast uses --name old --file src/Api.kt --line 3", prompt)
        self.assertIn("site-account.json", prompt)
        self.assertTrue(prompt.endswith("SKILL TEXT"))

    def test_the_kast_prompt_needs_the_skill(self):
        with self.assertRaises(TaskError) as raised:
            runner.render_prompt(support.task("0" * 40), Arm.KAST, LIMITS, None)
        self.assertEqual("MISSING_KAST_SKILL", raised.exception.name)


class EpisodeTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.top = Path(self.directory.name)
        self.origin = self.top / "origin"
        self.base = support.workspace(self.origin)
        (self.origin / "src/A.kt").write_text("package demo\n\nval a = fresh()\nval b = fresh()\n")
        support.git(self.origin, "commit", "-q", "-am", "the real change")
        self.fix = support.git(self.origin, "rev-parse", "HEAD").strip()
        self.task_file = self.top / "tasks.json"
        self.task_file.write_text(json.dumps({"tasks": [support.task(self.base)], "development": []}))
        self.protocol = self.top / "protocol.json"
        self.protocol.write_text(json.dumps({"limits": LIMITS}))
        self.java = self.top / "jdk"
        (self.java / "bin").mkdir(parents=True)
        (self.java / "bin" / "java").write_text("")
        self.bin = self.top / "bin"
        self.bin.mkdir()
        self.workspace = self.top / "episode"
        runner.prepare(str(self.origin), self.base, self.workspace)

    def tearDown(self):
        self.directory.cleanup()

    def tool(self, name: str, text: str) -> None:
        (self.bin / name).write_text(text)
        (self.bin / name).chmod(0o755)

    def arguments(self, arm: str, **changes) -> argparse.Namespace:
        values = dict(task_file=self.task_file, protocol=self.protocol, task="demo-old", arm=arm, harness="claude-code",
                      model="test-model", thinking=None, workspace=self.workspace, record=self.top / "record",
                      path=f"{self.bin}{os.pathsep}/usr/bin{os.pathsep}/bin", java_home=self.java, gradle_home=None, kast_skill=None)
        values.update(changes)
        return argparse.Namespace(**values)

    def test_prepare_leaves_the_base_commit_alone_without_the_real_change(self):
        self.assertEqual(self.base, support.git(self.workspace, "rev-parse", "HEAD").strip())
        self.assertEqual("", support.git(self.workspace, "remote"))
        absent = runner.git(self.workspace, "cat-file", "-e", self.fix)
        self.assertNotEqual(0, absent.returncode)
        with self.assertRaises(TaskError) as raised:
            runner.prepare(str(self.origin), self.base, self.workspace)
        self.assertEqual("WORKSPACE_NOT_EMPTY", raised.exception.name)

    def test_a_source_episode_records_the_patch_the_tokens_and_no_void(self):
        self.tool("claude", AGENT.format(line=CLAUDE_LINE, extra=""))
        result = runner.episode(self.arguments("source"))
        self.assertEqual(("COMPLETED", None, 26), (result["end"], result["void"], result["trace"]["total_tokens"]))
        self.assertRegex(result["trace_sha256"], "^[0-9a-f]{64}$")
        patch = (self.top / "record" / "patch.diff").read_text()
        self.assertIn("+val a = fresh()", patch)
        self.assertNotRegex((self.top / "record" / "prompt.md").read_text().lower(), "kast")

    def test_the_participant_gets_no_kast_variable_and_no_shell_startup_file(self):
        self.tool("claude", AGENT.format(line=CLAUDE_LINE, extra='env > "$PWD/../seen-env"'))
        with mock.patch.dict(os.environ, {"KAST_HOME": "/somewhere", "BASH_ENV": "/etc/startup", "ENV": "/etc/startup"}):
            runner.episode(self.arguments("source"))
        names = {line.partition("=")[0] for line in (self.top / "seen-env").read_text().splitlines()}
        self.assertEqual(set(), names & {"KAST_HOME", "BASH_ENV", "ENV"})
        self.assertIn("JAVA_HOME", names)

    def test_a_source_episode_with_a_kast_call_is_void(self):
        self.tool("claude", AGENT.format(line=CLAUDE_LINE.replace("grep -rn old src", "kast uses --name old"), extra=""))
        self.assertEqual("KAST_IN_SOURCE_ARM", runner.episode(self.arguments("source"))["void"])

    def test_the_source_arm_refuses_a_path_with_kast(self):
        self.tool("claude", AGENT.format(line=CLAUDE_LINE, extra=""))
        self.tool("kast", "#!/bin/sh\nexit 0\n")
        with self.assertRaises(TaskError) as raised:
            runner.episode(self.arguments("source"))
        self.assertEqual("KAST_ON_SOURCE_PATH", raised.exception.name)

    def test_a_kast_episode_waits_for_the_workspace_and_keeps_the_account_out_of_the_patch(self):
        self.tool("kast", "#!/bin/sh\necho \"$@\" >> \"$(dirname \"$0\")/kast.log\"\necho 0.0.1\n")
        self.tool("claude", AGENT.format(line=CLAUDE_LINE, extra="echo '[]' > site-account.json"))
        skill = self.top / "SKILL.md"
        skill.write_text("SKILL TEXT")
        result = runner.episode(self.arguments("kast", kast_skill=skill))
        self.assertEqual((True, None, 0), (result["account_written"], result["void"], result["phases"]["kast_ready_exit"]))
        self.assertEqual("[]\n", (self.top / "record" / "site-account.json").read_text())
        self.assertNotIn("site-account", (self.top / "record" / "patch.diff").read_text())
        log = (self.bin / "kast.log").read_text()
        self.assertIn("workspace wait --workspace", log)
        self.assertIn("stop --workspace", log)

    def test_the_kast_arm_needs_kast_on_the_path(self):
        self.tool("claude", AGENT.format(line=CLAUDE_LINE, extra=""))
        with self.assertRaises(TaskError) as raised:
            runner.episode(self.arguments("kast"))
        self.assertEqual("MISSING_KAST", raised.exception.name)

    def test_the_token_limit_stops_the_harness(self):
        second = CLAUDE_LINE
        self.tool("claude", AGENT.format(line=CLAUDE_LINE, extra=f"echo '{second}'\nsleep 30\n"))
        self.protocol.write_text(json.dumps({"limits": {**LIMITS, "total_tokens": 30}}))
        result = runner.episode(self.arguments("source"))
        self.assertEqual("TOKEN_LIMIT", result["end"])
        self.assertLess(result["phases"]["participant_seconds"], 20)

    def test_the_time_limit_stops_the_harness(self):
        self.tool("claude", AGENT.format(line=CLAUDE_LINE, extra="sleep 30\n"))
        self.protocol.write_text(json.dumps({"limits": {**LIMITS, "time_seconds": 2}}))
        result = runner.episode(self.arguments("source"))
        self.assertEqual("TIME_LIMIT", result["end"])
        self.assertLess(result["phases"]["participant_seconds"], 20)

    def test_a_failed_harness_is_void(self):
        self.tool("claude", "#!/bin/sh\nexit 3\n")
        result = runner.episode(self.arguments("source"))
        self.assertEqual(("HARNESS_ERROR", "HARNESS_ERROR"), (result["end"], result["void"]))

    def test_pi_runs_with_the_same_prompt(self):
        self.tool("pi", AGENT.format(line=PI_LINE.replace("kast uses --name old", "grep old"), extra='echo "$@" > "$(dirname "$0")/pi.args"'))
        result = runner.episode(self.arguments("source", harness="pi", thinking="low"))
        self.assertEqual(("COMPLETED", 26), (result["end"], result["trace"]["total_tokens"]))
        arguments = (self.bin / "pi.args").read_text()
        self.assertIn("--print --mode json --model test-model --thinking low", arguments)

    def test_a_workspace_that_is_not_at_the_base_is_refused(self):
        self.tool("claude", AGENT.format(line=CLAUDE_LINE, extra=""))
        (self.workspace / "src/A.kt").write_text("changed\n")
        with self.assertRaises(TaskError) as raised:
            runner.episode(self.arguments("source"))
        self.assertEqual("WORKSPACE_NOT_AT_BASE", raised.exception.name)


if __name__ == "__main__":
    unittest.main()
