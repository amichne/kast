"""Controls for reviewing a caller change list against a separate compiler answer."""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import agent_navigation as study
import agent_navigation_session as session
import agent_review as review


class ReviewTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        probes = study.oracle.load_frozen(study.ORACLE).probes
        cls.targets = {p.id: study.expected(p) for p in probes if isinstance(p, study.oracle.Compiled)}
        cls.proposals = review.propose(cls.targets)
        cls.packets = review.packets(cls.proposals)

    def test_all_names_are_new_and_every_substitution_is_a_real_other_call(self):
        earlier = {t.rsplit(":", 1)[1] for p in (*study.plan(), *study.stage_packets("family")) for t in p.targets}
        seen = set()
        changed = 0
        for key, proposal in self.proposals.items():
            name = key.rsplit(":", 1)[1]
            self.assertNotIn(name, earlier | seen)
            seen.add(name)
            correct = self.targets[key]
            self.assertGreaterEqual(len(correct), 2)
            self.assertLessEqual(len(correct), 24)
            self.assertEqual(len(proposal), len(correct))
            if proposal != correct:
                changed += 1
                self.assertEqual(len(proposal ^ correct), 2)
                other = frozenset().union(*(v for k, v in self.targets.items() if k.endswith(":" + name) and k != key))
                self.assertTrue((proposal - correct).issubset(other))
        self.assertEqual((len(seen), changed, len(self.packets)), (34, 17, 17))

    def test_order_is_independent_of_file_and_hash_table_iteration(self):
        again = review.propose(dict(reversed(list(self.targets.items()))))
        self.assertEqual(list(again.items()), list(self.proposals.items()))
        self.assertEqual(self.packets, study.plan(study.DATA / "review-packets.tsv"))

    def test_only_the_kast_arm_gets_the_optional_skill_and_both_see_the_same_proposals(self):
        for packet in self.packets:
            left = review.prompt(packet, self.proposals, study.Arm.SOURCE)
            right = review.prompt(packet, self.proposals, study.Arm.KAST)
            self.assertNotIn("kast", left.lower())
            self.assertIn("kast uses --name NAME", right)
            self.assertIn("optional", right)
            self.assertEqual(left.split("\nProposals\n")[1], right.split("\nProposals\n")[1])
            for key in packet.targets:
                for site in self.proposals[key]:
                    self.assertIn(site, left)

    def test_clarified_pass_changes_the_header_but_keeps_every_proposed_site_in_order(self):
        repeated = review.packets(self.proposals, clarified=True)
        for base, repeat in zip(self.packets, repeated, strict=True):
            self.assertEqual(base.targets, repeat.targets)
            self.assertEqual(repeat.name, base.name.replace("review", "clear"))
            for arm in study.Arm:
                text = review.prompt(repeat, self.proposals, arm)
                self.assertIn("Only indented lines", text)
                self.assertEqual(text.count("Proposed callers"), 2)
                self.assertEqual([s.strip() for s in text.splitlines() if s.startswith("    ")],
                                 [s for t in base.targets for s in sorted(self.proposals[t])])
                if arm == study.Arm.SOURCE:
                    self.assertNotIn("kast", text.lower())

    def test_header_sensitivity_preserves_the_strict_loss_for_any_other_error(self):
        site = "core/core/src/main/kotlin/F.kt:7"
        target = site + ":value"
        answer = frozenset({site})
        self.assertTrue(review.header_only(answer, target, frozenset()))
        self.assertFalse(review.header_only(answer, target, answer))
        self.assertFalse(review.header_only(answer | {"wrong"}, target, frozenset()))
        self.assertFalse(review.header_only(study.Unanswered.UNKNOWN, target, frozenset()))

    def test_review_grades_the_two_corrections_and_rejects_a_spurious_finding(self):
        truth = review.corrections(self.targets, self.proposals)
        for target, proposal in self.proposals.items():
            wanted = self.targets[target] ^ proposal
            self.assertEqual(truth[target], wanted)
            self.assertTrue(study.grade(wanted, truth[target]).raw_exact)
            self.assertFalse(study.grade(proposal, truth[target]).raw_exact)
            self.assertFalse(study.grade(study.Unanswered.UNKNOWN, truth[target]).raw_exact)

    def test_signed_paths_are_not_strict_answers_even_when_both_locations_are_correct(self):
        removed = "core/core/src/main/kotlin/F.kt:7"
        added = "core/core/src/test/kotlin/G.kt:8"
        response = study.parse_answers(f"A -{removed} +{added}", ("A",))["A"]
        result = study.grade(response, frozenset((removed, added)))
        self.assertFalse(result.raw_exact)
        self.assertTrue(result.exact)
        self.assertTrue(response.signed)
        self.assertFalse(response.grouped)
        with self.assertRaises(ValueError):
            study.parse_answers(f"A --{removed}", ("A",))

    def test_measured_runs_require_one_output_token_count_per_command(self):
        good = "source\t0\t8\t2\nuses.A\t0\t15\t5\n"
        receipt = study.exposure(good, study.Arm.KAST, tokenized=True)
        self.assertEqual((receipt.bytes, receipt.output_tokens), (23, 7))
        for wrong in (good + "source\t0\t17", "source\t0\t15\t-1", "source\t0\t4\t20", "source\t0\t8\t0"):
            with self.subTest(row=wrong), self.assertRaises(ValueError):
                study.exposure(wrong, study.Arm.KAST, tokenized=True)
        with self.assertRaises(ValueError):
            study.exposure(good, study.Arm.KAST)

    def test_two_runner_adjustment_preserves_order_and_requires_both_results(self):
        sol, luna = study.Runner
        self.assertEqual(review.holm({sol: 0.5, luna: 0.01}), {sol: 0.5, luna: 0.02})
        self.assertEqual(review.holm({sol: 0.2, luna: 0.3}), {sol: 0.4, luna: 0.4})
        self.assertEqual(review.holm({sol: 1.0, luna: 1.0}), {sol: 1.0, luna: 1.0})
        for values in [{sol: 0.1}, {sol: 0.1, luna: -0.1}, {sol: 0.1, luna: float("nan")}]:
            with self.subTest(values=values), self.assertRaises(ValueError):
                review.holm(values)

    def test_receipt_uses_the_tokenizer_without_exporting_source_or_commands(self):
        with TemporaryDirectory() as d, patch("navigation_report.o200k", return_value=[1]) as measure:
            root = Path(d)
            (root / "http4k").mkdir()
            work = root / "runs" / "review01-sol-source"
            (work / "home").mkdir(parents=True)
            with patch("sys.stdout") as stdout:
                self.assertEqual(session.main(work, "printf hello"), 0)
                stdout.buffer.write.assert_called_once_with(b"hello")
            measure.assert_called_once_with(["hello"])
            self.assertEqual((work / "events").read_text(), "source\t0\t5\t1\n")

    def test_saved_reviews_use_the_same_plans_and_keep_token_counts_with_the_right_arm(self):
        answers = review.corrections(self.targets, self.proposals)
        for stage, packets_correct, output in [
            ("review", (4, 14), (92925, 34333)),
            ("clear", (11, 16), (82963, 28264)),
        ]:
            with self.subTest(stage=stage):
                plan = review.packets(self.proposals, clarified=stage == "clear")
                records = (study.DATA / f"{stage}.tsv").read_text()
                pairs = study.pairs(plan, records, tuple(study.Runner))
                sol = study.summarize([pair for pair in pairs if pair.runner == study.Runner.SOL], answers)
                self.assertEqual((sol.source.packets_correct, sol.kast.packets_correct), (17, 17))
                group = [pair for pair in pairs if pair.runner == study.Runner.LUNA]
                luna = study.summarize(group, answers)
                self.assertEqual((luna.source.packets_correct, luna.kast.packets_correct), packets_correct)
                self.assertEqual((sum(p.source.exposure.output_tokens for p in group),
                                  sum(p.kast.exposure.output_tokens for p in group)), output)
