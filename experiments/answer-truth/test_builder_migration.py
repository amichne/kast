"""Exercise the builder migration as an agent sees it and as Promptfoo grades it."""

import tempfile
import unittest
from collections import Counter
from pathlib import Path

import builder_oracle
import overload_migration as m
from name_frequency import Arm


class BuilderTest(unittest.TestCase):
    def test_only_the_selected_method_is_copied_and_the_old_one_remains(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "Example.kt"
            source = (
                "class Example {\n  class Builder {\n"
                "    public fun add(\n      s: String,\n    ): Builder = apply {\n      println(s)\n    }\n"
                "    public fun add(i: Int) = this\n  }\n}\n"
            )
            file.write_text(source)
            builder_oracle.clone_methods(file, {3: ("add", "addString")})
            result = file.read_text()
            self.assertEqual(2, result.count("println(s)"))
            self.assertEqual(1, result.count("i: Int"))
            self.assertIn("public fun addString(", result)
            self.assertIn("public fun add(", result)

    def test_marker_avoids_multiline_deprecation_and_overrides(self):
        headers = ["    @Deprecated(", '      "removed",', "    )", "    public fun old() = 1", "",
                   "    public override fun notOwned() = 1", "    public fun valid() = 1"]
        self.assertEqual(["valid"], [d.name for d in builder_oracle.eligible({"Api.kt": headers})])

    def test_scopes_are_disjoint_and_answer_keys_stay_private(self):
        batches = m.builders()
        self.assertEqual(14, len(batches))
        self.assertEqual(2065, sum(len(b.edits) for b in batches.values()))
        self.assertEqual(167, sum(len(b.targets) for b in batches.values()))
        self.assertEqual(46, len({(t.file, t.line) for b in batches.values() for t in b.targets}))
        files = Counter(f for b in batches.values() for f in b.files)
        self.assertEqual({1}, set(files.values()))
        for test in m.builder_tests():
            batch = m.question(test)
            query = test["vars"]["task"]
            self.assertGreater(len(batch.edits), 56)
            self.assertGreater(len(batch.targets), 4)
            self.assertIn("Kotlin", query)
            self.assertNotIn("evidence/", query)
            self.assertIn("evidence/", m.instructions(batch, Arm.KAST))
            for file in batch.files:
                self.assertIn(file, query)
            for site, _ in batch.edits:
                self.assertIn(site.file, batch.files)
                self.assertNotIn(f"{site.file}:{site.line}", query)
            self.assertTrue(m.get_assert(m.Patch(batch.edits).encode(), test)["pass"])
            edited = set(batch.edits)
            site, label = edited.pop()
            edited.add(m.Edit(site, "F01" if label != "F01" else "F02"))
            self.assertFalse(m.get_assert(m.Patch(frozenset(edited)).encode(), test)["pass"])

    def test_screen_is_stratified_before_the_runs(self):
        self.assertEqual(m.builder_screen(), [
            "kotlinpoet-ParameterSpecTest", "kotlinpoet-MemberNameTest",
            "kotlinpoet-LineWrappingTest", "kotlinpoet-JvmAnnotationsTest",
        ])
