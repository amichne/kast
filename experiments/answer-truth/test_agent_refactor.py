"""Controlled renames must use participant locations and retain the first build outcome."""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_navigation as study
import agent_refactor as edits
from agent_selection import SOURCE


class RefactorTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.tree = Path(temp.name)
        self.main = SOURCE / "main/kotlin/Types.kt"
        self.test = SOURCE / "test/kotlin"
        self.make(self.main, "fun X.use() = 1\nfun Y.use() = 2\nval here = x.use()\n")
        self.make(self.test/"One.kt", "val nested = y::use\nval x = x.use() + x.use()\n")
        self.make(self.test/"Two.kt", "val simple = x.use()\nval other = y.use ()\n")
        self.plan = study.Packet("refactor01", (f"{self.main}:1:use", f"{self.main}:2:use"))
        self.calls = {self.plan.targets[0]: {f"{self.main}:3", f"{self.test}/Two.kt:1"},
                      self.plan.targets[1]: {f"{self.test}/Two.kt:2"}}
        self.refs = {self.plan.targets[1]: {f"{self.test}/One.kt:1"}}
        self.correct = "A Types.kt:3 Two.kt:1\nB One.kt:1 Two.kt:2\n"

    def make(self, path, text):
        path = self.tree / path
        path.parent.mkdir(exist_ok=True, parents=True)
        path.write_text(text)

    def test_families_require_nonoverlapping_editable_sites_in_three_files(self):
        def classify():
            return edits.choose(self.tree, self.calls, self.refs, set())

        self.assertEqual(classify(), (self.plan,))
        self.assertEqual(edits.choose(self.tree, self.calls, self.refs, set(self.plan.targets)), ())
        self.assertEqual(edits.choose(self.tree, self.calls, {}, set()), ())
        self.refs[self.plan.targets[1]] = {f"{self.test}/One.kt:2"}
        self.assertEqual(classify(), ())
        self.refs[self.plan.targets[1]] = {f"{self.main}:3", f"{self.test}/One.kt:1"}
        self.assertEqual(classify(), ())
        self.refs[self.plan.targets[1]] = {f"{self.main}:1"}
        self.assertEqual(classify(), ())

    def test_changes_exactly_one_call_or_reference_and_never_supplies_missing_lines(self):
        out = edits.change(self.tree, self.plan, self.correct)
        self.assertIsInstance(out, edits.Change)
        self.assertIn("+fun X.useForA()", out.diff)
        self.assertIn("+fun Y.useForB()", out.diff)
        self.assertIn("+val nested = y::useForB", out.diff)
        self.assertIn("+val other = y.useForB ()", out.diff)
        self.assertEqual(out.diff.count("ForA"), 3)
        self.assertEqual(out.diff.count("ForB"), 3)
        self.assertNotIn("ForA", (self.tree/self.main).read_text())
        altered = edits.change(self.tree, self.plan, "A Types.kt:3\nB Two.kt:1\n")
        self.assertIn("+val simple = x.useForB()", altered.diff)
        self.assertNotIn("+val nested", altered.diff)
        self.assertNotEqual(out.digest, altered.digest)

    def test_invalid_selection_has_no_patch_and_does_not_read_arbitrary_files(self):
        for site in ("Types.kt:1", "One.kt:2", "Two.kt:22", "../Two.kt:1", "Other.kt:1",
                     "One.kt:1 One.kt:1", "Two.kt:2", "One.kt:0", "?", "foo"):
            with self.subTest(site=site):
                candidate = f"A {site}\nB Two.kt:2\n"
                self.assertIsInstance(edits.change(self.tree, self.plan, candidate), edits.Rejected)
        self.assertIsInstance(edits.change(self.tree, self.plan, "A -\nB -\n"), edits.Change)
        self.make(self.test/"nested/One.kt", "other()\n")
        with self.assertRaises(ValueError):
            edits.change(self.tree, self.plan, self.correct)

    def test_declaration_edit_preserves_implicit_receiver_in_the_first_when_subject(self):
        self.make(self.main, "fun X.use() = 1\nfun Y.use() = build {\n"
                  "    when (val y = this@use) { else -> y }\n}\n"
                  "fun Z.use() = build {\n    when (this@use) { else -> 1 }\n}\n")
        patch = edits.change(self.tree, self.plan, "A -\nB -\n")
        self.assertIsInstance(patch, edits.Change)
        self.assertIn("+    when (val y = this@useForB)", patch.diff)
        self.assertEqual(patch.diff.count("this@useForB"), 1)
        self.assertNotIn("this@useForA", patch.diff)
        self.make(self.main, 'fun X.use() = 1\nfun Y.use() = build {\n    val msg = "this@use"\n}\n')
        unchanged = edits.change(self.tree, self.plan, "A -\nB -\n")
        self.assertNotIn("this@useForB", unchanged.diff)
        for arm in study.Arm:
            self.assertIn("this@name", edits.prompt(self.plan, arm))

    def test_declaration_edit_preserves_a_receiver_passed_directly_as_an_argument(self):
        self.make(self.main, "fun X.use() = 1\nfun Y.use() = build {\n"
                  "    formal(this@use)\n}\nfun Z.use() = build {\n    other(this@use)\n}\n")
        patch = edits.change(self.tree, self.plan, "A -\nB -\n")
        self.assertIsInstance(patch, edits.Change)
        self.assertIn("+    formal(this@useForB)", patch.diff)
        self.assertNotIn("other(this@useForB)", patch.diff)

    def test_no_correct_answers_are_in_the_plan_or_prompt(self):
        for arm in study.Arm:
            task = edits.prompt(self.plan, arm)
            self.assertIn("Types.kt", task)
            self.assertIn("useForA", task)
            self.assertIn("useForB", task)
            self.assertIn("look check", task)
            self.assertEqual("kast uses" in task, arm == study.Arm.KAST)
            self.assertNotIn("Two.kt", task)
        self.assertTrue(all(t not in edits.replica.frozen()[1] for p in edits.frozen() for t in p.targets))


