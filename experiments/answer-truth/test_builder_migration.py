"""Exercise the builder migration as an agent sees it and as Promptfoo grades it."""

import unittest
from collections import Counter

import overload_migration as m
from name_frequency import Arm


class BuilderTest(unittest.TestCase):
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
