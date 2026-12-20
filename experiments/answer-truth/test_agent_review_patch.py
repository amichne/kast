"""Reject unapplicable review edits and never substitute the correct list on a missed call."""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_navigation as study
import agent_review_patch as patch
from agent_selection import SOURCE


class ReviewPatchTest(unittest.TestCase):
    def test_editor_distinguishes_call_tokens_from_properties_and_other_declarations(self):
        self.assertEqual(patch.rename_calls("field(arg.field)", "field"), "fieldForMigration(arg.field)")
        self.assertEqual(patch.rename_calls("fun work() = work(1)", "work"), "fun work() = workForMigration(1)")
        self.assertEqual(patch.rename_calls("a.get() + b.get()", "get"), "a.getForMigration() + b.getForMigration()")
        self.assertIsNone(patch.rename_calls("fun work()", "work"))
        self.assertIsNone(patch.rename_calls("rework(1) + v.work", "work"))

    def test_diff_uses_given_sites_even_when_a_plan_is_wrong(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            path = SOURCE / "main/kotlin/Test.kt"
            (root / path).parent.mkdir(parents=True)
            source = "fun thing() = 2\nval x = thing()\nval y = ::thing\nval z = wrong.thing()\n"
            (root / path).write_text(source)
            target = str(path)+":1:thing"
            refs = {target: {str(path)+":3"}}
            changes = patch.diff(root, {target: {str(path)+":4"}}, refs)
            self.assertIn("+fun thingForMigration() = 2", changes)
            self.assertIn("+val y = ::thingForMigration", changes)
            self.assertIn("+val z = wrong.thingForMigration()", changes)
            self.assertNotIn("+val x", changes)
            self.assertEqual((root/path).read_text(), source)
            for loc in [str(path)+":1", str(path)+":99", str(SOURCE/"test/kotlin/Missing.kt")+":1", "../a.kt:1"]:
                with self.subTest(loc=loc):
                    self.assertIsNone(patch.diff(root, {target: {loc}}, refs))

    def test_membership_toggle_and_unanswered(self):
        task = study.Packet("replica01", ("one", "two"))
        original = {"one": {"real", "other"}, "two": {"needed"}, "three": {"outside"}}
        truth = {"one": {"real", "missing"}, "two": {"needed"}, "three": {"correct"}}
        answers = {"A": {"other"}, "B": frozenset()}
        self.assertEqual(patch.revised(task, answers, original, truth),
                         {"one": {"real"}, "two": {"needed"}, "three": {"correct"}})
        answers["A"] = study.Unanswered.UNKNOWN
        self.assertIsNone(patch.revised(task, answers, original, truth))
