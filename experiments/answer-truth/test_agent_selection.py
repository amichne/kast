"""Guard the distinction between semantic callers and observed test failures."""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_navigation as study
import agent_selection as selection
from agent_navigation import Arm, Packet, Runner


class SelectionTest(unittest.TestCase):
    def test_text_screen_chooses_distinct_names_and_changes_only_their_entries(self):
        with TemporaryDirectory() as folder:
            checkout = Path(folder)
            for kind, text in {
                "main": "fun read(): Int {\n    return 1\n}\nfun read(x: Int): Int {\n    return x\n}\n"
                        "fun ignore(): Int {\n    return 0\n}\n",
                "test": "fun check() { read() + read() + read(1) + ignore() }\n",
            }.items():
                file = checkout / selection.SOURCE / kind / "Calls.kt"
                file.parent.mkdir(parents=True)
                file.write_text(text)
            packets = selection.choose(checkout)
            self.assertEqual(len(packets), 1)
            self.assertTrue(packets[0].targets[0].endswith(":read"))
            diff = selection.instrument(checkout, packets)
            self.assertEqual(diff.count('throw AssertionError("select01")'), 1)
            self.assertNotIn("src/test", diff)
            self.assertNotIn("throw", (checkout / selection.SOURCE / "main/Calls.kt").read_text())

    def test_file_answer_is_a_set_and_a_duplicate_cannot_earn_strict_credit(self):
        self.assertEqual(study.parse_answers("A FooTest.kt BarTest.kt", ("A",), files=True)["A"],
                         {"FooTest.kt", "BarTest.kt"})
        duplicate = study.parse_answers("A FooTest.kt FooTest.kt", ("A",), files=True)["A"]
        self.assertFalse(study.grade(duplicate, frozenset({"FooTest.kt"})).raw_exact)
        with self.assertRaises(ValueError):
            study.parse_answers("A FooTest.kt", ("A",))
        with self.assertRaises(ValueError):
            study.parse_answers("A src/FooTest.kt:12", ("A",), files=True)

    def test_source_can_read_a_kast_package_but_cannot_run_kast(self):
        command = "cat kotlin/engine/relation/contract/src/main/kotlin/io/github/amichne/kast/relation/contract/X.kt"
        self.assertEqual(study.inspection(command, Arm.SOURCE).kind, "source")
        with self.assertRaises(ValueError):
            study.inspection(command + " && kast uses", Arm.SOURCE)

    def test_session_requires_correct_checkout_and_token_counts(self):
        version = f"{selection.REVISION} 0.0.5696 {selection.REVISION}"
        rows = "".join(f"select01\tgpt-6.2-sol\tlow\t{arm}\t{version}\tsource:0:100:25\tA -\n" for arm in Arm)
        packets = (Packet("select01", ("sample",)),)
        sessions = study.pairs(packets, rows, (Runner.SOL,))
        self.assertEqual(sessions[0].source.exposure.output_tokens, 25)
        self.assertEqual(study.summarize(sessions, {"sample": frozenset()}).source.exact, 1)
        for bad in [rows.replace(":100:25", ":100"), rows.replace(version, version[:-40] + study.nav.REVISION)]:
            with self.assertRaises(ValueError):
                study.pairs(packets, bad, (Runner.SOL,))

    def test_unchanged_executions_and_distinct_test_classes_in_a_file(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            file = root / selection.SOURCE / "test/SomeTest.kt"
            file.parent.mkdir(parents=True)
            file.write_text("class SomeTest\ninternal class OtherTest\n")
            xml = root / "reports"
            xml.mkdir()
            report = xml / "TEST-OtherTest.xml"
            report.write_text('<testsuite tests="1" skipped="0" failures="1" errors="0">'
                              '<testcase classname="org.OtherTest" name="observes">'
                              '<failure message="select01" /></testcase></testsuite>')
            result = selection.read_suite(root, xml)
            self.assertEqual(result.failed_files, {"SomeTest.kt"})
            self.assertEqual(len(result.executions), 1)
            report.write_text('<testsuite tests="1" skipped="1" failures="0" errors="0">'
                              '<testcase classname="org.OtherTest" name="observes"><skipped/></testcase></testsuite>')
            with self.assertRaises(ValueError):
                selection.read_suite(root, xml)

    def test_collector_rejects_execution_drift_even_when_failure_files_match(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            file = root / selection.SOURCE / "test/SomeTest.kt"
            file.parent.mkdir(parents=True)
            file.write_text("class SomeTest\n")
            reports = root / "reports"
            for label in ["baseline", "off", "select01", "select01-repeat"]:
                (reports / label).mkdir(parents=True)
                failed = label.startswith("select")
                result = '<failure message="select01"/>' if failed else ""
                out = reports / label / "TEST-SomeTest.xml"
                out.write_text(f'<testsuite tests="1" skipped="0" failures="{int(failed)}" errors="0">'
                               f'<testcase classname="org.SomeTest" name="observes">{result}</testcase></testsuite>')
            plan = (Packet("select01", ("sample",)),)
            rows = selection.collect(root, reports, plan)
            self.assertEqual(selection.expected(plan, rows), {"sample": {"SomeTest.kt"}})
            counts = selection.file_counts(root, reports, plan)
            self.assertEqual(counts, "file\ttests\tselect01\nSomeTest.kt\t1\t1\n")
            repeat = reports / "select01-repeat/TEST-SomeTest.xml"
            repeat.write_text(repeat.read_text().replace('name="observes"', 'name="different"'))
            with self.assertRaises(ValueError):
                selection.collect(root, reports, plan)

    def test_empty_positive_and_invalid_outcomes_are_distinct(self):
        plan = (Packet("select01", ("sample",)),)
        self.assertEqual(selection.expected(plan, "select01\t540\t0\t-"), {"sample": frozenset()})
        for outcome in ["", "select01\t540\t0\tFooTest.kt", "select01\t540\t1\t-", "select01\t540\t1\t?",
                        "select01\t1\t2\tFooTest.kt", "select02\t540\t1\tFooTest.kt"]:
            with self.subTest(outcome=outcome), self.assertRaises(ValueError):
                selection.expected(plan, outcome)

    def test_only_assignment_guidance_differs(self):
        plan = study.plan(selection.TARGETS)
        self.assertEqual(len(plan), 20)
        self.assertEqual(len({p.targets[0].rsplit(":", 1)[-1] for p in plan}), 20)
        for packet in plan:
            source, kast = (selection.prompt(packet, arm) for arm in Arm)
            self.assertNotIn("kast uses", source)
            self.assertIn("kast uses", kast)
            self.assertEqual(source, kast[:kast.index(" Kast is optional.")] + kast[kast.index("\nPass one"):])

    def test_pinned_faults_keep_all_candidates_and_negative_controls(self):
        packets = study.plan(selection.TARGETS)
        outcomes = selection.expected(packets, selection.OUTCOMES.read_text())
        self.assertEqual(len(outcomes), 20)
        self.assertEqual(sum(bool(files) for files in outcomes.values()), 17)
        self.assertEqual(len(set().union(*outcomes.values())), 87)
        self.assertEqual(outcomes[packets[0].targets[0]], {"ValueSiteContractTest.kt", "PrimitiveValueTransferTest.kt"})
        counts = selection.by_file(packets, selection.FILE_COUNTS.read_text(), selection.OUTCOMES.read_text())
        self.assertEqual({len(files) for files in counts.values()}, {111})
        full = [selection.project(files, frozenset(files)) for files in counts.values()]
        self.assertEqual(sum(size for size, _ in full), 10_800)
        self.assertEqual(sum(failed for _, failed in full), 578)

    def test_file_totals_count_selected_methods_and_failures_once(self):
        packet = Packet("select01", ("f",))
        counts = selection.by_file((packet,), "file\ttests\tselect01\nA.kt\t4\t2\nB.kt\t3\t1\nC.kt\t2\t0\n",
                                   "select01\t9\t3\tA.kt B.kt\n")
        for text, expected in [("A.kt A.kt C.kt", (6, 2)), ("B.kt Fake.kt", (3, 1)),
                               ("-", (0, 0)), ("?", (0, 0)), ("A.kt B.kt C.kt", (9, 3))]:
            answer = study.parse_answers("A " + text, ("A",), files=True)["A"]
            self.assertEqual(selection.project(counts["select01"], answer), expected)

    def test_file_totals_must_match_each_observed_suite(self):
        packets = (Packet("select01", ("f",)),)
        for text in ["A.kt\t2\t3", "A.kt\t3\t1", "B.kt\t3\t2", "A.kt\t4\t2",
                     "A.kt\t1\t1\nA.kt\t2\t1", "A.kt\t4\t2\nB.kt\t-1\t0"]:
            with self.subTest(text=text), self.assertRaises(ValueError):
                selection.by_file(packets, "file\ttests\tselect01\n" + text, "select01\t3\t2\tA.kt\n")

    def test_fixture_repeat_keeps_each_broad_change_and_only_adds_shared_advice(self):
        packets = study.plan(selection.TARGETS)
        repeats = selection.fixture_packets(packets)
        self.assertEqual([t.name for t in repeats], ["selectF06", "selectF07", "selectF09",
                                                     "selectF14", "selectF16", "selectF20"])
        for task in repeats:
            original = packets[int(task.name[-2:]) - 1]
            self.assertEqual(task.targets, original.targets)
            self.assertEqual(selection.original(task), original.name)
            for arm in Arm:
                prompt = selection.prompt(task, arm)
                self.assertIn("fixture constructors", prompt)
                self.assertEqual(prompt.replace(selection.FIXTURE_ADVICE, ""), selection.prompt(original, arm))

    def test_fixture_repeat_is_separate_and_never_runs_a_significance_test(self):
        from contextlib import redirect_stdout
        from io import StringIO
        plan = study.plan(selection.TARGETS)
        tasks = selection.fixture_packets(plan)
        version = f"{selection.REVISION} 0.0.5696 {selection.REVISION}"
        records = "".join(f"{task.name}\t{model}\t{effort}\t{arm}\t{version}\tsource:0:100:25\tA -\n"
                          for task in tasks for model, effort in (r.value for r in Runner) for arm in Arm)
        with self.assertRaises(ValueError):
            study.pairs(plan, records, tuple(Runner))
        with TemporaryDirectory() as directory, redirect_stdout(StringIO()) as out:
            path = Path(directory) / "repeat.tsv"
            path.write_text(records)
            selection.report(plan, path, fixtures=True)
            self.assertIn("caught 0 of 6", out.getvalue())
            self.assertNotIn("two-sided", out.getvalue())
            self.assertNotIn("Holm-adjusted", out.getvalue())

    def assert_saved_selections(self, tasks, records, results):
        plan = study.plan(selection.TARGETS)
        truth = selection.expected(plan, selection.OUTCOMES.read_text())
        counts = selection.by_file(plan, selection.FILE_COUNTS.read_text(), selection.OUTCOMES.read_text())
        pairs = study.pairs(tasks, (selection.DATA / records).read_text(), tuple(Runner))
        for runner in Runner:
            group = [pair for pair in pairs if pair.runner == runner]
            summary = study.summarize(group, truth)
            for arm in Arm:
                cells = [selection.project(counts[selection.original(pair.packet)], getattr(pair, arm).answers["A"])
                         for pair in group]
                totals = getattr(summary, arm)
                with self.subTest(runner=runner, arm=arm):
                    self.assertEqual((totals.exact, totals.missing, totals.extra,
                                      sum(n for n, _ in cells), sum(f for _, f in cells),
                                      sum(f > 0 for _, f in cells)), results[runner, arm])

    def test_saved_selections_keep_the_configuration_conflict_and_count_omitted_failures(self):
        self.assert_saved_selections(study.plan(selection.TARGETS), "selection.tsv", {
            (Runner.SOL, Arm.SOURCE): (20, 0, 0, 930, 578, 17),
            (Runner.SOL, Arm.KAST): (19, 4, 0, 909, 572, 17),
            (Runner.LUNA, Arm.SOURCE): (15, 11, 4, 888, 555, 17),
            (Runner.LUNA, Arm.KAST): (15, 18, 0, 814, 509, 17),
        })

    def test_saved_fixture_repeat_does_not_pool_or_replace_original_selections(self):
        self.assert_saved_selections(selection.fixture_packets(study.plan(selection.TARGETS)), "fixtures.tsv", {
            (Runner.SOL, Arm.SOURCE): (5, 4, 0, 817, 526, 6),
            (Runner.SOL, Arm.KAST): (5, 4, 0, 817, 526, 6),
            (Runner.LUNA, Arm.SOURCE): (1, 14, 0, 757, 483, 6),
            (Runner.LUNA, Arm.KAST): (2, 70, 1, 442, 312, 6),
        })
