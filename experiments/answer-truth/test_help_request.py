"""Test the effect of asking an agent to read help with the same queries available."""

import json
import unittest
from dataclasses import asdict, replace
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_repairs as study
from agent_navigation import Runner
from test_agent_repairs import attempt


def main_rows(*missed):
    return [replace(attempt(task, r, runner, policy, 100, passed=not (
                r == 2 and runner == Runner.SOL and policy == "source" and task in missed)), id=key)
            for key, (task, r, runner, policy) in study.assignments(study.TASKS).items()]


def save(path, rows):
    columns = "\t".join(asdict(rows[0]))
    lines = ["\t".join(map(str, asdict(row).values())) for row in rows]
    path.write_text("\n".join([columns, *lines]) + "\n")


class HelpRequest(unittest.TestCase):
    def test_selection_uses_original_order_even_when_receipts_arrive_in_reverse(self):
        rows = main_rows("aliases", "mapped", "trim", "copies")
        rows = [replace(row, grade="TEST_FAILED") if row.task == "comments" and (
            row.policy != "source" or row.model == Runner.LUNA.value[0]) else row for row in rows]
        slots = study.help_assignments(rows[::-1])
        original = study.assignments(study.TASKS)
        self.assertEqual({s[0] for s in slots.values()}, {"trim", "copies"})
        self.assertEqual(len(slots), 36)
        for key, slot in slots.items():
            self.assertTrue(key.startswith("g"))
            task, r, model, policy = original["r" + key[1:]]
            self.assertEqual(slot, (task, r, model, "no_help_prompt" if policy == "optional" else policy))
        self.assertEqual(len(study.help_assignments(main_rows("aliases"))), 18)
        self.assertEqual(study.help_assignments(main_rows("mapped")), {})
        with self.assertRaises(ValueError):
            study.help_assignments(rows[:-1])

    def test_deletes_only_one_sentence_with_its_leading_space(self):
        cue = " Run work kast --help for options."
        original = "Try a query." + cue + " Check the results.\n"
        self.assertEqual(study.without_help_request(original), "Try a query. Check the results.\n")
        for bad in (original + cue, "Use --help.", cue.strip()):
            with self.assertRaises(ValueError):
                study.without_help_request(bad)

    def test_loading_enforces_build_check_rotation_and_the_exact_instructions(self):
        main = main_rows("aliases")
        slots = study.help_assignments(main)
        rows = [replace(attempt(*slot, 120), id=key, public="COMPILED") for key, slot in slots.items()]
        control = study.Task("aliases", "KotlinPoet", study.BASES["KotlinPoet"], "1" * 40, "TEST_FAILED", 1,
                             10, 1, "b" * 64, "c" * 64, "a" * 64, "a" * 64, "a" * 64)
        with TemporaryDirectory() as folder:
            root = Path(folder)
            self.assertEqual(study.help_experiment(main_rows(), root), [])
            save(root / "repair-tasks.tsv", [control])
            table = root / "repair-help.tsv"
            save(table, rows)
            guidance = {"directed": "Query. Run work kast --help for options. Check.",
                        "no_help_prompt": "Query. Check."}
            prompt = root / "repair-prompts.json"
            prompt.write_text(json.dumps({"guidance": guidance}))
            self.assertEqual(study.help_experiment(main, root), rows)
            with self.assertRaises(ValueError):
                study.help_experiment(main_rows(), root)
            for changed in (rows[1:], [replace(a, version="1.2.3") for a in rows],
                            [replace(rows[0], public="PASS"), *rows[1:]],
                            [replace(rows[0], task="copies"), *rows[1:]]):
                save(table, changed)
                with self.assertRaises(ValueError):
                    study.help_experiment(main, root)
            save(table, rows)
            guidance["no_help_prompt"] += " New advice."
            prompt.write_text(json.dumps({"guidance": guidance}))
            with self.assertRaises(ValueError):
                study.help_experiment(main, root)

    def test_comparison_charges_failed_attempts_and_agents_can_still_call_help(self):
        rows = [attempt("aliases", r, Runner.LUNA, policy, tokens, r > 1 or policy != "directed")
                for r in study.ROUNDS for policy, tokens in
                [("source", 150), ("directed", 200), ("no_help_prompt", 100)]]
        result = study.compare(rows, Runner.LUNA, "no_help_prompt", "directed")
        self.assertAlmostEqual(result.ratio, 0.5)
        self.assertEqual(result.tokens_per_verified, (300, 100))
        self.assertEqual(study.compare(rows, Runner.LUNA, "no_help_prompt").pairs, 3)
        observed = [replace(rows[2], id="g1", queries="help=0,help=0"),
                    replace(rows[5], id="g2", queries="find=10"), replace(rows[8], id="g3")]
        commands = [study.Command("g1", "aliases", op, "help", 0, "help", 1, "-", 2, 16, 0) for op in (2, 3)]
        commands.append(study.Command("g2", "aliases", 2, "find", 10, "partial", 1, "-", 2, 10, 0))
        commands.append(replace(commands[0], id="another"))
        self.assertEqual(study.uptake(observed, commands), study.Uptake(1, 1, 32))
