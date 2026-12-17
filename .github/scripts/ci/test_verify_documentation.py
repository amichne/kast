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

    def test_navigation_reaches_every_public_page_once(self):
        public = Path("docs/public")
        config = json.loads((public / "docs.json").read_text())
        groups = config["navigation"]["groups"]
        pages = [page for group in groups for page in group["pages"]]
        self.assertEqual("index", pages[0])
        self.assertCountEqual(pages, [path.stem for path in public.glob("*.mdx")])
        self.assertTrue(all(group["pages"] for group in groups))

        routes = {"/" if page == "index" else f"/{page}" for page in pages}
        self.assertTrue({"/", "/use", "/callbacks", "/reference"} <= routes)
        for redirect in config["redirects"]:
            self.assertNotIn(redirect["source"], routes)
            self.assertIn(redirect["destination"], routes, redirect["source"])

    def test_question_guide_and_readme_link_directly_to_the_featured_examples(self):
        guide = Path("docs/public/use.mdx").read_text()
        readme = Path("README.md").read_text()
        for page in ("test-calls", "module-boundaries", "review-changes", "value-flow", "lambda-callers"):
            with self.subTest(page=page):
                self.assertIn(f"](/{page})", guide)
                self.assertIn(f"](https://kast.michne.com/{page})", readme)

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
