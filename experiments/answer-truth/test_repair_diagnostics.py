"""Keep test changes and visible reference paths linked to the right attempt and query."""

import io
import unittest
from collections import Counter
from contextlib import redirect_stdout
from dataclasses import replace

import agent_repairs as study
import repair_diagnostics as diagnostics
from agent_navigation import Runner
from test_agent_repairs import attempt


class DiagnosticTest(unittest.TestCase):
    def test_recorded_token_table_separates_the_two_round_extension_from_complete_issues(self):
        enrolled = study.load(cutoff=True)
        output = io.StringIO()
        with redirect_stdout(output):
            diagnostics.report(tokens=True, cutoff=True)
        expected = Counter()
        for attempt_row in enrolled:
            phase = "extension" if attempt_row.task == "extension" else "main"
            runner = Runner((attempt_row.model, attempt_row.effort)).name
            expected[phase, runner, attempt_row.policy] += attempt_row.total

        remaining = dict(expected)
        for row in output.getvalue().splitlines()[2:]:
            phase, runner, policy, attempts, total, *parts = row.split()
            self.assertEqual(int(attempts), {"main": 48, "extension": 2}[phase])
            self.assertEqual(int(total), remaining.pop((phase, runner, policy)))
            self.assertEqual(int(total), sum(map(int, parts)))
        self.assertEqual(remaining, {})

    def test_setup_keeps_the_same_pairs_and_counts_help_requests_as_actions(self):
        source = replace(attempt("one", 1, Runner.SOL, "source", 50), id="r011a")
        asked = replace(attempt("one", 1, Runner.SOL, "directed", 65, False), id="r011b",
                        launch=7, semantic=10, queries="help=0,help=0", shell=40)
        calls = [study.Command(asked.id, asked.task, i, "help", 0, "help", 1, "-", 1, 5, 0)
                 for i in (2, 3)]
        lines = diagnostics.setup_rows([asked, source], calls)
        self.assertEqual(lines, [
            "SOL directed 1 1 0 all 50 65 +15 +30.0% +30.0%",
            "SOL directed 1 1 0 less_instructions 45 55 +10 +22.2% +22.2%",
            "SOL directed 1 1 0 less_instructions_and_help_replies 45 45 +0 +0.0% +0.0%",
        ])
        with self.assertRaises(ValueError):
            diagnostics.setup_rows([source, asked], calls[:-1])
        with self.assertRaises(ValueError):
            diagnostics.setup_rows([asked], calls)

    def test_setup_distinguishes_total_and_paired_changes(self):
        rows = [replace(attempt("one", k, Runner.LUNA, policy, tokens), id=f"r01{k}{tag}")
                for k, costs in [(1, (100, 50)), (2, (1000, 1500))]
                for tokens, tag, policy in zip(costs, "ab", ("source", "optional"), strict=True)]
        lines = diagnostics.setup_rows(rows[::-1], [])
        self.assertEqual(lines[0], "LUNA optional 2 2 2 all 1100 1550 +450 +40.9% -13.4%")
        with self.assertRaises(ValueError):
            diagnostics.setup_rows(rows[:-1], [])

    def test_pair_report_labels_one_sided_success_and_empty_subsets(self):
        rows = [attempt("one", n, model, policy, 50 if policy == "source" else 100,
                        policy != "directed" or n > 1)
                for model in Runner for policy in study.POLICIES for n in study.ROUNDS]
        report = diagnostics.pair_rows(rows)
        self.assertEqual(len(report), 16)
        self.assertIn("SOL directed source_only 1 50 100 +50 +100.0%", report)
        self.assertIn("LUNA directed treatment_only 0 0 0 +0 -", report)
        self.assertIn("SOL optional both 3 150 300 +150 +100.0%", report)

    def setUp(self):
        self.submission = replace(attempt("indent", 1, Runner.LUNA, "directed", 100, False),
                                  id="r091d", failed=75, passed=889)
        self.check = dict(id=self.submission.id, task=self.submission.task, grade="TEST_FAILED",
                          red_failures="4", red_now_passing="4", red_passes_now_failing="75",
                          new_names="9", new_names_now_passing="9", parent_passes_now_failing="75")
        self.calls = [
            study.Command(self.submission.id, self.submission.task, i, verb, 0, "exit_zero", int(i < 6), "-", 4, 10, 0)
            for i, verb in enumerate(("help", "find", "uses", "find", "find"), 2)
        ]
        self.paths = [
            dict(id=self.submission.id, task=self.submission.task, operation=str(i), status="0", verb=verb,
                 reference_files="2", literal_paths="a.kt|b.kt", site_paths=sites, submitted_site_paths=changed)
            for i, verb, sites, changed in [(3, "find", "a.kt|b.kt", "a.kt"), (4, "uses", "b.kt", "-"),
                                            (5, "find", "-", "-")]
        ]

    def joined(self):
        return diagnostics.join([self.submission], self.calls, [self.check], self.paths)[self.submission.id].columns()

    def test_token_parts_keep_kast_input_out_of_other_commands(self):
        a = replace(self.submission, commands=8, actions=17, shell=49, semantic=26,
                    queries="help=0,find=0,find=10,uses=0")
        calls = [study.Command(a.id, a.task, i, verb, code, kind, 1, "-", 3, size, 0)
                 for i, (verb, code, kind, size) in enumerate((
                     ("help", 0, "help", 8), ("find", 0, "no_declaration", 4),
                     ("find", 10, "text_only", 5), ("uses", 0, "exit_zero", 9)), 2)]
        parts = diagnostics.token_parts(a, calls)
        self.assertEqual(parts, dict(instructions=5, other_commands_and_reply=6, shell_output=49,
                                     kast_input=12, kast_help=8, empty_finds=4, other_zero_exits=9,
                                     nonzero_exits=5, feedback=2))
        self.assertEqual(sum(parts.values()), a.total)
        with self.assertRaises(ValueError):
            diagnostics.token_parts(a, calls[:-1])
        with self.assertRaises(ValueError):
            diagnostics.token_parts(replace(a, total=a.total + 1), calls)

    def test_token_parts_include_feedback_and_failed_work_without_kast(self):
        parts = diagnostics.token_parts(self.submission, [])
        self.assertEqual(sum(parts.values()), self.submission.total)
        self.assertEqual(parts["other_commands_and_reply"], 3)
        self.assertEqual(parts["kast_input"], 0)
        self.assertEqual(parts["feedback"], 2)

    def test_readout_distinguishes_nonuse_from_unavailability_and_compilation(self):
        a = replace(self.submission, policy="optional", public="COMPILED", checked=0)
        evidence = diagnostics.Evidence(None, diagnostics.TestChange(9, 9, 75), 0, frozenset(), frozenset())
        message = diagnostics.describe(a, evidence, [])
        self.assertIn("optional access, no query", message)
        self.assertIn("9/9 new test names passed", message)
        self.assertIn("75 earlier passes failed", message)
        self.assertIn("no public check matched", message)
        self.assertIn("889 passed, 75 failed", message)
        source = replace(a, policy="source", grade="COMPILE_FAILED", passed=0, failed=0, skipped=0)
        text = diagnostics.describe(source, replace(evidence, added=None), [])
        self.assertIn("unavailable", text)
        self.assertIn("no tests ran", text)
        self.assertNotIn("0 failed", text)

    def test_readout_distinguishes_help_and_file_overlap_from_verification(self):
        facts = diagnostics.join([self.submission], self.calls, [self.check], self.paths)
        message = diagnostics.describe(self.submission, facts[self.submission.id], self.calls)
        self.assertIn("4 queries, 4 zero exits", message)
        self.assertIn("before the first public check", message)
        self.assertIn("a.kt (edited)", message)
        self.assertIn("b.kt (unchanged)", message)
        self.assertIn("help", message)
        self.assertIn("100 measured tokens", message)

    def test_sibling_runs_never_include_a_different_runner_phase_or_round(self):
        same = [self.submission, replace(self.submission, id="r091f", policy="optional"),
                replace(self.submission, id="r091b", policy="source")]
        other = [replace(self.submission, id="r091a", model=Runner.SOL.value[0], effort=Runner.SOL.value[1]),
                 replace(self.submission, id="f091d"), replace(self.submission, id="r092a", round=2)]
        result = diagnostics.related("r091d", other + same)
        self.assertEqual([a.id for a in result], ["r091d", "r091f", "r091b"])
        with self.assertRaises(ValueError):
            diagnostics.related("missing", other + same)

    def test_empty_reply_cannot_support_a_site_or_text_match(self):
        self.calls[1] = replace(self.calls[1], result="no_declaration")
        with self.assertRaises(ValueError):
            self.joined()
        self.paths[0].update(site_paths="-", submitted_site_paths="-", text_paths="a.kt")
        with self.assertRaises(ValueError):
            self.joined()
        self.paths[0].update(literal_paths="-", text_paths="-")
        self.assertEqual(self.joined()["precheck_queries"], 3)
        self.assertEqual(self.joined()["reference_files_shown"], 1)

    def test_union_of_sites_does_not_count_a_file_twice(self):
        record = self.joined()
        self.assertEqual(record["precheck_queries"], 3)
        self.assertEqual(record["reference_files_shown"], 2)
        self.assertEqual(record["reference_files_shown_and_changed"], 1)
        self.assertEqual(record["parent_passes_now_failing"], 75)

    def test_failed_compilation_and_no_lookups_have_different_evidence(self):
        self.submission = replace(self.submission, grade="COMPILE_FAILED", failed=0, passed=0)
        self.check.update(grade="COMPILE_FAILED", **dict.fromkeys(diagnostics.CHECKS, ""))
        self.calls.clear()
        self.paths.clear()
        record = self.joined()
        self.assertEqual(record["precheck_queries"], 0)
        self.assertEqual(record["parent_passes_now_failing"], "")
        self.assertEqual(record["reference_files_shown"], 0)

    def test_wrong_operation_or_unmatched_event(self):
        self.paths[-1]["operation"] = "6"
        with self.assertRaises(ValueError):
            self.joined()
        self.paths[-1] = self.paths[0]
        with self.assertRaises(ValueError):
            self.joined()
        self.paths.pop()
        with self.assertRaises(ValueError):
            self.joined()

    def test_unresolved_path_cannot_count_as_a_changed_site(self):
        for field, invalid in [("reference_files", "1"), ("literal_paths", "a.kt"),
                               ("site_paths", "b.kt"), ("submitted_site_paths", "c.kt")]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                diagnostics.join([self.submission], self.calls, [self.check],
                                 [dict(self.paths[0], **{field: invalid}), *self.paths[1:]])

    def test_unverified_claims_of_resolved_sites(self):
        for verb, status in [("find", 10), ("uses", 64), ("query", 0)]:
            with self.subTest(verb=verb, status=status), self.assertRaises(ValueError):
                calls = self.calls.copy()
                calls[1] = replace(calls[1], verb=verb, status=status)
                paths = [dict(self.paths[0], verb=verb, status=str(status)), *self.paths[1:]]
                diagnostics.join([self.submission], calls, [self.check], paths)

    def test_unavailable_and_impossible_test_counts(self):
        for change in [dict(red_passes_now_failing="76"), dict(new_names="8"),
                       dict(red_now_passing=""), dict(grade="PASS"), dict(new_names_now_passing="-1")]:
            with self.subTest(change=change), self.assertRaises(ValueError):
                diagnostics.join([self.submission], self.calls, [dict(self.check, **change)], self.paths)
        with self.assertRaises(ValueError):
            diagnostics.join([self.submission], self.calls, [], self.paths)

    def test_only_complete_evidence_can_support_a_regression(self):
        comparison = diagnostics.TestChange(3, 3, 1)
        self.assertTrue(comparison.regressed)
        self.assertFalse(diagnostics.TestChange(0, 0, 1).regressed)
        self.assertFalse(diagnostics.TestChange(3, 2, 1).regressed)
        self.assertFalse(diagnostics.TestChange(3, 3, 0).regressed)
        for bad in [(1, 2, 0), (0, 0, -1), (-1, 0, 1)]:
            with self.subTest(bad), self.assertRaises(ValueError):
                diagnostics.TestChange(*bad)

    def test_expected_comparisons_depend_on_both_compilation_results_and_project(self):
        case = study.Task("indent", "KotlinPoet", "a" * 40, "b" * 40, "TEST_FAILED", 4,
                          964, 40, *("a" * 64 for _ in range(5)))
        record = diagnostics.join([self.submission], self.calls, [self.check], self.paths)[self.submission.id]
        record.check(self.submission, case)
        for changed in (replace(case, red_failures=2), replace(case, project="http4k"),
                        replace(case, red="COMPILE_FAILED", red_failures=0)):
            with self.subTest(control=changed), self.assertRaises(ValueError):
                record.check(self.submission, changed)
        no_tests = replace(record, red=None, added=None)
        no_tests.check(replace(self.submission, grade="COMPILE_FAILED"), case)
        with self.assertRaises(ValueError):
            no_tests.check(self.submission, case)

    def test_paths_use_the_first_resolved_operation_with_one_timeline_per_reference(self):
        row = replace(self.submission, commands=8, queries="find=0,uses=0,find=0,find=0")
        trace = diagnostics.Trace(row.id, row.task, "a.kt", 1, "kast", 3, "kast", 3, 3)
        other = replace(trace, path="b.kt", edited=0)
        result = diagnostics.timelines([row], self.paths, [trace, other])
        self.assertEqual(result[row.id], [trace, other])
        for change in ({"site_op": 4}, {"task": "map"}, {"id": "r092d"}, {"site_op": 9}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                diagnostics.timelines([row], self.paths, [trace, replace(other, **change)])
        with self.assertRaises(ValueError):
            diagnostics.timelines([self.submission], self.paths, [trace, other])

    def test_one_file_can_have_both_resolved_sites_and_separate_text_matches(self):
        self.paths[0].update(literal_paths="a.kt|b.kt", text_paths="a.kt|b.kt", site_paths="a.kt")
        self.paths[1].update(literal_paths="-", site_paths="-")
        data = self.joined()
        self.assertEqual(data["reference_files_in_text"], 2)
        self.assertEqual(data["reference_files_shown"], 1)
        self.assertEqual(data["reference_files_shown_and_changed"], 1)
        for index, invalid in [(0, "c.kt"), (1, "a.kt")]:
            with self.subTest(index=index), self.assertRaises(ValueError):
                previous = self.paths[index].copy()
                self.paths[index].update(text_paths=invalid)
                try:
                    self.joined()
                finally:
                    self.paths[index] = previous
