"""Never count feedback as a new session or a compiler success as an intended edit."""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_navigation as study
import agent_refactor as editor
import agent_refactor_check as checks
import agent_refactor_report as report


class RefactorReportTest(unittest.TestCase):
    def test_a_green_but_wrong_change_does_not_pass(self):
        intended = editor.Change("good")
        grade = report.Build(intended.digest, checks.Result.PASS)
        self.assertTrue(grade.verified(intended))
        self.assertFalse(grade.verified(editor.Change("different")))
        incomplete = report.Build("unapplied", checks.Result.UNAPPLIED)
        self.assertFalse(incomplete.verified(intended))
        for bad in (("unapplied", "PASS"), (intended.digest, "UNAPPLIED"), ("bad", "PASS")):
            with self.assertRaises(ValueError):
                report.Build(bad[0], checks.Result(bad[1]))

    def test_feedback_cannot_be_repeated_after_a_pass(self):
        ok = report.Build(editor.Change("diff").digest, checks.Result.PASS)
        failed = report.Build(editor.Change("other").digest, checks.Result.COMPILE_ERROR)
        self.assertEqual(report.Receipt(ok, ok, 8).final, ok)
        self.assertEqual(report.Receipt(failed, ok, 13).initial, failed)
        with self.assertRaises(ValueError):
            report.Receipt(ok, failed, 11)
        with self.assertRaises(ValueError):
            report.Receipt(failed, failed, 0)

    def test_initial_events_are_a_prefix_and_have_the_same_build(self):
        with TemporaryDirectory() as tmp:
            folder = Path(tmp)/"refactor01-luna-kast"
            folder.mkdir()
            v = study.Workspace.KAST.revision
            (folder/"version").write_text(f"{v} 0.0.5696 {v}\n")
            (folder/"candidate").write_text("A Main.kt:5\nB -\n")
            (folder/"answer").write_text("A Main.kt:5\nB Main.kt:9\n")
            (folder/"initial-events").write_text("uses\t0\t54\t8\n")
            (folder/"events").write_text("uses\t0\t54\t8\nsource\t0\t70\t12\n")
            first, final = report.records(folder)
            self.assertIn("uses:0:54:8\tA Main.kt:5\tB -", first)
            self.assertIn("uses:0:54:8 source:0:70:12\tA Main.kt:5\tB Main.kt:9", final)
            (folder/"events").write_text("uses\t0\t63\t13\n")
            with self.assertRaises(ValueError):
                report.records(folder)


class EvidenceReplayTest(unittest.TestCase):
    def test_first_and_final_answers_do_not_pool_or_drop_sessions(self):
        from unittest.mock import patch
        import agent_batch
        task = editor.frozen()[0]
        jobs = agent_batch.assignments(task.name)
        rev = study.Workspace.KAST.revision
        build = f"{rev} 0.0.5696 {rev}"
        with TemporaryDirectory() as tmp:
            data = Path(tmp)
            first, last, grades = [], [], []
            before = "A -\tB -"
            after = "A Use.kt:6\tB -"
            for job in jobs:
                row = f"{task.name}\t{job.runner.value[0]}\t{job.runner.value[1]}\t{job.arm}\t{build}\tsource:0:7:2"
                first.append(f"{row}\t{before}\n")
                last.append(f"{row} source:0:8:4\t{after}\n")
                grades.append(f"{job.name}\t{editor.Change('x').digest}\tCOMPILE_ERROR\t"
                              f"{editor.Change('y').digest}\tPASS\t20\n")
            def store(file, rows):
                (data/file).write_text("".join(rows))
            def compare(checkout, packet, text):
                return editor.Change("y" if "Use.kt" in text else "x")
            store(report.FIRST, first)
            store(report.FINAL, last)
            store(report.BUILDS, grades)
            with patch.object(editor, "change", side_effect=compare):
                self.assertEqual(len(report.verify(data, (task,), data)), 4)
                for altered in [last + last[:1], last[1:], [line.replace("Use.kt:6", "-") for line in last],
                                [line.replace("source:0:7:2", "source:0:7:1") for line in last]]:
                    store(report.FINAL, altered)
                    with self.assertRaises(ValueError):
                        report.verify(data, (task,), data)
                store(report.FINAL, last)
                store(report.BUILDS, grades[:1] + [row.replace("COMPILE_ERROR", "TEST_FAILURE") for row in grades[1:]])
                with self.assertRaises(ValueError):
                    report.verify(data, (task,), data)


class BuildReplayTest(unittest.TestCase):
    def test_qualification_invalidates_a_single_caller_and_requires_distinct_outcomes(self):
        from unittest.mock import patch

        task = editor.frozen()[0]
        correct = editor.reference(task, editor.locations())
        captured = []

        def fake_build(root, change):
            captured.append(change.diff)
            return checks.Feedback(checks.Result.PASS if change.diff == correct else checks.Result.COMPILE_ERROR, "")

        with patch.object(study.oracle, "_require_revision"), \
                patch.object(editor, "change", side_effect=lambda checkout, packet, text: editor.Change(text)), \
                patch.object(checks, "check", side_effect=fake_build):
            rows = list(report.rebuild(Path("work"), (task,)))
            self.assertEqual([r[0] for r in rows], ["control", task.name])
            self.assertEqual([r[1] for r in rows], [editor.Change(x).digest for x in captured])
            self.assertEqual(captured[1], correct)
            dropped = correct.split()
            del dropped[1]
            self.assertEqual(captured[0].split(), dropped)
            with patch.object(checks, "check", return_value=checks.Feedback(checks.Result.PASS, "")):
                with self.assertRaisesRegex(ValueError, "control"):
                    list(report.rebuild(Path("work"), (task,)))

    def test_mismatched_or_rejected_reference_aborts_replay(self):
        from unittest.mock import patch

        tasks = editor.frozen()[:1]
        with patch.object(study.oracle, "_require_revision"), \
                patch.object(editor, "change", return_value=editor.Rejected("Missing file")), \
                patch.object(checks, "check") as run:
            with self.assertRaisesRegex(ValueError, "control"):
                list(report.rebuild(Path("work"), tasks))
            run.assert_not_called()


class RejectedTextTest(unittest.TestCase):
    def test_rejected_raw_edits_stay_in_the_pair_for_both_attempts(self):
        task = editor.frozen()[0]
        rev = study.Workspace.KAST.revision
        source = f"{task.name}\tgpt-6-luna\thigh\tsource\t{rev} 0.0.5696 {rev}\tsource:0:7:2\t"
        kast = source.replace("\tsource\t", "\tkast\t")
        # Both examples fail in the editor. Retain the raw lines for patch replay.
        raw = source + "A Main.kt:7:9\tB Use.kt:2\n" + kast + "A: Main.kt:7,9\tB: Use.kt:2\n"
        pair, = study.pairs((task,), raw, (study.Runner.LUNA,))
        self.assertEqual(pair.source.answers["A"], study.Unanswered.MALFORMED)
        self.assertEqual(pair.source.answers["B"], frozenset({"Use.kt:2"}))
        self.assertEqual(set(pair.kast.answers.values()), {study.Unanswered.MALFORMED})
        self.assertFalse(study.grade(pair.kast.answers["A"], frozenset()).raw_exact)
        self.assertIn("A: Main.kt:7,9", report.inputs(raw)[task.name + "-luna-kast"][1])
        with self.assertRaises(ValueError):
            study.parse_answers("A: Main.kt:7,9\nB: Use.kt:2", ("A", "B"))