class BuildFeedbackTest(unittest.TestCase):
    def test_invalid_editor_receipt_never_starts_a_build(self):
        import agent_refactor_check as checks
        with TemporaryDirectory() as folder:
            feedback = checks.check(Path(folder), edits.Rejected("No site."))
            self.assertEqual(feedback.status, checks.Result.UNAPPLIED)
            self.assertIn("No site.", feedback.message)
            self.assertFalse(list(Path(folder).iterdir()))

    def test_only_recognized_kotlin_errors_can_stand_for_a_failed_build(self):
        import agent_refactor_check as checks
        checkout = Path("/scratch/compiler")
        prefix = f"e: file://{checkout}/{SOURCE}/main/kotlin/A.kt:9:18 "
        message = "> Task :relation:contract:compileKotlin FAILED\n" + (prefix + "Unresolved reference.\n") * 15
        feedback = checks.diagnostic(checkout, message)
        self.assertIn("A.kt:9:18", feedback)
        self.assertNotIn("/scratch", feedback)
        self.assertLess(len(feedback), len(message))
        for wrong in ["Out of memory", prefix + "unresolved", "test FAILED", message.replace(str(checkout), "/other")]:
            with self.assertRaises(ValueError):
                checks.diagnostic(checkout, wrong)

    def test_grader_restores_source_when_build_stops(self):
        import agent_refactor_check as checks
        from subprocess import run
        with TemporaryDirectory() as folder:
            root = Path(folder)
            run(["git", "init", "-q"], cwd=root, check=True)
            src = root/"a.kt"
            src.write_text("fun work() = 1\n")
            with self.assertRaisesRegex(RuntimeError, "stopped"):
                with checks.applied(root, "--- a/a.kt\n+++ b/a.kt\n@@ -1 +1 @@\n-fun work() = 1\n+fun workForB() = 1\n"):
                    self.assertEqual(src.read_text(), "fun workForB() = 1\n")
                    raise RuntimeError("stopped")
            self.assertEqual(src.read_text(), "fun work() = 1\n")


class RefactorSessionTest(unittest.TestCase):
    def test_first_check_is_final_on_pass_and_allows_only_one_replacement_on_failure(self):
        from io import StringIO
        from unittest.mock import patch

        import agent_batch as batch
        import agent_navigation_session as session
        import agent_refactor_check as checks
        tasks = batch.assignments("refactor01")
        self.assertEqual([t.arm.value for t in tasks], ["source", "kast", "kast", "source"])
        target = study.Workspace.KAST
        self.assertEqual(study.Workspace.for_packet(tasks[0].name), target)
        version = f"{target.revision} 0.0.5696 {target.revision}"
        with TemporaryDirectory() as tmp, patch("sys.stdout", new_callable=StringIO):
            root = Path(tmp)
            batch.prepare(root, tasks, version)
            for task, status in zip(tasks, checks.Result, strict=True):
                folder = root / "runs" / task.name
                (folder / "events").write_text("source\t0\t14\t3\n")
                with self.assertRaises(ValueError):
                    session.main(folder, "submit")
                first, revised = "A -\nB -\n", "A One.kt:1\nB Two.kt:2\n"
                with patch("sys.stdin", StringIO(first)), patch.object(edits, "change"), \
                        patch.object(checks, "check", return_value=checks.Feedback(status, "Example")):
                    session.main(folder, "check")
                self.assertEqual((folder / "candidate").read_text(), first)
                self.assertEqual((folder / "initial-events").read_bytes(), (folder / "events").read_bytes())
                self.assertTrue((folder / "feedback").read_text().startswith(status + "\n"))
                if status != checks.Result.PASS:
                    with self.assertRaises(FileExistsError):
                        session.main(folder, "check")
                    with patch("sys.stdin", StringIO(revised)):
                        session.main(folder, "submit")
                self.assertEqual((folder / "answer").read_text(), first if status == checks.Result.PASS else revised)
                with self.assertRaises(ValueError):
                    session.main(folder, "submit")
