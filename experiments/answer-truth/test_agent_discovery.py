"""Controls for the three-condition comparison with no supplied uses example."""

import unittest
from pathlib import Path

import agent_discovery as trial
import agent_navigation as study
import agent_refactor as edits
import agent_replication as replica


class DiscoveryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.packet = study.Packet("discover01", ("Foo.kt:1:foo", "Bar.kt:2:bar"))

    def test_two_tool_menus_are_indistinguishable_until_an_inspection(self):
        source, installed, local = (trial.prompt(self.packet, condition) for condition in trial.Condition)
        self.assertEqual(installed, local)
        self.assertNotIn("kast uses", installed)
        self.assertNotIn("look skill", source)
        self.assertIn("look skill", installed)
        self.assertEqual(source.splitlines()[-2:], local.splitlines()[-2:])

    def test_the_six_permutations_and_their_reversals_never_reuse_a_participant(self):
        orders = set()
        for i in range(1, 7):
            assignments = trial.order(i)
            self.assertEqual(len(set(assignments)), 6)
            sol = tuple(c for r, c in assignments if r == study.Runner.SOL)
            luna = tuple(c for r, c in assignments if r == study.Runner.LUNA)
            self.assertEqual(set(sol), set(trial.Condition))
            self.assertEqual(sol[::-1], luna)
            orders.add(sol)
        self.assertEqual(len(orders), 6)

    def test_holm_accounts_for_comparisons_with_ties(self):
        self.assertEqual(trial.adjusted([0.04, 1, 0.01, 0.03]), [0.09, 1, 0.04, 0.09])
        self.assertEqual(trial.adjusted([1, 1, 1, 1]), [1, 1, 1, 1])
        with self.assertRaises(ValueError):
            trial.adjusted([0.2, 0.2])

    def test_every_new_callable_reference_target_is_present_and_no_previous_target_reappears(self):
        assignments = study.plan(trial.PLAN)
        calls, review, _ = replica.frozen()
        reserved = set(review) | {t for p in edits.frozen() for t in p.targets}
        refs = replica.parse_inventory(edits.REFERENCES.read_text())
        self.assertEqual(len(assignments), 13)
        first, second = [], []
        for i, packet in enumerate(assignments):
            local, broad = packet.targets[::(-1 if i % 2 else 1)]
            first.append(local)
            second.append(broad)
            self.assertNotIn(broad, refs)
            self.assertTrue(4 <= len(calls[broad]) <= 24)
            self.assertGreaterEqual(len({Path(s.split(":")[0]) for s in calls[broad]}), 3)
            self.assertTrue((calls[local] | refs[local]).isdisjoint(calls[broad]))
        self.assertEqual(set(first), set(refs) - reserved)
        self.assertEqual(len({t.rsplit(":", 1)[1] for t in second}), 13)
        self.assertFalse(reserved.intersection(first + second))

    def test_source_cannot_read_the_skill_and_the_two_recipes_use_distinct_files(self):
        base = Path("/views")
        for command in ("skill", "recipes", "kast --help", "kast uses --name target"):
            with self.subTest(command=command), self.assertRaises(ValueError):
                trial.request(base, trial.Condition.SOURCE, command)
        for arm in (trial.Condition.LOCAL, trial.Condition.INSTALLED):
            path = base / arm
            self.assertEqual(trial.request(base, arm, "skill").argv[-1], str(path / "SKILL.md"))
            self.assertEqual(trial.request(base, arm, "kast --help").argv[-1], str(path / "help.txt"))
            self.assertEqual(trial.request(base, arm, "kast uses --name f").argv,
                             ("sh", str(path / "scripts/kast-recipe"), "uses", "--name", "f"))
            self.assertEqual(trial.request(base, arm, "kast find f"), study.inspection("kast find f", study.Arm.KAST))
            self.assertEqual(trial.request(base, arm, "rg foo"), study.inspection("rg foo", study.Arm.SOURCE))

    def test_skill_read_counts_as_output_without_counting_as_a_query(self):
        receipt = study.exposure("skill\t0\t89\t25\nrecipes\t0\t123\t44", study.Arm.KAST, tokenized=True)
        self.assertEqual((receipt.commands, receipt.output_tokens, receipt.attempts), (2, 69, 0))
        with self.assertRaises(ValueError):
            study.exposure("skill\t0\t89\t25", study.Arm.SOURCE, tokenized=True)

    def test_graded_record_binds_the_prompt_answer_and_rejected_edit_to_the_assignment(self):
        import agent_discovery_report as report
        from agent_refactor_check import Result
        from agent_replication import REVISION
        packet = study.plan(trial.PLAN)[0]
        sol = study.Runner.SOL
        arm = trial.Condition.LOCAL
        version = f"{REVISION} 0.0.5696 {REVISION}"
        text = "A Some.kt:1,2\nB -\n"
        events = "skill:0:10:3 uses:0:30:5"
        raw = report.row(packet, sol, arm, version, events, text, "unapplied", Result.UNAPPLIED, 400, 16)
        item = report.parse(packet, sol, arm, raw)
        self.assertEqual(item.text, text)
        self.assertEqual(item.receipt.output_tokens, 8)
        self.assertTrue(item.opened("skill"))
        self.assertEqual(item.receipt.successes, 1)
        for other in (raw.replace("unapplied", "invalid"), raw.replace("0.0.5696", "bad"),
                      raw.replace("Some.kt", "Other.kt"), raw.replace("local", "installed")):
            with self.subTest(other=other), self.assertRaises(ValueError):
                report.parse(packet, sol, arm, other)
        with self.assertRaises(ValueError):
            report.parse(packet, sol, trial.Condition.SOURCE, raw)
