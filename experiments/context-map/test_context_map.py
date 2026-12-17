import re
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from context_map import (
    HERE,
    Catalog,
    Document,
    Reason,
    Rejection,
    load,
    parse,
    validate_reads,
    count_tokens,
)


class HeadingTests(unittest.TestCase):
    def test_read_inherits_only_ancestor_leads(self):
        doc = parse(
            "a.md",
            """---
name: example
---
# Tasks
Always check scope.
## Prepare
Unrelated setup.
## Verify
Check completeness.
### No matches
Require a complete result.
### Matches
Report locations.
""",
        )
        self.assertIsInstance(doc, Document)
        self.assertEqual(
            doc.read("no-matches"),
            """# Tasks
Always check scope.

## Verify
Check completeness.

### No matches
Require a complete result.""",
        )
        self.assertEqual(
            doc.read("verify"), "# Tasks\nAlways check scope.\n\n## Verify\nCheck completeness."
        )

    def test_fenced_examples_do_not_create_routes(self):
        doc = parse("a.md", "# A\n````sh\n# fake\n```\n## fake\n````\n~~~\n# fake\n~~~\n## Real\n")
        self.assertEqual([s.slug for s in doc.sections], ["a", "real"])
        self.assertEqual(doc.sections[1].start, 9)

    def test_heading_contract(self):
        for text, reason in [
            ("# A\n### skipped", Reason.HEADER),
            ("# A\n## Bad\n### X\n#### Y", Reason.HEADER),
            ("# A\n# B", Reason.HEADER),
            ("# A\n## One!\n## one", Reason.DUPLICATE),
            ("# A\n```sh\n# B", Reason.HEADER),
            ("# A\n## !!!", Reason.HEADER),
            ("# A\n" + "x\n" * 24, Reason.BUDGET),
            ("# A\nIntro\n## Task\nDo it.\n### Unlabeled\nText", Reason.HEADER),
            ("# A\nIntro\n## Task\n```sh\nx\n```", Reason.HEADER),
            ("# A\nIntro\n## Task\n### Example — Test\nx", Reason.HEADER),
        ]:
            with self.subTest(text=text):
                self.assertEqual(parse("a.md", text, skill=True).reason, reason)

    def test_byte_limit_includes_ancestors_utf8_and_final_newline(self):
        shared = "# A\n" + "é" * 500 + "\n\n## Task\n"
        body = shared + "b" * (1791 - len(shared.encode()))
        self.assertIsInstance(parse("a.md", body, skill=True), Document)
        self.assertEqual(
            parse("a.md", body + "b", skill=True), Rejection(Reason.BUDGET, "a.md#task")
        )

    def test_token_limit_rejects_a_single_long_line_without_truncation(self):
        exact = parse("small.md", "# A\n" + " a" * 380, skill=True)
        over = parse("large.md", "# A\n" + " a" * 381, skill=True)
        accepted = validate_reads([exact, over], {"small.md"})
        self.assertEqual(accepted[0].read("a"), "# A\n" + " a" * 380)
        self.assertEqual(accepted[1].read("a").reason, Reason.BUDGET)
        rejected = validate_reads([over], {"large.md"})
        self.assertEqual(rejected.reason, Reason.BUDGET)
        self.assertIn("385 tokens", rejected.location)

    def test_scope_matches_path_components(self):
        guides = tuple(
            parse(p, "# Guide\n## Scope")
            for p in ("AGENTS.md", "app/AGENTS.md", "app/src/AGENTS.md", "app/src2/AGENTS.md")
        )
        catalog = Catalog(guides, (), ())
        self.assertEqual(
            catalog.scope("app/src/File.kt"), "AGENTS.md\napp/AGENTS.md\napp/src/AGENTS.md"
        )
        self.assertEqual(catalog.scope("apple/File.kt"), "AGENTS.md")
        self.assertEqual(catalog.scope("../outside").reason, Reason.SOURCE)

    def test_overflow_is_never_partial_success(self):
        self.assertEqual(Catalog((), ("x",) * 201, ()).render().reason, Reason.BUDGET)
        self.assertEqual(Catalog((), ("x",) * 101, ()).render(True).reason, Reason.BUDGET)
        self.assertEqual(Catalog((), ("x" * 20000,), ()).render().reason, Reason.BUDGET)


