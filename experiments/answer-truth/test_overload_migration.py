"""Pass the expected patch and nearest wrong edits through the actual Promptfoo assertion."""

import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import overload_migration as m
import overload_session as session
from name_frequency import Arm


class MigrationTest(unittest.TestCase):
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.clean, self.work = root / "clean", root / "work"
        self.clean.mkdir()
        self.work.mkdir()
        self.before = '/* 🍰 */ a.get(i); b.get(j); c.get(k);\n'
        (self.clean / "Use.java").write_text(self.before)
        file = "src/test/java/Use.java"
        self.batch = m.Batch("sample-get", tuple(
            m.Target("src/main/java/Api.java", i, "get", alias, (m.Site(file, 1, col),))
            for i, (alias, col) in enumerate([("getForInt", 11), ("getForInteger", 21)], 1)
        ), 1)
        key = patch.object(m, "catalog", return_value={self.batch.name: self.batch})
        key.start()
        self.addCleanup(key.stop)
        [self.test] = m.generate_tests()

    def grade(self, body: str) -> dict:
        (self.work / "Use.java").write_text(body)
        result = m.extract(self.batch, self.clean, self.work)
        return m.get_assert(result.encode(), self.test)

    def test_exact_patch_miss_extra_wrong_same_line_and_unrelated_change(self) -> None:
        good = '/* 🍰 */ a.getForInt(i); b.getForInteger(j); c.get(k);\n'
        self.assertTrue(self.grade(good)["pass"])
        for body, expected in [
            (good.replace("getForInt(", "get("), "1 missed"),
            (good.replace("c.get(", "c.getForInt("), "1 extra"),
            (good.replace("getForInteger", "getForInt"), "1 extra"),
            (good.replace("j)", "k)"), "1 invalid"),
            (good.replace("\n", "\r\n"), "1 invalid"),
            (self.before, "2 missed"),
        ]:
            with self.subTest(body=body):
                result = self.grade(body)
                self.assertFalse(result["pass"])
                self.assertIn(expected, result["reason"])
        (self.work / "new").symlink_to(self.clean / "Use.java")
        self.assertFalse(self.grade(good)["pass"])

    def test_only_public_declarations_and_task_reach_the_model(self) -> None:
        self.assertEqual({"case_id", "task"}, set(self.test["vars"]))
        self.assertIn("getForInteger", self.test["vars"]["task"])
        self.assertNotIn("Use.java", str(self.test))
        self.assertNotIn("evidence/", m.instructions(self.batch, Arm.SOURCE))
        self.assertIn("evidence/", m.instructions(self.batch, Arm.KAST))
        with self.assertRaises(ValueError):
            m.get_assert("invalid=0", {"vars": {"case_id": "sample-get", "task": "different"}})

    def test_replay_requires_one_receipt_for_the_selected_arm_and_task(self) -> None:
        table = self.work / "results.tsv"
        task = self.test["vars"]["task"]
        receipt = session.control(self.batch, Arm.SOURCE, m.Patch(self.batch.edits))
        with patch.dict(os.environ, OVERLOAD_SUBMISSIONS=str(table)):
            session.write([receipt], table)
            def replay(arm):
                return m.call_api(task, {"config": {"arm": arm}}, self.test)["output"]
            self.assertTrue(m.get_assert(replay("source"), self.test)["pass"])
            with self.assertRaises(ValueError):
                replay("kast")
            table.unlink()
            session.write([receipt, receipt], table)
            with self.assertRaises(ValueError):
                replay("source")


class FrozenTest(unittest.TestCase):
    def test_catalog_matches_the_registration(self) -> None:
        cases = list(m.catalog().values())
        self.assertEqual(28, len(cases))
        self.assertEqual(7, len(m.screen(cases)))
        self.assertEqual(3096, sum(len(b.edits) for b in cases))
        self.assertEqual(3096, len({(b.project, e.site) for b in cases for e in b.edits}))
        self.assertEqual(3061, sum(b.untouched for b in cases))
        for case in cases:
            self.assertGreater(case.untouched, 0)
            self.assertGreater(len(case.targets), 4)
            self.assertGreater(len({(label, site.file, site.line) for site, label in case.edits}), 56)
            self.assertEqual(len(case.targets), len({t.alias for t in case.targets}))
            patch = m.Patch(case.edits)
            self.assertEqual(patch, m.Patch.decode(patch.encode()))
