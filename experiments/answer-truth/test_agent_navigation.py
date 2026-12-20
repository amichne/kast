"""Controls for grading active navigation without an initial candidate list."""

import unittest

import agent_navigation as study
import compiler_oracle as oracle

A = "core/core/src/main/kotlin/demo/Log.kt"
B = "core/core/src/test/kotlin/demo/LogTest.kt"


class SubmissionTest(unittest.TestCase):
    def test_unknown_and_empty_are_different_even_on_a_negative_control(self):
        answers = study.parse_answers("A -\nB ?", ("A", "B"))
        self.assertTrue(study.grade(answers["A"], frozenset()).exact)
        self.assertFalse(study.grade(answers["B"], frozenset()).exact)

    def test_grade_does_not_credit_another_overload_or_drop_a_missing_file(self):
        answer = study.parse_answers(f"A {A}:7 {A}:9", ("A",))["A"]
        result = study.grade(answer, frozenset((f"{A}:7", f"{B}:3")))
        self.assertEqual(result.missing, {f"{B}:3"})
        self.assertEqual(result.extra, {f"{A}:9"})
        self.assertFalse(result.exact)

    def test_missing_duplicate_foreign_or_invalid_answers_invalidate_a_packet(self):
        for text in ("", "A -", "A -\nA -\nB -", "A -\nB -\nC -", "A -\nB",
                     "A -\nB ../wrong.kt:2", f"A {A}:0\nB -"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                study.parse_answers(text, ("A", "B"))

    def test_oracle_counts_distinct_lines_inside_module_only(self):
        uses = frozenset((
            oracle.Use(B, 4, 1, oracle.UseKind.IMPORT),
            oracle.Use(B, 8, 3, oracle.UseKind.CALLABLE_REFERENCE),
            oracle.Use(A, 5, 4, oracle.UseKind.USE),
            oracle.Use(A, 5, 9, oracle.UseKind.USE),
            oracle.Use("other/src/main/kotlin/Ignore.kt", 3, 1, oracle.UseKind.USE),
        ))
        self.assertEqual(study.expected(oracle.Compiled("example", uses)), {f"{A}:5"})
        with self.assertRaises(ValueError):
            study.expected(oracle.NotAnnotatable("example"))


class ExposureTest(unittest.TestCase):
    def test_source_exposure_or_missing_receipt_invalidates_a_run(self):
        for events in ("", "uses\t0\t42", "status\t0\t10", "source\t0\t-1"):
            with self.subTest(events=events), self.assertRaises(ValueError):
                study.exposure(events, study.Arm.SOURCE)

    def test_help_and_failed_attempts_do_not_prove_a_successful_query(self):
        receipt = study.exposure("help\t0\t77\nuses\t10\t230\nuses\t0\t100", study.Arm.KAST)
        self.assertEqual((receipt.commands, receipt.attempts, receipt.successes, receipt.bytes), (3, 2, 1, 407))

    def test_optional_nonuse_stays_in_the_kast_arm(self):
        receipt = study.exposure("source\t0\t55", study.Arm.KAST)
        self.assertEqual(receipt.attempts, 0)


class PairTest(unittest.TestCase):
    def setUp(self):
        self.packet = study.Packet("dev", ("foo",))
        self.version = "a" * 40 + " 0.0.1 " + study.nav.REVISION
        self.source = f"dev\tgpt-6.2-sol\tlow\tsource\t{self.version}\tsource:0:35\tA -"
        self.kast = f"dev\tgpt-6.2-sol\tlow\tkast\t{self.version}\tuses:0:12\tA {A}:8"

    def test_mismatched_build_effort_runner_duplicate_or_missing_arm_fails(self):
        for second in ("", self.source, self.kast.replace("low", "high"),
                       self.kast.replace("0.0.1", "0.0.2"), self.kast.replace("a"*40, "b"*40),
                       self.kast.replace(study.nav.REVISION, "c"*40),
                       self.kast.replace("6.2-sol\tlow", "6-luna\thigh")):
            with self.subTest(second=second), self.assertRaises(ValueError):
                study.pairs((self.packet,), self.source + "\n" + second, (study.Runner.SOL,))

    def test_reversing_the_order_preserves_the_pair(self):
        first = study.pairs((self.packet,), self.source + "\n" + self.kast, (study.Runner.SOL,))
        second = study.pairs((self.packet,), self.kast + "\n" + self.source, (study.Runner.SOL,))
        self.assertEqual(first, second)
        self.assertEqual(len(first), 1)
        self.assertEqual(first[0].kast.answers["A"], {f"{A}:8"})
        self.assertFalse(first[0].source.answers["A"])

    def test_a_stage_cannot_mix_builds_even_when_every_pair_matches(self):
        first = self.source + "\n" + self.kast
        second = first.replace("dev", "next").replace("0.0.1", "0.0.2")
        with self.assertRaises(ValueError):
            study.pairs((self.packet, study.Packet("next", ("bar",))), first + "\n" + second, (study.Runner.SOL,))

    def test_summary_counts_tasks_paired_wins_and_control_errors_separately(self):
        pair = study.pairs((self.packet,), self.source + "\n" + self.kast, (study.Runner.SOL,))[0]
        positive = study.summarize([pair], {"foo": frozenset({f"{A}:8"})})
        self.assertEqual((positive.source.exact, positive.kast.exact, positive.kast_only, positive.source_only),
                         (0, 1, 1, 0))
        self.assertEqual(positive.source.missing, 1)
        self.assertEqual((positive.source.packets_correct, positive.kast.packets_correct), (0, 1))
        negative = study.summarize([pair], {"foo": frozenset()})
        self.assertEqual((negative.source_only, negative.kast.extra), (1, 1))

    def test_same_result_comparison_requires_two_perfect_packets_and_strictly_less_output(self):
        plan = tuple(study.Packet("clear" + str(i), (str(i), str(i + 10))) for i in range(4))
        rows = []
        for packet, tokens, last in zip(plan, (6, 9, 12, 4), ("-", "-", "-", "?"), strict=True):
            rows.append(f"{packet.name}\tgpt-6.2-sol\tlow\tsource\t{self.version}\tsource:0:35:9\tA -\tB -")
            rows.append(f"{packet.name}\tgpt-6.2-sol\tlow\tkast\t{self.version}\tsource:0:35:{tokens}\tA -\tB {last}")
        pairs = study.pairs(plan, "\n".join(rows), (study.Runner.SOL,))
        truth = {target: frozenset() for packet in plan for target in packet.targets}
        scores = study.summarize(pairs, truth)
        self.assertEqual(scores.output, study.OutputComparison(pairs=4, fewer_with_kast=2,
                                                                solved_by_both=3, fewer_on_shared_solutions=1))
        with self.assertRaises(ValueError):
            study.compare_output(pairs, {"missing"})

    def test_untokenized_sessions_do_not_report_zero_tokens(self):
        group = study.pairs((self.packet,), self.source + "\n" + self.kast, (study.Runner.SOL,))
        self.assertIsNone(study.summarize(group, {"foo": frozenset()}).output)
        with self.assertRaises(ValueError):
            study.compare_output(group, set())

    def test_summary_refuses_to_pool_runners_or_count_repeats_as_new_cases(self):
        other = self.source.replace("6.2-sol\tlow", "6-luna\thigh")
        rows = "\n".join([self.source, self.kast, other, other.replace("source\t", "kast\t")])
        pairs = study.pairs((self.packet,), rows, tuple(study.Runner))
        for group in (pairs, [pairs[0], pairs[0]], []):
            with self.subTest(group=group), self.assertRaises(ValueError):
                study.summarize(group, {"foo": frozenset()})


class PromptTest(unittest.TestCase):
    def test_no_answer_or_tool_hint_reaches_the_source_arm(self):
        packet = study.Packet("orient", (f"{A}:10:send", f"{B}:20:get"))
        source = study.prompt(packet, study.Arm.SOURCE)
        tool = study.prompt(packet, study.Arm.KAST)
        self.assertNotIn("kast", source.lower())
        self.assertNotIn("compiler", source.lower())
        self.assertIn("kast --help", tool)
        for text in (source, tool):
            self.assertIn(f"A {A}:10 send", text)
            self.assertIn(f"B {B}:20 get", text)
        self.assertEqual(source.split("Targets\n")[1], tool.split("Targets\n")[1])

    def test_the_same_wait_instruction_reaches_both_check_arms(self):
        for arm in study.Arm:
            self.assertIn("write_stdin", study.prompt(study.Packet("check1", (f"{A}:10:send",)), arm))
            self.assertNotIn("write_stdin", study.prompt(study.Packet("stress", (f"{A}:10:send",)), arm))

    def test_guided_example_uses_placeholders_and_scopes_the_relation(self):
        packet = study.Packet("check1", (f"{A}:10:send",))
        self.assertIn("kast uses --name NAME --file PATH --line LINE --relation-in core/core",
                      study.prompt(packet, study.Arm.KAST))
        self.assertNotIn("kast", study.prompt(packet, study.Arm.SOURCE).lower())


class InspectionTest(unittest.TestCase):
    def test_only_direct_read_commands_reach_kast(self):
        for command in ("kast reset --yes", "kast agent install", "kast uses x | cat", "kast"):
            with self.subTest(command=command), self.assertRaises(ValueError):
                study.inspection(command, study.Arm.KAST)
        for command in ("kast --help", "rg name; kast uses --ref R", "cat ../results"):
            with self.subTest(command=command), self.assertRaises(ValueError):
                study.inspection(command, study.Arm.SOURCE)
        self.assertEqual(study.inspection("kast uses --help", study.Arm.KAST).kind, "help")
        self.assertEqual(study.inspection("kast uses --ref R", study.Arm.KAST).kind, "uses")

    def test_source_receipt_keeps_full_pipeline_and_no_semantic_credit(self):
        command = "rg -l 'fun send' core/core/src | sort"
        parsed = study.inspection(command, study.Arm.KAST)
        self.assertEqual(parsed.kind, "source")
        self.assertEqual(parsed.argv[-1], command)


class InterfaceTest(unittest.TestCase):
    def test_disposable_checkout_records_source_output_and_seals_the_submission(self):
        import subprocess
        import tempfile
        from pathlib import Path

        with tempfile.TemporaryDirectory() as root:
            work = Path(root)
            (work / "http4k").mkdir()
            session = work / "runs" / "test-sol-source"
            (session / "home").mkdir(parents=True)
            look = session / "look"
            look.symlink_to(Path(__file__).resolve().with_name("agent_navigation_session.py"))

            def invoke(command, stdin=""):
                return subprocess.run([str(look), command], input=stdin, text=True, capture_output=True)

            self.assertEqual(invoke("printf hello").stdout, "hello")
            self.assertNotEqual(invoke("kast --help").returncode, 0)
            self.assertEqual(invoke("submit", "A -\n").returncode, 0)
            self.assertNotEqual(invoke("submit", "A ?\n").returncode, 0)
            self.assertNotEqual(invoke("printf bye").returncode, 0)
            self.assertEqual((session / "answer").read_text(), "A -\n")
            self.assertEqual((session / "events").read_text(), "source\t0\t5\n")
            self.assertFalse((session / "commands").exists())


class PlanTest(unittest.TestCase):
    def test_pinned_plan_keeps_development_names_out_of_the_check(self):
        packets = study.plan()
        self.assertEqual([p.name for p in packets], ["smoke", "orient", "stress",
                                                     "check1", "check2", "check3", "check4", "check5", "check6"])
        development = {t.split(":")[-1] for p in packets[:3] for t in p.targets}
        check = [t.split(":")[-1] for p in packets[3:] for t in p.targets]
        self.assertEqual(len(check), 24)
        self.assertEqual(len(set(check)), 24)
        self.assertTrue(development.isdisjoint(check))
        probes = {p.id: p for p in oracle.load_frozen(study.ORACLE).probes}
        for packet in packets:
            for target in packet.targets:
                self.assertIsInstance(probes[target], oracle.Compiled)

    def test_bad_packet_sizes_and_duplicate_targets_are_rejected(self):
        for targets in ((), ("x", "x"), tuple(map(str, range(27)))):
            with self.subTest(targets=targets), self.assertRaises(ValueError):
                study.Packet("broken", targets)


class RecordsTest(unittest.TestCase):
    def test_saved_session_keeps_model_effort_build_and_inspections(self):
        import tempfile
        from pathlib import Path

        with tempfile.TemporaryDirectory() as root:
            session = Path(root) / "trial-luna-kast"
            session.mkdir()
            version = "a" * 40 + " 0.0.123 " + study.nav.REVISION
            (session / "version").write_text(version + "\n")
            (session / "events").write_text("help\t0\t15\nuses\t0\t97\n")
            (session / "answer").write_text(f"A {A}:2\nB -\n")
            self.assertEqual(study.record(session),
                             f"trial\tgpt-6-luna\thigh\tkast\t{version}\thelp:0:15 uses:0:97\tA {A}:2\tB -")


class GuidedTest(unittest.TestCase):
    def test_guided_pass_reuses_every_check_target_and_changes_neither_order_nor_oracle(self):
        first = study.stage_packets("check")
        second = study.stage_packets("guided")
        self.assertEqual([p.name for p in second], [f"guided{i}" for i in range(1, 7)])
        self.assertEqual([p.targets for p in first], [p.targets for p in second])

    def test_static_binding_and_empty_result_rules_reach_both_arms(self):
        packet = study.Packet("guided1", (f"{A}:10:send",))
        for arm in study.Arm:
            text = study.prompt(packet, arm)
            self.assertIn("statically", text)
            self.assertIn("empty", text)
            self.assertIn("write_stdin", text)
            self.assertEqual("kast" in text.lower(), arm == study.Arm.KAST)
        self.assertIn("For each target, first run", study.prompt(packet, study.Arm.KAST))

    def test_rejects_a_stage_outside_the_plan(self):
        with self.assertRaises(ValueError):
            study.stage_packets("check2")

    def test_audit_matches_only_an_exact_scoped_command_and_never_keeps_shell_text(self):
        from agent_navigation_session import command_label

        packet = study.Packet("guided1", (f"{A}:10:send",))
        command = f"kast uses --name send --file {A} --line 10 --relation-in core/core"
        for text, wanted in [(command, "uses.A"), (command + " --dispatch", "uses"),
                             (command.replace("10", "11"), "uses"), ("rg example", "source")]:
            with self.subTest(text=text):
                self.assertEqual(command_label(study.inspection(text, study.Arm.KAST), packet), wanted)


class AuditTest(unittest.TestCase):
    def test_grouped_lines_can_match_sites_but_never_earn_strict_credit(self):
        response = study.parse_answers(f"A {A}:7,9 {B}:3", ("A",))["A"]
        expected = frozenset((f"{A}:7", f"{A}:9", f"{B}:3"))
        result = study.grade(response, expected)
        self.assertTrue(result.exact)
        self.assertFalse(result.raw_exact)
        self.assertEqual(study.grade(response, expected - {f"{A}:7"}).extra, {f"{A}:7"})

    def test_a_repeated_call_line_keeps_the_set_but_fails_strict_grading(self):
        for row in [f"{A}:7 {A}:7", f"{A}:7,7", f"{A}:7,9 {A}:9"]:
            with self.subTest(row=row):
                answers = study.parse_answers(f"A {row}\nB -", ("A", "B"))
                self.assertIsInstance(answers["A"], study.NonstandardLines)
                self.assertTrue(answers["A"].duplicates)
                self.assertFalse(study.grade(answers["A"], answers["A"].sites).raw_exact)
                self.assertTrue(study.grade(answers["A"], answers["A"].sites).exact)
                self.assertTrue(study.grade(answers["B"], frozenset()).raw_exact)

    def test_grouping_cannot_hide_invalid_lines_or_wrong_paths(self):
        for row in [f"{A}:7,0", f"{A}:7,", f"{A}:7-9", "bad:1,2"]:
            with self.subTest(row=row), self.assertRaises(ValueError):
                study.parse_answers("A " + row, ("A",))

    def test_successful_scoped_queries_count_once_per_label_and_exclude_failures(self):
        receipt = study.exposure("uses.A\t0\t15\nuses.B\t64\t14\nuses.A\t0\t15\nuses\t0\t120", study.Arm.KAST)
        self.assertEqual(receipt.queried, {"A"})
        self.assertEqual((receipt.attempts, receipt.successes), (4, 3))
        with self.assertRaises(ValueError):
            study.exposure("uses.A\t0\t15", study.Arm.SOURCE)


class ReceiptFailureTest(unittest.TestCase):
    def test_interrupted_commands_cannot_disappear_or_earn_credit(self):
        import subprocess
        from agent_navigation_session import run_inspection

        from pathlib import Path
        from unittest.mock import MagicMock, patch
        import signal

        child = MagicMock(pid=100)
        child.communicate.side_effect = subprocess.TimeoutExpired("kast", 180, output=b"partial")
        with patch("agent_navigation_session.subprocess.Popen") as start, patch("os.killpg") as kill:
            start.return_value.__enter__.return_value = child
            result = run_inspection(study.inspection("kast uses --ref test", study.Arm.KAST), Path("."), {})
            self.assertTrue(start.call_args.kwargs["start_new_session"])
            kill.assert_called_once_with(100, signal.SIGKILL)
        self.assertEqual(result.returncode, 124)
        self.assertTrue(result.stdout.startswith(b"partial"))
        self.assertIn(b"timed out", result.stdout)
        self.assertNotIn(b"--ref", result.stdout)


class FamilyTest(unittest.TestCase):
    def test_family_pass_pairs_distinct_declarations_sharing_a_name_without_reusing_targets(self):
        selected = study.stage_packets("family")
        self.assertEqual(len(selected), 6)
        targets = [t for p in selected for t in p.targets]
        self.assertEqual(len(set(targets)), 12)
        self.assertTrue(set(targets).isdisjoint(t for p in study.plan() for t in p.targets))
        for packet in selected:
            self.assertEqual(len({t.split(":")[-1] for t in packet.targets}), 1)
            for arm in study.Arm:
                text = study.prompt(packet, arm)
                self.assertIn("same name", text)
                self.assertIn("full path for every line", text)
                self.assertEqual("kast" in text.lower(), arm == study.Arm.KAST)


class OutputLimitTest(unittest.TestCase):
    def test_same_tasks_and_limits_reach_both_arms(self):
        followup = study.stage_packets("budget")
        self.assertEqual([p.targets for p in followup], [p.targets for p in study.stage_packets("family")])
        for arm in study.Arm:
            text = study.prompt(followup[0], arm)
            self.assertIn("32768 bytes", text)
            self.assertIn("4096 bytes", text)
            self.assertIn("head -c", text)
            self.assertEqual("kast" in text.lower(), arm == study.Arm.KAST)

    def test_clipped_scoped_query_never_counts_as_successful(self):
        from agent_navigation_session import limited_output

        code, data = limited_output(0, b"x" * 8192, 0)
        self.assertEqual((code, len(data)), (125, 4096))
        self.assertFalse(study.exposure(f"uses.B\t{code}\t{len(data)}", study.Arm.KAST).queried)
        self.assertEqual(limited_output(10, b"ab", 32766), (10, b"ab"))
        self.assertEqual(limited_output(0, b"abc", 32766), (125, b"ab"))
        self.assertEqual(limited_output(0, b"abc", 32768), (125, b""))

    def test_both_commands_share_a_limit_and_submission_remains_available(self):
        import subprocess
        import tempfile
        from pathlib import Path

        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "http4k").mkdir()
            session = root / "runs" / "budget1-sol-source"
            (session / "home").mkdir(parents=True)
            look = session / "look"
            look.symlink_to(Path(__file__).resolve().with_name("agent_navigation_session.py"))
            events = session / "events"
            events.write_text("source\t0\t4096\n" * 7 + "source\t0\t4094\n")
            clipped = subprocess.run([look, "printf abc"], capture_output=True)
            self.assertEqual((clipped.returncode, clipped.stdout), (125, b"ab"))
            self.assertIn(b"0 bytes remaining", clipped.stderr)
            exhausted = subprocess.run([look, "printf def"], capture_output=True)
            self.assertEqual((exhausted.returncode, exhausted.stdout), (125, b""))
            self.assertEqual(study.exposure(events.read_text(), study.Arm.SOURCE).bytes, 32768)
            self.assertEqual(subprocess.run([look, "submit"], input=b"A -\nB ?\n", capture_output=True).returncode, 0)

    def test_replay_rejects_over_limit_events_only_in_the_constrained_pass(self):
        packet = study.Packet("budget1", ("first",))
        version = "a" * 40 + " 0.0.9 " + study.nav.REVISION
        header = "budget1\tgpt-6.2-sol\tlow\t"
        both = header + f"source\t{version}\t%s\tA -\n" + header + f"kast\t{version}\tuses.A:0:22\tA -"
        for events in ("source:0:4097", " ".join(["source:0:4096"] * 9)):
            with self.subTest(events=events), self.assertRaises(ValueError):
                study.pairs((packet,), both % events, (study.Runner.SOL,))
        passable = study.pairs((packet,), both % "source:125:4096", (study.Runner.SOL,))
        self.assertEqual(passable[0].source.exposure.clipped, 1)
        self.assertEqual(study.exposure("source\t0\t4097", study.Arm.SOURCE).bytes, 4097)


class RecordedNavigationTest(unittest.TestCase):
    def test_saved_crossings_reproduce_the_strict_results_including_nonstandard_submissions(self):
        cases = oracle.load_frozen(study.ORACLE).probes
        truth = {p.id: study.expected(p) for p in cases if isinstance(p, oracle.Compiled)}
        counts = {
            "smoke": [(1, 1)],
            "orient": [(4, 4), (3, 4)],
            "stress": [(4, 4), (3, 4)],
            "check": [(24, 24), (17, 23)],
            "guided": [(24, 24), (22, 22)],
            "family": [(12, 12), (8, 12)],
            "budget": [(11, 12), (8, 10)],
        }
        for stage, expected in counts.items():
            with self.subTest(stage=stage):
                runners = (study.Runner.SOL,) if stage == "smoke" else (study.Runner.SOL, study.Runner.LUNA)
                records = (study.DATA / f"{stage}.tsv").read_text()
                pairs = study.pairs(study.stage_packets(stage), records, runners)
                summaries = [study.summarize([pair for pair in pairs if pair.runner == r], truth) for r in runners]
                self.assertEqual([(s.source.exact, s.kast.exact) for s in summaries], expected)
