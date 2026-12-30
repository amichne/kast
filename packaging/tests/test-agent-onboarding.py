"""Examine the shipped skill text, and run the configured session hook command."""

from __future__ import annotations

import json
import re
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

    def test_each_link_in_the_skill_names_a_heading_that_it_ships(self):
        skill = PLUGIN / "skills/kast"
        for source in ("SKILL.md", "recipes.md", "public-cli.md"):
            text = (skill / source).read_text(encoding="utf-8")
            for target, anchor in re.findall(r"\]\(([\w-]*(?:\.md)?)#([^)]+)\)", text):
                shipped = (skill / (target or source)).read_text(encoding="utf-8")
                headings = re.findall(r"^#+ (.+)$", shipped, re.MULTILINE)
                slugs = {
                    re.sub(r"[^\w\- ]", "", heading.lower()).replace(" ", "-")
                    for heading in headings
                }
                with self.subTest(source=source, target=target, anchor=anchor):
                    self.assertIn(anchor, slugs)

    def test_skill_names_the_command_for_each_whole_set(self):
        text = (PLUGIN / "skills/kast/SKILL.md").read_text(encoding="utf-8")
        for command in (
            "--return-type",
            "--library",
            "--not-called-in DIR",
            "kast rule check",
            "kast edit plan-call-replacement",
        ):
            self.assertIn(command, text)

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

    def test_test_selection_routes_to_connected_caller_sites_and_partial_coverage(self):
        directory = PLUGIN / "skills/kast"
        skill = (directory / "SKILL.md").read_text(encoding="utf-8")
        self.assertIn("recipes.md#trace-a-test-to-a-change", skill)
        recipes = (directory / "recipes.md").read_text(encoding="utf-8")
        trace = recipes.split("## Trace a test to a change\n", 1)[1].split("\n## ", 1)[0]
        self.assertIn("--relation callers --depth", trace)
        for field in (
            "walk.subject", "ref", "edge.from", "edge.site.file", "edge.site.line",
            "signature.qualified_identity", "signature.value_parameters", "completeness.state",
        ):
            self.assertIn(f"`{field}`", trace)
        self.assertIn("overload", trace)
        self.assertIn("implicit", trace)
        self.assertIn("exit 10", trace)
        self.assertIn("shorter", trace)

    def test_manifest_commands_work_with_minimal_host_path(self):
        with tempfile.TemporaryDirectory() as temporary:
            workspace = Path(temporary).resolve()
            home = workspace / "home"
            binary = home / ".local/share/kast/installation/share/kast/libexec/kast-management"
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

    def test_agents_use_one_shared_session_command(self):
        hooks = json.loads((PLUGIN / "hooks/hooks.json").read_text())["hooks"]["SessionStart"]
        self.assertEqual(1, len(hooks))
        self.assertEqual(1, len(hooks[0]["hooks"]))
        self.assertTrue(hooks[0]["hooks"][0]["command"].endswith(" --internal-entrypoint=query hook session-start --host agent"))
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