class TagTests(unittest.TestCase):
    def test_nearest_namespace_wins_and_siblings_reset(self):
        doc = parse(
            "a.md",
            """---
tags: [Kast, topic/root]
---
# Recipes
#surface/recipes
Check scope.
## Query
#topic/query #topic/verdict
Check the result.
### Example — Request
#topic/query/request
```sh
#not-a-tag
```
### Details — Verdict
Read the verdict.
## Retry
Reopen.
""",
            skill=True,
        )
        root, task, example, details, retry = doc.sections
        self.assertEqual(root.tags, ("kast", "kind/skill", "surface/recipes", "topic/root"))
        self.assertEqual(
            task.tags, ("kast", "kind/task", "surface/recipes", "topic/query", "topic/verdict")
        )
        self.assertEqual(
            example.tags, ("kast", "kind/example", "surface/recipes", "topic/query/request")
        )
        self.assertEqual(
            details.tags,
            ("kast", "kind/details", "surface/recipes", "topic/query", "topic/verdict"),
        )
        self.assertEqual(retry.tags, ("kast", "kind/task", "surface/recipes", "topic/root"))
        body = doc.read(example.slug)
        self.assertIn("#not-a-tag", body)
        self.assertNotIn("#topic", body)
        self.assertNotIn("#surface", body)

    def test_invalid_metadata(self):
        for line in ["#topic/", "#tag #TAG", "#bad word", "#a//b"]:
            with self.subTest(line=line):
                self.assertEqual(parse("a.md", "# A\n" + line).reason, Reason.TAG)
        self.assertEqual(parse("a.md", "---\ntags: [a]\ntags: [b]\n---\n# A").reason, Reason.TAG)
        self.assertEqual(parse("a.md", "# A\n#topic/test", skill=True).reason, Reason.HEADER)

    def test_tag_query_is_a_union_of_complete_paths(self):
        doc = parse(
            "AGENTS.md",
            """---
tags:
  - "Kast"
---
# A
#topic/apis
## B
#topic/api/client #area/cli
### Child
Content.
## C
#topic/api
""",
        )
        catalog = Catalog((doc,), (), ())
        self.assertIn("#kind/guide 4", catalog.tags())
        self.assertIn("#kast 4", catalog.tags())
        self.assertIn("#topic/api/client 2", catalog.tags())
        found = catalog.search(["#TOPIC/api", "area/cli"])
        self.assertEqual(found, catalog.search(["area/cli", "topic/api", "topic/api"]))
        self.assertEqual(
            [line.split()[0] for line in found.splitlines()[1:]],
            ["AGENTS.md#b", "AGENTS.md#c", "AGENTS.md#child"],
        )
        self.assertEqual(catalog.search(["topic/api"]).splitlines()[1], "AGENTS.md#c  #topic/api")
        self.assertEqual(catalog.search(["topic/api", "topic/apis"]).splitlines()[0], "1–4 of 4")
        self.assertEqual(catalog.search(["topic/absent"]), "0–0 of 0")
        self.assertEqual(catalog.search(["topic//api"]).reason, Reason.TAG)
        self.assertEqual(catalog.tags("AGENTS.md#unknown").reason, Reason.UNKNOWN)
        self.assertEqual(
            catalog.search(["kast"], limit=1).splitlines()[0], "1–1 of 4 | next --offset 1"
        )
        self.assertEqual(catalog.search(["kast"], limit=2, offset=2).splitlines()[0], "3–4 of 4")
        self.assertEqual(catalog.tags(limit=0).reason, Reason.BUDGET)
        self.assertEqual(catalog.tags(limit=101).reason, Reason.BUDGET)
        self.assertEqual(catalog.search(["kast"], offset=-1).reason, Reason.BUDGET)
        self.assertEqual(catalog.search(["kast"], offset=4).reason, Reason.BUDGET)

    def test_search_marks_source_only_after_readable_sections(self):
        large = parse("a.md", "# Oversized\n" + "x" * 1792)
        small = parse("b.md", "# Readable\nShort.")
        documents = validate_reads([large, small], set())
        catalog = Catalog((), (), tuple(documents))
        self.assertEqual(
            catalog.search(["kind/reference"]).splitlines()[1:],
            [
                "b.md#readable  #kind/reference",
                "a.md#oversized  #kind/reference [source only]",
            ],
        )

    def test_limits_are_configured_and_enforced(self):
        with TemporaryDirectory() as tmp:
            config = Path(tmp) / "test.toml"
            prefix = 'marketplace = ".agents/plugins/marketplace.json"\nresources = []\n[tags]\n'
            for option, reason in [
                ("max_tags = 1", Reason.BUDGET),
                ("per_section = 1", Reason.BUDGET),
                ("page_size = true", Reason.SOURCE),
                ("page_size = 101", Reason.SOURCE),
            ]:
                config.write_text(prefix + option)
                self.assertEqual(load(HERE.parents[1], config).reason, reason)
            config.write_text(prefix + "page_size = 2")
            catalog = load(HERE.parents[1], config)
            self.assertEqual(len(catalog.tags().splitlines()), 3)
            self.assertEqual(len(catalog.search(["kind"]).splitlines()), 3)
            self.assertEqual(len(catalog.tags(limit=3).splitlines()), 4)


class CheckoutTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.catalog = load(HERE.parents[1], HERE / "pilot.toml")

    def test_map_is_reproducible_and_all_addresses_resolve(self):
        second = load(HERE.parents[1], HERE / "pilot.toml")
        compact = self.catalog.render(True)
        full = self.catalog.render()
        self.assertEqual(compact, second.render(True))
        self.assertEqual(full, second.render())
        self.assertLessEqual(len(compact.splitlines()), 100)
        self.assertLessEqual(len(full.splitlines()), 200)
        self.assertIn("hooks agent-tools/hooks/hooks.json", compact)
        self.assertIn("agent-tools/skills/kast/SKILL.md", compact)
        self.assertNotIn("Save the Result", full)
        for doc in (*self.catalog.guides, *self.catalog.documents):
            self.assertIn(doc.path, full)
            for section in doc.sections:
                address = f"{doc.path}#{section.slug}"
                if section.source_only:
                    self.assertFalse(doc.path.startswith("agent-tools/skills/"))
                    self.assertEqual(self.catalog.read(address).reason, Reason.BUDGET)
                    self.assertIn("[source only]", self.catalog.outline(address))
                else:
                    self.assertIsInstance(self.catalog.read(address), str, address)
                if len(doc.sections) > 1:
                    self.assertIn("#" + section.slug, full)
                    if doc.path.startswith("agent-tools/skills/"):
                        self.assertIn("#" + section.slug, compact)

    def test_bundled_skill_fragments_resolve(self):
        for doc in self.catalog.documents:
            if not doc.path.startswith("agent-tools/skills/kast/"):
                continue
            for file, slug in re.findall(r"\]\(([^)#]*?)#([a-z0-9-]+)\)", "\n".join(doc.lines)):
                path = Path(doc.path).with_name(file) if file else Path(doc.path)
                address = f"{path}#{slug}"
                self.assertIsInstance(self.catalog.read(address), str, address)

    def test_github_fragments_also_resolve_as_map_addresses(self):
        base = "agent-tools/skills/kast/public-cli.md#"
        for operation in [self.catalog.read, self.catalog.outline, self.catalog.tags]:
            for label in [
                "example-register-a-callback-pack",
                "details-recover-from-runtime-and-query-failures",
            ]:
                canonical = operation(base + label)
                self.assertIsInstance(canonical, str)
                self.assertEqual(operation(base + label.replace("-", "--", 1)), canonical)

    def test_dispatch_tags_and_examples(self):
        address = "agent-tools/skills/kast/recipes.md#details-distinguish-packages-from-directories"
        self.assertEqual(
            self.catalog.tags(address).splitlines()[1:],
            ["#kast", "#kind/details", "#surface/recipes", "#topic/relations/dispatch/packages"],
        )
        self.assertIn(address, self.catalog.search(["topic/relations/dispatch"]))
        self.assertIn("search TAG", self.catalog.starter())
        expected = {
            d.path + "#" + s.slug
            for d in self.catalog.documents
            for s in d.sections
            if s.slug.startswith("example-")
        }
        results = self.catalog.search(["kind/example"], limit=100)
        self.assertEqual({r.split()[0] for r in results.splitlines()[1:]}, expected)

    def test_starter_and_outline_defer_examples(self):
        starter = self.catalog.starter()
        self.assertLessEqual(len(starter.splitlines()), 48)
        self.assertLessEqual(len(starter.encode()) + 1, 4000)
        self.assertIn("#find-shared-callers-of-a-and-b", starter)
        self.assertNotIn("#example-", starter)
        self.assertNotIn("#details-", starter)
        path = "agent-tools/skills/kast/recipes.md"
        task = path + "#find-shared-callers-of-a-and-b"
        outline = self.catalog.outline(task)
        self.assertIn("#example-intersect-two-caller-sets", outline)
        self.assertNotIn("legacy", outline)
        self.assertNotIn("```", self.catalog.read(task))
        example = self.catalog.read(path + "#example-intersect-two-caller-sets")
        self.assertIn("every result in the recipe is complete", example)
        self.assertIn("kast recipe verdict", example)
        self.assertEqual(self.catalog.outline(path + "#unknown").reason, Reason.UNKNOWN)

    def test_bound_every_admitted_read_and_check_dispatch_regression(self):
        bodies = []
        for doc in (*self.catalog.guides, *self.catalog.documents):
            for section in doc.sections:
                result = self.catalog.read(doc.path + "#" + section.slug)
                if isinstance(result, str):
                    bodies.append(result + "\n")
        self.assertLessEqual(max(len(body.encode()) for body in bodies), 1792)
        self.assertLessEqual(max(count_tokens(bodies)), 384)
        answer = self.catalog.read(
            "agent-tools/skills/kast/recipes.md#find-uses-through-an-interface-and-its-implementations"
        )
        for flag in ("dispatch-sites", "--impl-package", "--site-package"):
            self.assertIn(flag, answer)
        self.assertNotIn("SIGNATURE_UNAVAILABLE", answer)
        self.assertLess(len(answer.encode()), 700)

    def test_callback_tasks_reach_the_rule_and_its_examples(self):
        skill = "agent-tools/skills/kast/"
        guide = "public-cli.md"
        rules = "#define-a-rule-when-asked"
        start = self.catalog.read(skill + "SKILL.md#check-callback-evidence")
        packs = self.catalog.read(skill + guide + "#callback-effect-packs")
        self.assertIn(f"]({guide}{rules})", start)
        self.assertIn(f"]({rules})", packs)
        topic = skill + guide + rules
        authoring = self.catalog.read(topic)
        self.assertIn("kast describe packs.check --section examples --json", authoring)
        self.assertIn("](#callback-effect-packs)", authoring)
        outline = self.catalog.outline(topic)
        self.assertIn("#example-register-a-callback-pack", outline)
        self.assertIn("#example-declare-an-invoker", outline)

    def test_specific_recipe_retains_completion_rule(self):
        result = self.catalog.read(
            "agent-tools/skills/kast/recipes.md#find-shared-callers-of-a-and-b"
        )
        self.assertIn("kast find NAME --fields ref", result)
        self.assertIn("every result in the recipe is complete", result)
        self.assertIn("--intersect", result)
        self.assertNotIn("legacy/", result)
        self.assertLess(len(result.splitlines()), 20)

    def test_unknown_and_ambiguous_reads_fail(self):
        for address in ("README.md", "AGENTS.md#missing", "agent-tools/skills/kast/recipes.md"):
            self.assertEqual(self.catalog.read(address), Rejection(Reason.UNKNOWN, address))

    def test_plugin_selection(self):
        with TemporaryDirectory() as tmp:
            config = Path(tmp) / "test.toml"
            for selection, expected in [
                ("[]", ()),
                ('["missing"]', Rejection(Reason.UNKNOWN, "missing")),
            ]:
                config.write_text(
                    'marketplace = ".agents/plugins/marketplace.json"\nresources = []\nplugins = '
                    + selection
                )
                selected = load(HERE.parents[1], config)
                if isinstance(selected, Catalog):
                    self.assertEqual(selected.plugins, expected)
                    self.assertEqual(selected.documents, ())
                else:
                    self.assertEqual(selected, expected)

    def test_resource_selection_is_explicit(self):
        with TemporaryDirectory() as tmp:
            config = Path(tmp) / "test.toml"
            config.write_text('marketplace = ".agents/plugins/marketplace.json"\nresources = []\n')
            selected = load(HERE.parents[1], config)
        self.assertEqual(
            selected.read("agent-tools/references/onboarding.md").reason, Reason.UNKNOWN
        )
        self.assertIn(
            "kast recipe", selected.read("agent-tools/skills/kast/SKILL.md#review-a-diff")
        )


if __name__ == "__main__":
    unittest.main()
