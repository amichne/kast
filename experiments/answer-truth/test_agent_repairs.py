"""Check the unit of analysis, treatment assignments and proof of a verified repair."""

import unittest
from unittest.mock import patch
from dataclasses import asdict, replace
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_repairs as study
from agent_navigation import Runner, Workspace


def attempt(task, number, runner, policy, tokens, passed=True):
    return study.Attempt(
        id="r011a", task=task, round=number, model=runner.value[0], effort=runner.value[1],
        policy=policy, kast_commit="a" * 40, version="0.0.1", patch="e" * 64,
        public="PASS", checked=1, grade="PASS" if passed else "TEST_FAILED",
        passed=10 if passed else 9, failed=int(not passed), skipped=1,
        test_ids="b" * 64, skip_ids="c" * 64, commands=5, clipped=0, queries="-",
        launch=2, issue=3, actions=2, shell=tokens - 10, semantic=0, feedback=2, reply=1,
        total=tokens,
    )


class RepairTest(unittest.TestCase):
    def test_conditional_totals_reconcile_even_if_sum_and_paired_change_disagree(self):
        rows = [attempt(task, n, Runner.SOL, arm, tokens, verified)
                for task, rounds in [
                    ("one", [(True, True, 100, 25), (True, True, 1000, 1500), (True, False, 50, 75)]),
                    ("two", [(False, True, 80, 40), (False, False, 100, 90), (False, False, 30, 60)])]
                for n, (left, right, first, second) in enumerate(rounds, 1)
                for arm, tokens, verified in (("source", first, left), ("directed", second, right))]
        result = study.compare(rows[::-1], Runner.SOL, "directed")
        by_grade = {(o.baseline_verified, o.treatment_verified): o for o in result.outcomes}
        self.assertEqual(len(by_grade), 4)
        self.assertEqual(by_grade[True, False].pairs, 1)
        self.assertEqual(by_grade[False, True].treatment_tokens, 40)
        self.assertEqual(by_grade[False, False].baseline_tokens, 130)
        self.assertEqual(sum(o.pairs for o in result.outcomes), result.pairs)
        self.assertEqual(sum(o.baseline_tokens for o in result.outcomes), result.baseline_tokens)
        self.assertEqual(sum(o.treatment_tokens for o in result.outcomes), result.treatment_tokens)
        both = by_grade[True, True]
        self.assertEqual((both.pairs, both.baseline_tokens, both.treatment_tokens), (2, 1100, 1525))
        self.assertLess(both.ratio, 1)
        self.assertAlmostEqual(both.ratio, result.both_ratio)
        self.assertEqual(both.pairs, result.both)

    def test_no_observed_pairs_is_distinct_from_an_equal_exchange(self):
        rows = [attempt("one", n, Runner.LUNA, arm, 100) for n in study.ROUNDS for arm in ("source", "optional")]
        result = study.compare(rows, Runner.LUNA, "optional")
        self.assertEqual([o.ratio for o in result.outcomes], [1, None, None, None])
        self.assertEqual([o.pairs for o in result.outcomes], [3, 0, 0, 0])

    def test_verified_counts_at_each_size_keep_short_failures_in_the_denominator(self):
        rows = [attempt("one", n, Runner.SOL, arm, tokens, passed)
                for arm, attempts in [
                    ("source", [(8000, True), (8001, True), (100, False)]),
                    ("directed", [(400, False), (16000, True), (32000, True)]),
                    ("focused", [(32001, True), (16100, True), (100, True)]),
                ]
                for n, (tokens, passed) in enumerate(attempts, 1)]
        rows.append(attempt("one", 1, Runner.LUNA, "source", 100))
        result = study.compare(rows, Runner.SOL, "directed")
        self.assertEqual(result.pairs, 3)
        self.assertEqual(result.within, (
            study.VerifiedWithin(8000, 1, 0),
            study.VerifiedWithin(16000, 2, 1),
            study.VerifiedWithin(32000, 2, 2),
        ))
        rerun = study.compare(rows, Runner.SOL, "focused", "directed")
        self.assertEqual(rerun.within[-1], study.VerifiedWithin(32000, 2, 2))
        self.assertEqual(rerun.treatment_verified, 3)

    def test_sensitivity_omits_an_entire_issue_in_both_groups(self):
        rows = [
            attempt(task, r, Runner.SOL, arm, cost, passed)
            for task, treatment_cost in [("one", 50), ("two", 200)]
            for r in study.ROUNDS
            for arm, cost, passed in [("source", 100, True), ("directed", treatment_cost, task == "two")]
        ]
        rows.append(attempt("other", 1, Runner.LUNA, "source", 100))
        rows.append(attempt("unused", 1, Runner.SOL, "optional", 200))
        omitted = study.leave_one_out(rows, Runner.SOL, "directed")
        self.assertEqual(set(omitted), {"one", "two"})
        self.assertEqual(omitted["one"].pairs, 3)
        self.assertEqual(omitted["one"].treatment_verified, 3)
        self.assertAlmostEqual(omitted["one"].ratio, 2)
        self.assertEqual(omitted["two"].treatment_verified, 0)
        self.assertAlmostEqual(omitted["two"].ratio, 0.5)
        self.assertEqual(study.leave_one_out(rows[:6], Runner.SOL, "directed"), {})
        self.assertEqual(study.sensitivity(rows[:6], Runner.SOL, "directed"), "Only one issue")
        self.assertIn("measured token change -50.0% to +100.0%", study.sensitivity(rows, Runner.SOL, "directed"))
        with self.assertRaises(ValueError):
            study.leave_one_out(rows[1:], Runner.SOL, "directed")

    def test_three_repeats_give_one_vote_and_both_success_is_a_subset(self):
        rows = []
        for task, source, requested in [("a", [0, 0, 0], [1, 1, 1]),
                                        ("b", [1, 0, 1], [0, 0, 1]),
                                        ("c", [1, 1, 1], [1, 1, 1])]:
            for i in range(3):
                rows.append(attempt(task, i + 1, Runner.SOL, "source", 100, source[i]))
                rows.append(attempt(task, i + 1, Runner.SOL, "directed", 50, requested[i]))
        rows.append(attempt("b", 1, Runner.SOL, "optional", 500))
        rows.append(attempt("b", 1, Runner.LUNA, "source", 500))
        result = study.compare(rows, Runner.SOL, "directed")
        self.assertEqual((result.baseline_verified, result.treatment_verified, result.pairs), (5, 7, 9))
        self.assertEqual(result.completion, study.Directions(1, 1, 1))
        self.assertEqual(result.completion.p, 1)
        self.assertEqual(result.text, study.Directions(3, 0, 0))
        self.assertEqual(result.text.p, 0.25)
        self.assertAlmostEqual(result.ratio, 0.5)
        self.assertEqual((result.both, result.both_lower), (4, 4))
        self.assertAlmostEqual(result.both_ratio, 0.5)

    def test_equal_products_are_ties_even_with_different_sums(self):
        rows = [attempt("task", i + 1, Runner.LUNA, arm, tokens, False)
                for arm, values in (("source", (20, 60, 200)), ("directed", (80, 30, 100)))
                for i, tokens in enumerate(values)]
        result = study.compare(rows, Runner.LUNA, "directed")
        self.assertEqual(result.text, study.Directions(0, 0, 1))
        self.assertEqual(result.text.p, 1)
        self.assertAlmostEqual(result.ratio, 1)
        self.assertIsNone(result.both_ratio)
        for incomplete in ([], rows[:-1], rows + [rows[-1]], rows[1:3] + rows[4:]):
            with self.subTest(size=len(incomplete)), self.assertRaises(ValueError):
                study.compare(incomplete, Runner.LUNA, "directed")

    def test_joint_changes_count_issues_with_more_verified_patches_and_less_text(self):
        rows = []
        for task, delta, tokens in [
            ("win", 1, 70), ("win_two", 2, 80), ("trade", 1, 130), ("loss", -1, 80),
            ("loss_two", -1, 120), ("level", 0, 100), ("smaller", 0, 60),
        ]:
            for n in study.ROUNDS:
                rows.append(attempt(task, n, Runner.LUNA, "source", 100, n == 1))
                rows.append(attempt(task, n, Runner.LUNA, "focused", tokens, n <= 1 + delta))
        joint = study.compare(rows, Runner.LUNA, "focused").text_by_completion
        self.assertEqual(joint.more_verified, study.Directions(2, 1, 0))
        self.assertEqual(joint.fewer_verified, study.Directions(1, 1, 0))
        self.assertEqual(joint.same_verified, study.Directions(1, 0, 1))

    def test_tokens_per_verified_repair_charge_unsuccessful_attempts_to_their_group(self):
        rows = [attempt("one", n, Runner.SOL, policy, count, passed)
                for n in study.ROUNDS
                for policy, count, passed in [("source", 100, n == 2), ("directed", 70, False)]]
        comparison = study.compare(rows, Runner.SOL, "directed")
        self.assertEqual((comparison.baseline_tokens, comparison.treatment_tokens), (300, 210))
        self.assertEqual(comparison.tokens_per_verified, (300, None))
        self.assertLess(comparison.ratio, 1)
        self.assertIsNone(comparison.both_ratio)

    def test_empty_name_search_is_a_successful_exit_without_a_declaration(self):
        header = "addReturns: complete. No declaration has this name.\n"
        end = "[exit 0]\n"
        self.assertEqual(study.reply_kind("find", 0, header + end), "no_declaration")
        self.assertEqual(study.reply_kind("find", 0, header * 2 + end), "no_declaration")
        for other in ("FunSpec: complete.\n- demo.FunSpec at Demo.kt lines 1-4\n",
                      "Text matches, 1:\n", "[clipped]\n"):
            with self.subTest(other=other):
                self.assertEqual(study.reply_kind("find", 0, header + other + end), "exit_zero")
        self.assertEqual(study.reply_kind("uses", 0, header + end), "exit_zero")
        self.assertEqual(study.reply_kind("find", 10, header + "Text matches, 4:\n"), "text_only")

    def test_partial_search_with_a_declaration_keeps_the_mixed_result(self):
        missing = "A: not complete: not exhaustive. No declaration has this name.\nText matches, 4:\n"
        hit = "B: complete. Locals not searched.\n- demo.B at src/B.kt lines 3-7, used 1 time.\n"
        self.assertEqual(study.reply_kind("find", 10, missing + hit), "partial")
        self.assertEqual(study.reply_kind("find", 10, hit + missing), "partial")
        self.assertEqual(study.reply_kind("find", 10, missing + "  - src/A.kt: 1\n[exit 10]\n"), "text_only")

    def test_empty_search_keeps_tokens_and_does_not_excuse_inconsistent_commands(self):
        a = replace(attempt("sse", 1, Runner.SOL, "directed", 100),
                    queries="find=0", commands=6, semantic=18, actions=20, shell=54)
        search = study.Command(a.id, a.task, 2, "find", 0, "no_declaration", 1, "-", 4, 18, 0)
        study.check_commands([a], [search])
        for changed in ({"verb": "uses"}, {"status": 10}, {"clipped": 1}):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                replace(search, **changed).check(a)

    def test_query_receipts_include_help_timeouts_and_partial_exits_in_order(self):
        a = replace(attempt("sse", 1, Runner.SOL, "directed", 100),
                    queries="help=0,find=124,find=10,uses=0", commands=8, semantic=26,
                    actions=20, shell=46, clipped=1)
        calls = [study.Command(a.id, a.task, i, verb, code, kind, int(i < 6), "-", 4, n, int(i == 6))
                 for i, verb, code, kind, n in [(2, "help", 0, "help", 8),
                                               (3, "find", 124, "timeout", 4),
                                               (4, "find", 10, "text_only", 6),
                                               (6, "uses", 0, "exit_zero", 8)]]
        study.check_commands([a], calls)
        for incorrect in (calls[1:], calls[::-1], [*calls, calls[0]]):
            with self.assertRaises(ValueError):
                study.check_commands([a], incorrect)
        for changed in ({"task": "mapped"}, {"id": "r012b"}, {"request_tokens": 20},
                        {"response_tokens": 9}, {"operation": 8}, {"clipped": 0, "status": 10},
                        {"result": "timeout"}, {"before_check": 2}):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                study.check_commands([a], [*calls[:-1], replace(calls[-1], **changed)])

    def test_adjust_all_four_probabilities_in_one_family(self):
        self.assertEqual(study.holm([0.5, 0.01, 1, 0.012]), [1, 0.04, 1, 0.04])
        for values in ([0.5], [0, 0, 0, -0.5], [0, 0, 0, 1.5]):
            with self.assertRaises(ValueError):
                study.holm(values)

    def test_cutoff_preserves_original_rotations_and_all_300_assigned_rows(self):
        planned = study.assignments(study.TASKS)
        expected = {key: slot for key, slot in planned.items()
                    if not key.startswith(("r133", "r16"))}
        self.assertEqual(study.cutoff_assignments(), expected)
        self.assertEqual(len(expected), 300)
        controls = [study.Task(task, project, study.BASES[project], "1" * 40, "TEST_FAILED", 1,
                               10, 1, "b" * 64, "c" * 64, "d" * 64, "e" * 64, "f" * 64)
                    for project, tasks in study.PROJECTS.items() for task in tasks if task != "ctxname"]
        rows = [replace(attempt(*slot, 100), id=key) for key, slot in expected.items()]
        with patch.object(study, "records", side_effect=[controls, rows]):
            observed = study.load(cutoff=True)
        complete, partial = study.split_cutoff(observed)
        self.assertEqual(len(complete), 288)
        self.assertEqual(len(partial), 12)
        self.assertEqual({(a.task, a.round) for a in partial}, {("extension", 1), ("extension", 2)})
        self.assertEqual(study.compare(complete, Runner.SOL, "directed").pairs, 48)
        with patch.object(study, "records", side_effect=[controls, rows]), self.assertRaises(ValueError):
            study.load()
        extra = replace(attempt(*planned["r133a"], 100), id="r133a")
        for invalid in (rows[:-1], rows + [extra], rows + rows[:1], rows[:-1] + rows[:1]):
            with patch.object(study, "records", side_effect=[controls, invalid]), self.assertRaises(ValueError):
                study.load(cutoff=True)
        with patch.object(study, "records", side_effect=[controls, rows[:-1] + [replace(rows[-1], grade="INFRA")]]):
            with self.assertRaises(ValueError):
                study.load(cutoff=True)

    def test_assignment_rotates_and_source_cannot_call_kast(self):
        slots = study.assignments(["sse", "mapped"])
        self.assertEqual(len(slots), 36)
        self.assertEqual(slots["r011a"], ("sse", 1, Runner.SOL, "source"))
        self.assertEqual(slots["r011b"], ("sse", 1, Runner.LUNA, "directed"))
        self.assertEqual(slots["r012a"], ("sse", 2, Runner.LUNA, "optional"))
        self.assertEqual(slots["r021a"], ("mapped", 1, Runner.LUNA, "optional"))
        rows = [replace(attempt(*slot, 100), id=key) for key, slot in slots.items()]
        study.check_schedule(rows, slots)
        for change in ({"effort": "high"}, {"policy": "directed"}, {"round": 3},
                       {"task": "mapped"}, {"kast_commit": "f" * 40}, {"version": "0.0.2"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                study.check_schedule([replace(rows[0], **change), *rows[1:]], slots)
        for bad in (rows[1:], rows + rows[:1], rows[:-1] + rows[:1]):
            with self.assertRaises(ValueError):
                study.check_schedule(bad, slots)

    def test_public_success_is_insufficient_and_skip_identities_must_match(self):
        task = study.Task("sse", "http4k", Workspace.HTTP4K.revision, "1" * 40, "TEST_FAILED", 1,
                          10, 1, "b" * 64, "c" * 64, "d" * 64, "e" * 64, "f" * 64)
        row = attempt("sse", 1, Runner.SOL, "source", 100)
        row.check(task)
        revised = replace(row, public="COMPILE_FAILED,COMPILE_FAILED", checked=0)
        revised.check(task)
        self.assertIsNone(revised.submitted_check)
        self.assertEqual(row.submitted_check, "PASS")
        failed = replace(row, grade="TEST_FAILED", passed=9, failed=1)
        failed.check(task)
        self.assertFalse(failed.verified)
        broken = replace(row, grade="COMPILE_FAILED", passed=0, test_ids="-", skip_ids="-", skipped=0)
        broken.check(task)
        self.assertFalse(broken.verified)
        for change in ({"grade": "INFRA"}, {"passed": 9}, {"test_ids": "a" * 64},
                       {"skip_ids": "a" * 64}, {"skipped": 2}, {"patch": "-"},
                       {"grade": "TEST_FAILED"}, {"grade": "COMPILE_FAILED"},
                       {"failed": 1}, {"total": 88}, {"clipped": -1}, {"shell": -1},
                       {"queries": "find=0"}, {"semantic": 1, "shell": 89}, {"checked": 2},
                       {"checked": -1}, {"public": "-"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                replace(row, **change).check(task)

    def test_follow_up_uses_only_source_sol_misses_and_never_reuses_a_source_result(self):
        slots = study.assignments(study.TASKS)
        excluded_misses = {("sse", Runner.LUNA, "source"), ("sse", Runner.SOL, "directed")}
        rows = []
        for key, (task, r, runner, policy) in slots.items():
            passed = (task, runner, policy) not in excluded_misses
            if (task, r, runner, policy) == ("mapped", 2, Runner.SOL, "source"):
                passed = False
            rows.append(replace(attempt(task, r, runner, policy, 100, passed), id=key))
        follow_up = study.follow_up_assignments(rows)
        self.assertEqual(len(follow_up), 18)
        self.assertEqual(follow_up["f021a"], ("mapped", 1, Runner.LUNA, "focused"))
        self.assertTrue(set(follow_up).isdisjoint(slots))
        fresh = [replace(attempt(*slot, 100), id=key) for key, slot in follow_up.items()]
        study.check_schedule(fresh, follow_up)
        self.assertEqual(study.compare(fresh, Runner.SOL, "focused").baseline_verified, 3)
        self.assertEqual(study.compare(fresh, Runner.LUNA, "focused", "directed").baseline_verified, 3)
        with self.assertRaises(ValueError):
            study.check_schedule(fresh + [rows[0]], follow_up)
        with self.assertRaises(ValueError):
            study.follow_up_assignments(rows[1:])

    def test_no_follow_up_can_be_reported_without_a_missed_source_task(self):
        rows = [replace(attempt(*slot, 100), id=key) for key, slot in study.assignments(study.TASKS).items()]
        with TemporaryDirectory() as tmp:
            self.assertEqual(study.follow_up(rows, Path(tmp)), [])
            (Path(tmp) / "repair-follow-up.tsv").touch()
            with self.assertRaises(ValueError):
                study.follow_up(rows, Path(tmp))

    def test_records_round_trip_and_reject_missing_or_extra_cells(self):
        row = attempt("sse", 1, Runner.SOL, "source", 100)
        header = "\t".join(asdict(row)) + "\n"
        values = "\t".join(map(str, asdict(row).values()))
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / "results.tsv"
            path.write_text(header + values + "\n")
            self.assertEqual(study.records(path, study.Attempt), [row])
            for bad in (header + values + "\tunused", header + values.rsplit("\t", 1)[0],
                        header.replace("effort", "model") + values, header + values + "x"):
                with self.assertRaises(ValueError):
                    path.write_text(bad)
                    study.records(path, study.Attempt)

    def test_failures_in_a_real_control_are_required(self):
        task = study.Task("sse", "http4k", Workspace.HTTP4K.revision, "1" * 40, "TEST_FAILED", 1,
                          10, 1, "b" * 64, "c" * 64, "d" * 64, "e" * 64, "f" * 64)
        task.check()
        replace(task, red="COMPILE_FAILED", red_failures=0).check()
        for change in ({"project": "KotlinPoet"}, {"base": "4" * 40}, {"red": "PASS"}, {"red_failures": 0},
                       {"passed": 0}, {"skip_ids": "-"}, {"checks": "-"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                replace(task, **change).check()

    def test_optional_nonuse_and_failed_query_stay_in_the_assigned_groups(self):
        row = attempt("sse", 1, Runner.SOL, "optional", 100)
        self.assertEqual(row.calls, ())
        with self.assertRaises(ValueError):
            replace(row, queries="help=unexpected").calls
        used = replace(row, policy="directed", queries="help=0,find=1,uses=0")
        self.assertEqual(used.calls, (("find", 1), ("uses", 0)))


if __name__ == "__main__":
    unittest.main()
