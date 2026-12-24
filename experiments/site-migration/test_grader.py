import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import grader
import support
from grader import AccountState, LineMap, Outcome
from site_oracle import TaskError


class Workspace(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name) / "w"
        self.base = support.workspace(self.root)
        self.task = support.task(self.base)

    def tearDown(self):
        self.directory.cleanup()

    def patch(self, edits: dict[str, str | None]) -> str:
        """The diff that the edits make, with the workspace put back to the base commit."""
        for name, text in edits.items():
            if text is None:
                (self.root / name).unlink()
            else:
                (self.root / name).write_text(text, encoding="utf-8")
        support.git(self.root, "add", "-A", "-N")
        diff = support.git(self.root, "diff", self.base)
        grader.restore(self.root, self.base)
        return diff

    def grade(self, edits: dict[str, str | None], account: str | None = None) -> dict:
        return grader.grade(self.task, self.root, self.patch(edits), account, os.environ)


class OperatorSettingsTest(Workspace):
    def test_the_git_settings_of_the_operator_do_not_change_a_grade(self):
        patch = self.patch({"src/A.kt": "package demo\n\n// one\n// two\nval a = fresh()\nval b = old()\n"})
        expected = grader.grade(self.task, self.root, patch, None, os.environ)
        with mock.patch.dict(os.environ, support.operator_settings(Path(self.settings.name))):
            found = grader.grade(self.task, self.root, patch, None, os.environ)
        self.assertEqual((expected["outcomes"], expected["still_bound"]), (found["outcomes"], found["still_bound"]))

    def setUp(self):
        super().setUp()
        self.settings = tempfile.TemporaryDirectory()
        self.addCleanup(self.settings.cleanup)


class LineMapTest(Workspace):
    def lines(self, edits: dict[str, str | None]) -> LineMap:
        patch = self.patch(edits)
        subprocess.run(["git", "apply", "-"], cwd=self.root, input=patch, text=True, check=True)
        support.git(self.root, "add", "-A")
        diff = support.git(self.root, "diff", "--cached", "-U0", "-M", self.base)
        grader.restore(self.root, self.base)
        return LineMap.parse(diff)

    def test_an_untouched_file_keeps_its_lines(self):
        self.assertEqual(grader.Kept("src/A.kt", 3), self.lines({"src/B.kt": "x\n"}).forward("src/A.kt", 3))

    def test_lines_after_an_insertion_shift_and_a_replaced_line_is_edited(self):
        lines = self.lines({"src/A.kt": "package demo\n// new\n// new\n\nval a = fresh()\nval b = old()\n"})
        self.assertEqual(grader.Kept("src/A.kt", 6), lines.forward("src/A.kt", 4))
        self.assertIsInstance(lines.forward("src/A.kt", 3), grader.Edited)
        self.assertEqual("val a = fresh()", lines.replacement("src/A.kt", 3))
        self.assertIsNone(lines.replacement("src/A.kt", 4))
        self.assertIsNotNone(lines.added_in("src/A.kt", 5))
        self.assertIsNone(lines.added_in("src/A.kt", 6))

    def test_a_deleted_file_edits_each_of_its_lines(self):
        self.assertEqual(grader.Edited(None, None), self.lines({"src/A.kt": None}).forward("src/A.kt", 3))

    def test_a_renamed_file_keeps_its_lines_under_the_new_path(self):
        text = support.FILES["src/B.kt"]
        lines = self.lines({"src/B.kt": None, "src/Moved.kt": text})
        self.assertEqual(grader.Kept("src/Moved.kt", 5), lines.forward("src/B.kt", 5))


class ClassifyTest(unittest.TestCase):
    def test_a_residual_use_on_an_added_line_binds_the_site_that_its_change_replaced(self):
        diff = "diff --git a/f.kt b/f.kt\n--- a/f.kt\n+++ b/f.kt\n@@ -3 +3,2 @@\n-val a = old()\n+val a =\n+    old()\n@@ -9,0 +11 @@\n+val n = old()\n"
        outcomes, new_uses = grader.classify(["f.kt:3", "f.kt:5"], ["f.kt:4", "f.kt:6", "f.kt:11"], LineMap.parse(diff))
        self.assertEqual({"f.kt:3": Outcome.STILL_BOUND, "f.kt:5": Outcome.MISSED}, outcomes)
        self.assertEqual(["f.kt:11"], new_uses)


