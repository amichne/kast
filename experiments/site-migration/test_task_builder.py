import json
import os
import tempfile
import unittest
from unittest import mock
from pathlib import Path

import support
import task_builder


class AdmissionTest(unittest.TestCase):
    def test_the_three_rules(self):
        sites = [f"f{i % 3}.kt:{i}" for i in range(10)]
        self.assertIsNone(task_builder.admission(sites, sites[:1]))
        self.assertRegex(task_builder.admission(sites[:9], sites[:1]), "^FEWER_THAN_10_SITES")
        self.assertRegex(task_builder.admission([f"f.kt:{i}" for i in range(12)], ["f.kt:1"]), "^FEWER_THAN_3_FILES")
        self.assertRegex(task_builder.admission(sites, []), "^NO_INDIRECT_SITE")


class BuildTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.top = Path(self.directory.name)
        self.origin = self.top / "origin"
        extra = "".join(f"val e{i} = old()\n" for i in range(6))
        self.base = support.workspace(self.origin)
        (self.origin / "src/D.kt").write_text("package demo\n" + extra)
        support.git(self.origin, "add", "-A")
        support.git(self.origin, "commit", "-q", "-m", "more uses")
        self.base = support.git(self.origin, "rev-parse", "HEAD").strip()
        self.env = dict(os.environ, JAVA_HOME="unused")

    def tearDown(self):
        self.directory.cleanup()

    def draft(self, fix: str) -> dict:
        task = support.task(self.base)
        return {"id": "demo-old", "repository": "example/demo", "base_commit": self.base, "fix_commit": fix, "change": task["change"],
                "declaration": task["declaration"], "compile_tasks": ["compileKotlin"], "java_version": "17"}

    def commit(self, edits: dict[str, str | None]) -> str:
        for name, text in edits.items():
            if text is None:
                (self.origin / name).unlink()
            else:
                (self.origin / name).write_text(text)
        support.git(self.origin, "add", "-A")
        support.git(self.origin, "commit", "-q", "-m", "the real change")
        return support.git(self.origin, "rev-parse", "HEAD").strip()

    def test_a_change_that_keeps_the_declaration_sets_must_migrate_by_the_compiler(self):
        fresh = "package demo\n" + "".join(f"val e{i} = fresh()\n" for i in range(6))
        fix = self.commit({"src/D.kt": fresh, "src/A.kt": "package demo\n\nval a = fresh()\nval b = fresh()\n",
                           "src/B.kt": "package demo\n\nval c = holder.first()\nval d = fresh()\n"})
        record = task_builder.build(self.draft(fix), self.origin, self.top / "work", self.env, None, 5)
        self.assertEqual(("ADMITTED", 11, 4, 2, 10), (record["state"], record["sites"], record["files"], record["hidden"], record["must_migrate"]))
        oracle = record["task"]["oracle"]
        self.assertNotIn("src/C.java:2", oracle["must_migrate"])
        self.assertEqual("val c = holder.first()", oracle["fix_text"]["src/B.kt:4"])
        self.assertEqual(self.base, support.git(self.top / "work", "rev-parse", "HEAD").strip())

    def test_a_change_that_removes_the_declaration_migrates_each_site(self):
        fix = self.commit({"src/Api.kt": "package demo\n\nfun fresh(): Int = 1\n"})
        record = task_builder.build(self.draft(fix), self.origin, self.top / "work", self.env, None, 5)
        self.assertEqual(("ADMITTED", 11), (record["state"], record["must_migrate"]))

    def test_a_draft_without_an_indirect_site_is_rejected_before_the_real_change_is_built(self):
        draft = self.draft("0" * 40)
        (self.origin / "src/B.kt").write_text("package demo\n\nval d = old()\n")
        (self.origin / "src/C.java").write_text("class C {\n  int c = 1;\n}\n")
        (self.origin / "src/D.kt").write_text("package demo\n" + "val e = old()\n" * 8)
        support.git(self.origin, "add", "-A")
        support.git(self.origin, "commit", "-q", "-m", "no hidden use")
        draft["base_commit"] = support.git(self.origin, "rev-parse", "HEAD").strip()
        record = task_builder.build(draft, self.origin, self.top / "work", self.env, None, 5)
        self.assertEqual("REJECTED", record["state"])
        self.assertRegex(record["reason"], "^NO_INDIRECT_SITE")

    def test_a_development_task_may_fail_the_count_rules_and_is_never_admitted(self):
        draft = self.draft(self.commit({"src/Api.kt": "package demo\n\nfun fresh(): Int = 1\n"}))
        with mock.patch.object(task_builder, "MIN_SITES", 50):
            record = task_builder.build(draft, self.origin, self.top / "work", self.env, None, 5, development=True)
        self.assertEqual("DEVELOPMENT_ONLY", record["state"])
        self.assertRegex(record["admission"], "^FEWER_THAN_50_SITES")
        self.assertEqual(11, len(record["task"]["oracle"]["sites"]))

    def test_collect_sorts_records_and_keeps_the_two_tasks_of_a_repository_with_the_most_indirect_sites(self):
        def record(state: str, name: str, indirect: int) -> dict[str, object]:
            return {"state": state, "task": {"id": name, "repository": "o/r", "change": "old",
                                             "oracle": {"indirect": {f"a.kt:{n}": ["NAME_ABSENT"] for n in range(indirect)}}}}

        records = [record("ADMITTED", "b", 1), record("ADMITTED", "c", 5), record("ADMITTED", "d", 3), {"state": "REJECTED"},
                   record("DEVELOPMENT_ONLY", "a", 1)]
        document = task_builder.collect(records, {name: {"change": f"new {name}"} for name in "abcd"})
        self.assertEqual(["c", "d"], [task["id"] for task in document["tasks"]])
        self.assertEqual(["new c", "a"], [document["tasks"][0]["change"], document["development"][0]["id"]])
        self.assertEqual(["b"], [task["id"] for task in document["not_selected"]])
        self.assertRegex(document["not_selected"][0]["reason"], "^REPOSITORY_LIMIT")

    def test_a_base_that_does_not_build_is_rejected(self):
        (self.origin / "src/Broken.kt").write_text("DOES_NOT_COMPILE\n")
        support.git(self.origin, "add", "-A")
        support.git(self.origin, "commit", "-q", "-m", "broken")
        draft = self.draft("0" * 40)
        draft["base_commit"] = support.git(self.origin, "rev-parse", "HEAD").strip()
        record = task_builder.build(draft, self.origin, self.top / "work", self.env, None, 5)
        self.assertRegex(record["reason"], "^BASE_DOES_NOT_BUILD")


if __name__ == "__main__":
    unittest.main()
