"""Exercise the actual passive hook and its host envelopes outside the plugin root."""

from __future__ import annotations

import ast
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PLUGIN = ROOT / "agent-tools"


class AgentOnboardingTest(unittest.TestCase):
    def test_skill_listing_distinguishes_known_declarations_from_name_searches(self):
        text = (PLUGIN / "skills/kast/SKILL.md").read_text(encoding="utf-8")
        front = text.split("---", 2)[1].splitlines()
        (description,) = (line for line in front if line.startswith("description: "))
        self.assertIn("kast uses --name NAME --file PATH --line LINE", description)
        self.assertIn("--relation-in DIR", description)
        self.assertIn("kast find NAME", description)

    def test_skill_offers_distinct_name_lookups_for_one_module_and_the_whole_workspace(self):
        text = (PLUGIN / "skills/kast/SKILL.md").read_text(encoding="utf-8")
        lookup = text.split("#topic/declarations\n", 1)[1].split("\n## ", 1)[0]
        self.assertIn("`kast find NAME --in DIR --relation-in DIR --fields lines,tests --max-uses 6`", lookup)
        self.assertIn("`kast find NAME...`", lookup)
        self.assertIn("`kast uses --name NAME --file PATH --line LINE`", lookup)

    def test_skill_redirects_library_lookups_to_project_code(self):
        text = (PLUGIN / "skills/kast/SKILL.md").read_text(encoding="utf-8")
        lookup = text.split("#topic/declarations\n", 1)[1].split("\n## ", 1)[0]
        self.assertIn("text matches", lookup)
        self.assertIn("library type", lookup)
        self.assertIn("project declaration", lookup)
        self.assertIn("partial", lookup)

    def test_skill_distinguishes_input_fields_from_their_existing_consumers(self):
        text = (PLUGIN / "skills/kast/SKILL.md").read_text(encoding="utf-8")
        lookup = text.split("#topic/declarations\n", 1)[1].split("\n## ", 1)[0]
        self.assertIn("kast find FIELD --in API --relation-in CONSUMER", lookup)
        self.assertIn("no uses", lookup)
        self.assertIn("complete", lookup)

    def test_find_recipe_checks_both_lists_in_one_consumer(self):
        recipes = (PLUGIN / "skills/kast/recipes.md").read_text(encoding="utf-8")
        find = recipes.split("#topic/declarations/find\n", 1)[1].split("\n## ", 1)[0]
        self.assertIn("same file", find)
        self.assertIn("both lists", find)
        self.assertIn(
            "kast find deleteByPrefix --in src/main/kotlin/demo/Store.kt "
            "--relation-in src/main/kotlin/demo/Cleanup.kt --fields lines --max-uses all",
            find,
        )

    def test_find_recipe_follows_the_public_caller_into_its_tests(self):
        recipes = (PLUGIN / "skills/kast/recipes.md").read_text(encoding="utf-8")
        find = recipes.split("#topic/declarations/find\n", 1)[1].split("\n## ", 1)[0]
        self.assertIn(
            "kast find deleteByPrefix --in src/main/kotlin/demo/Store.kt "
            "--relation-in src/test/kotlin/demo/StoreTest.kt --fields lines,tests --max-uses 3",
            find,
        )
        self.assertIn("assertions", find)

    def test_find_recipe_reports_search_coverage_and_verification_separately(self):
        recipes = (PLUGIN / "skills/kast/recipes.md").read_text(encoding="utf-8")
        find = recipes.split("#topic/declarations/find\n", 1)[1].split("\n## ", 1)[0]
        self.assertIn("3 of 11 uses", find)
        self.assertIn("existing tests", find)
        self.assertIn("new cases", find)
        self.assertIn("compilation alone", find)
        self.assertIn("final patch", find)

    def test_codex_receives_bounded_context_with_absolute_paths(self):
        with tempfile.TemporaryDirectory(prefix="kast context $ literal ") as temporary:
            workspace = Path(temporary).resolve()
            result = subprocess.run(
                [sys.executable, str(PLUGIN / "hooks/session_start.py"), "codex"],
                input=json.dumps({"cwd": str(workspace)}),
                cwd=workspace,
                capture_output=True,
                text=True,
                timeout=10,
                check=False,
            )
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual("", result.stderr)
            output = json.loads(result.stdout)
            self.assertEqual(["hookSpecificOutput"], list(output))
            context = output["hookSpecificOutput"]
            self.assertEqual("SessionStart", context["hookEventName"])
            text = context["additionalContext"]
            self.assertLessEqual(len(text.encode()), 8192)
            self.assertIn("Use `kind` `class` for interfaces", text)
            self.assertIn("A missing `directory` returns a complete, empty result", text)
            for clause in (
                "Apply the task's source-set and path exclusions before each read batch",
                "Remove duplicate paths and reuse unchanged source reads",
                "Keep intermediate results inside it",
                "Keep requested matches and failures",
                "Read only the needed section or named example for unfamiliar shapes",
                "Incomplete results and scope qualifications do not prove absence. Preserve them",
                "Use `find` with a simple `name`",
                "Use `source` with its default `ANCHOR`",
                "Read the bundled Kast skill",
            ):
                self.assertIn(clause, text)
            brief = (PLUGIN / "references/onboarding.md").read_text().rstrip()
            self.assertTrue(text.startswith(brief + "\nWorkspace: "))
            self.assertIn(json.dumps(str(PLUGIN / "references/query-examples.json")), text)
            self.assertIn(json.dumps(str(workspace)), text)
            self.assertEqual([], list(workspace.iterdir()))

    def test_missing_resource_rejects_without_partial_context(self):
        with tempfile.TemporaryDirectory() as temporary:
            plugin = Path(temporary) / "plugin"
            shutil.copytree(PLUGIN, plugin)
            (plugin / "references/query-schema.json").unlink()
            result = subprocess.run(
                [sys.executable, str(plugin / "hooks/session_start.py"), "codex"],
                input=json.dumps({"cwd": temporary}),
                cwd=temporary,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(1, result.returncode)
            self.assertEqual("", result.stdout)
            self.assertEqual(
                {"stage": "KAST_SESSION_CONTEXT", "outcome": "RESOURCE_REJECTED"},
                json.loads(result.stderr),
            )

    def test_malformed_or_relative_workspace_rejects_without_context(self):
        for event in (
            "not json",
            "[]",
            "{}",
            '{"cwd":"relative"}',
            '{"cwd":true}',
            " " * 65537,
        ):
            with self.subTest(event=event[:40]):
                result = subprocess.run(
                    [sys.executable, str(PLUGIN / "hooks/session_start.py"), "codex"],
                    input=event,
                    capture_output=True,
                    text=True,
                    check=False,
                    timeout=10,
                )
                self.assertEqual(1, result.returncode)
                self.assertEqual("", result.stdout)
                self.assertEqual("INVALID_EVENT", json.loads(result.stderr)["outcome"])

    def test_oversized_or_linked_resources_reject_without_context(self):
        with tempfile.TemporaryDirectory() as temporary:
            plugin = Path(temporary) / "plugin"
            shutil.copytree(PLUGIN, plugin)
            brief = plugin / "references/onboarding.md"
            brief.write_text("a" * 8192)
            command = [sys.executable, str(plugin / "hooks/session_start.py"), "codex"]
            event = json.dumps({"cwd": temporary})
            oversized = subprocess.run(
                command, input=event, capture_output=True, text=True, check=False, timeout=10
            )
            self.assertEqual(1, oversized.returncode)
            self.assertEqual("", oversized.stdout)
            self.assertEqual("CONTEXT_TOO_LARGE", json.loads(oversized.stderr)["outcome"])
            brief.unlink()
            brief.symlink_to(PLUGIN / "references/onboarding.md")
            linked = subprocess.run(
                command, input=event, capture_output=True, text=True, check=False, timeout=10
            )
            self.assertEqual(1, linked.returncode)
            self.assertEqual("", linked.stdout)
            self.assertEqual("RESOURCE_REJECTED", json.loads(linked.stderr)["outcome"])

    def test_manifest_commands_work_with_minimal_host_path(self):
        with tempfile.TemporaryDirectory() as temporary:
            workspace = Path(temporary).resolve()
            home = workspace / "home"
            binary = home / ".local/bin/kast"
            binary.parent.mkdir(parents=True)
            binary.write_text(
                f"#!{sys.executable}\n"
                "import json, sys\n"
                "from dataclasses import asdict, dataclass\n"
                "@dataclass(frozen=True)\n"
                "class HookAccepted:\n"
                "    pass\n"
                "assert sys.argv[1:4] == ['--internal-entrypoint=query', 'hook', 'session-start']\n"
                "assert sys.argv[4:] == ['--host', 'agent']\n"
                "assert json.load(sys.stdin)['cwd']\n"
                "print(json.dumps(asdict(HookAccepted())))\n"
            )
            binary.chmod(0o755)
            environment = {
                "HOME": str(home),
                "PATH": "/usr/bin:/bin",
                "PLUGIN_ROOT": str(PLUGIN),
            }
            hooks = json.loads((PLUGIN / "hooks/hooks.json").read_text())["hooks"]["SessionStart"]
            command = hooks[0]["hooks"][0]["command"]
            self.assertNotIn("uv ", command)
            result = subprocess.run(
                ["/bin/bash", "-c", command],
                cwd=workspace,
                env=environment,
                input=json.dumps({"cwd": str(workspace)}),
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual({}, json.loads(result.stdout))
            self.assertEqual("", result.stderr)

    def test_retired_hosts_reject_without_context(self):
        for arguments in (["copilot"], ["pi"], ["pi", str(PLUGIN)], ["codex", str(PLUGIN)]):
            with self.subTest(arguments=arguments):
                result = subprocess.run(
                    [sys.executable, str(PLUGIN / "hooks/session_start.py"), *arguments],
                    input=json.dumps({"cwd": str(PLUGIN)}),
                    capture_output=True,
                    text=True,
                    check=False,
                    timeout=10,
                )
                self.assertEqual(1, result.returncode)
                self.assertEqual("", result.stdout)
                self.assertEqual("INVALID_EVENT", json.loads(result.stderr)["outcome"])

    def test_context_script_uses_python39_syntax_without_runtime_dependencies(self):
        source = (PLUGIN / "hooks/session_start.py").read_text()
        ast.parse(source, feature_version=(3, 9))
        self.assertNotIn("pydantic", source)

    def test_agents_use_one_shared_session_command(self):
        hooks = json.loads((PLUGIN / "hooks/hooks.json").read_text())["hooks"]["SessionStart"]
        self.assertEqual(1, len(hooks))
        self.assertEqual(1, len(hooks[0]["hooks"]))
        self.assertTrue(hooks[0]["hooks"][0]["command"].endswith("kast --internal-entrypoint=query hook session-start --host agent"))
        self.assertLessEqual(hooks[0]["hooks"][0]["timeout"], 90)

    def test_copilot_and_pi_run_the_same_passive_command(self):
        shared = json.loads((PLUGIN / "hooks/hooks.json").read_text())["hooks"]["SessionStart"]
        command = shared[0]["hooks"][0]["command"].removesuffix(" --host agent")
        copilot = json.loads((PLUGIN / "hooks.json").read_text())
        self.assertEqual({"version", "hooks"}, set(copilot))
        self.assertEqual(1, copilot["version"])
        (hook,) = copilot["hooks"]["sessionStart"]
        self.assertEqual(f"{command} --host plain", hook["bash"])
        self.assertLessEqual(hook["timeoutSec"], 90)
        package = json.loads((PLUGIN / "package.json").read_text())
        for extension in package["pi"]["extensions"]:
            self.assertTrue((PLUGIN / extension).is_file(), extension)
        for skills in package["pi"]["skills"]:
            self.assertTrue((PLUGIN / skills / "kast/SKILL.md").is_file(), skills)


if __name__ == "__main__":
    unittest.main()