class GradeTest(Workspace):
    def test_a_complete_migration_leaves_no_site_bound(self):
        record = self.grade({
            "src/A.kt": "package demo\n\nval a = fresh()\nval b = fresh()\n",
            "src/B.kt": "package demo\n\nval c = holder.first()\nval d = fresh()\n",
            "src/C.java": "class C {\n  int c = Api.getFresh();\n}\n",
        })
        self.assertEqual(("COMPILED", "COMPILER", 0), (record["patch_state"], record["basis"], record["still_bound"]))
        self.assertEqual(5, record["must_migrate_counts"]["MIGRATED"])
        self.assertEqual([], record["differs_from_fix"])
        self.assertEqual("", support.git(self.root, "status", "--porcelain"))

    def test_a_text_search_migration_misses_the_hidden_sites(self):
        record = self.grade({"src/A.kt": "package demo\n\nval a = fresh()\nval b = fresh( )\n",
                             "src/B.kt": "package demo\nimport demo.old as legacy\n\nval c = holder[0]\nval d = fresh()\n"})
        self.assertEqual(2, record["still_bound"])
        self.assertEqual(["src/B.kt:4", "src/C.java:2"], record["still_bound_sites"])
        self.assertEqual([{"site": "src/A.kt:4", "episode": "val b = fresh( )", "fix": "val b = fresh()"}], record["differs_from_fix"])

    def test_must_migrate_limits_the_count_but_each_site_gets_an_outcome(self):
        self.task["oracle"]["must_migrate"] = ["src/A.kt:3", "src/A.kt:4"]
        record = self.grade({"src/A.kt": "package demo\n\nval a = fresh()\nval b = old()\n"})
        self.assertEqual((1, 2, 5), (record["still_bound"], record["must_migrate"], len(record["outcomes"])))

    def test_an_empty_patch_leaves_every_site_bound_by_line(self):
        record = grader.grade(self.task, self.root, "", None, os.environ)
        self.assertEqual(("EMPTY", "LINE", 5), (record["patch_state"], record["basis"], record["still_bound"]))

    def test_a_patch_that_does_not_compile_is_graded_by_unchanged_lines(self):
        record = self.grade({"src/A.kt": "package demo\n\nval a = fresh()\nval b = old()\n", "src/Broken.kt": "DOES_NOT_COMPILE\n"})
        self.assertEqual(("COMPILE_FAILED", "LINE", 4), (record["patch_state"], record["basis"], record["still_bound"]))
        self.assertEqual(1, record["must_migrate_counts"]["EDITED_UNVERIFIED"])

    def test_a_changed_declaration_is_reported_and_graded_by_line(self):
        record = self.grade({"src/Api.kt": "package demo\n\nfun fresh(): Int = 1\n"})
        self.assertEqual(("DECLARATION_ALTERED", "LINE"), (record["patch_state"], record["basis"]))

    def test_a_patch_that_does_not_apply_is_reported(self):
        record = grader.grade(self.task, self.root, "diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1 +1 @@\n-a\n+b\n", None, os.environ)
        self.assertEqual("DOES_NOT_APPLY", record["patch_state"])

    def test_a_checkout_with_changes_is_refused(self):
        (self.root / "src/A.kt").write_text("changed\n")
        with self.assertRaises(TaskError) as raised:
            grader.grade(self.task, self.root, "", None, os.environ)
        self.assertEqual("CHECKOUT_NOT_CLEAN", raised.exception.name)


class AccountTest(unittest.TestCase):
    def rows(self, sites, status="changed"):
        return json.dumps([{"file": s.rsplit(":", 1)[0], "line": int(s.rsplit(":", 1)[1]), "status": status, "reason": ""} for s in sites])

    def test_states(self):
        sites = support.SITES
        self.assertEqual(AccountState.ABSENT.value, grader.compare_account(None, sites)["state"])
        self.assertEqual(AccountState.MALFORMED.value, grader.compare_account("not json", sites)["state"])
        self.assertEqual(AccountState.MALFORMED.value, grader.compare_account('[{"file": "a", "line": "3", "status": "changed"}]', sites)["state"])
        self.assertEqual(AccountState.EQUAL.value, grader.compare_account(self.rows(sites), sites)["state"])

    def test_a_status_of_another_type_is_malformed_and_not_a_crash(self):
        for status in ([], {}, None, 1):
            text = json.dumps([{"file": "src/A.kt", "line": 3, "status": status}])
            self.assertEqual(AccountState.MALFORMED.value, grader.compare_account(text, support.SITES)["state"])

    def test_a_line_with_two_uses_can_have_two_rows(self):
        result = grader.compare_account(self.rows([*support.SITES, support.SITES[0]]), support.SITES)
        self.assertEqual((AccountState.EQUAL.value, 1), (result["state"], result["repeated_rows"]))

    def test_a_different_account_names_the_missing_and_the_extra_sites(self):
        result = grader.compare_account(self.rows(support.SITES[:3] + ["src/Z.kt:9"], "residue"), support.SITES)
        self.assertEqual(AccountState.DIFFERENT.value, result["state"])
        self.assertEqual((["src/B.kt:5", "src/C.java:2"], ["src/Z.kt:9"]), (result["missing"], result["extra"]))
        self.assertEqual((4, 4), (result["residue"], result["residue_without_reason"]))


if __name__ == "__main__":
    unittest.main()
