#!/usr/bin/env python3
"""The docs lane retains the parser, terminology tests, and installer-example checks."""

import json
import unittest
from pathlib import Path

from verify_documentation import commands


class DocumentationProofTest(unittest.TestCase):
    def test_installer_examples_keep_their_offline_consumer_without_product_assembly(self):
        self.assertIn(
            ("uv", "run", "--locked", "--project", "packaging", "python", "packaging/tests/test-installer-entrypoint.py"),
            commands(()),
        )
        self.assertEqual([], [command for command in commands(()) if "gradlew" in command[0]])

    def test_navigation_lists_exactly_the_four_public_pages(self):
        config = json.loads(Path("docs/public/docs.json").read_text())
        pages = [page for group in config["navigation"]["groups"] for page in group["pages"]]
        self.assertEqual(["index", "use", "callbacks", "reference"], pages)
        for page in pages:
            self.assertTrue(Path("docs/public", f"{page}.mdx").is_file(), page)
        for redirect in config["redirects"]:
            self.assertIn(redirect["destination"], {"/", "/use", "/callbacks", "/reference"}, redirect["source"])

    def test_glossary_proof_retains_all_consumed_prose_and_projection_checks(self):
        self.assertEqual(
            (
                "uv",
                "run",
                "--locked",
                "--project",
                "docs/internal/tooling",
                "python",
                "docs/internal/tooling/check_glossary.py",
                "docs/glossary.json",
                "README.md",
                "docs",
                "guidance",
                "AGENTS.md",
                "kotlin/apps/control/AGENTS.md",
                "--check-render",
                "docs/GLOSSARY.md",
            ),
            commands(("AGENTS.md", "kotlin/apps/control/AGENTS.md"))[-1],
        )

    def test_parser_and_existing_documentation_tests_precede_prose_validation(self):
        plan = commands(("AGENTS.md",))
        self.assertEqual(
            ("npm", "ci", "--ignore-scripts", "--engine-strict", "--prefix", "docs/internal/tooling/markdown"), plan[0]
        )
        self.assertEqual(("npm", "run", "check", "--prefix", "docs/internal/tooling/markdown"), plan[1])
        self.assertEqual(("uv", "run", "--locked", "--project", "docs/internal/tooling", "pytest", "-c", "docs/internal/tooling/pyproject.toml", "docs/internal/tooling", "docs/internal/tests"), plan[2])


if __name__ == "__main__":
    unittest.main()
