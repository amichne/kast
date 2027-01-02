"""Prove that each wrong record or page is refused, and that the committed records and pages agree."""

from __future__ import annotations

import contextlib
import io
import json
import shutil
import tempfile
import unittest
from collections.abc import Callable
from pathlib import Path

import evidence
from decoding import ContractError, as_object
from evidence import EvidenceError, Run

HERE = Path(__file__).resolve().parent
ID = "agent-answers"


class Copy:
    """A disposable copy of the records and of the pages that show them."""

    def __init__(self, directory: Path) -> None:
        self.repository = directory
        self.root = directory / "experiments/evidence"
        shutil.copytree(HERE, self.root, ignore=shutil.ignore_patterns("__pycache__"))
        shutil.copytree(evidence.REPOSITORY / "docs/public", directory / "docs/public")
        shutil.copy(evidence.REPOSITORY / "README.md", directory)
        shutil.copytree(HERE.parent / "answer-truth/cases", directory / "experiments/answer-truth/cases")
        shutil.copytree(HERE.parent / "first-answer/subjects", directory / "experiments/first-answer/subjects")
        shutil.copy(HERE.parent / "first-answer/design.json", directory / "experiments/first-answer")

    def edit(self, path: str, old: str, new: str) -> None:
        target = self.repository / path
        content = target.read_text(encoding="utf-8")
        if old not in content:
            raise AssertionError(f"{path} does not hold {old}")
        target.write_text(content.replace(old, new, 1), encoding="utf-8")

    def faults(self) -> list[str]:
        return evidence.faults(self.repository, self.root)


class EvidenceTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.copy = Copy(Path(directory.name))

    def refused(self, fault: str) -> None:
        self.assertTrue(any(line.startswith(fault) for line in self.copy.faults()), self.copy.faults())

    def test_the_committed_records_and_pages_agree(self) -> None:
        self.assertEqual([], self.copy.faults())

    def test_a_wrong_row_changes_the_claim_and_the_page(self) -> None:
        path = self.copy.root / "uses-accuracy/observations.tsv"
        lines = path.read_text().splitlines()
        row = next(number for number, line in enumerate(lines) if "\tCOMPILED\t" in line)
        lines[row] = lines[row].replace("EXACT_COMPLETE", "WRONG_COMPLETE")
        path.write_text("\n".join(lines) + "\n")
        self.refused("CLAIM_FAILS: complete-lists-are-exact")
        self.refused("PAGE_DIFFERS: docs/public/evidence.mdx")

    def test_a_changed_case_file_makes_the_record_old(self) -> None:
        self.copy.edit("experiments/answer-truth/cases/tool-suites.json", "{", "{ ")
        self.refused("INPUT_CHANGED")

    def test_a_value_that_a_person_typed_is_refused(self) -> None:
        self.copy.edit("docs/public/evidence.mdx", 'data-evidence="agent-answers.trusted.treatment">', 'data-evidence="agent-answers.trusted.treatment">9')
        self.refused("PAGE_DIFFERS")

    def test_a_number_without_a_record_is_refused(self) -> None:
        page = self.copy.repository / "docs/public/evidence.mdx"
        page.write_text(page.read_text() + "\nKast is right 99.9% of the time.\n")
        self.refused("UNMARKED_NUMBER: docs/public/evidence.mdx states 99.9%")

    def test_a_mark_that_the_check_cannot_read_is_refused(self) -> None:
        page = self.copy.repository / "docs/public/evidence.mdx"
        page.write_text(page.read_text() + "\n<b data-evidence='agent-answers.trusted.treatment'>twenty</b>\n")
        self.refused("UNREAD_MARK")

    def test_a_removed_claim_sentence_is_refused(self) -> None:
        self.copy.edit("docs/public/evidence.mdx", "**Time.** The study does not show that Kast saves time", "is short")
        self.refused("CLAIM_NOT_STATED: docs/public/evidence.mdx does not hold the sentence of no-time-saving-shown")

    def test_an_experiment_without_a_claim_is_refused(self) -> None:
        shutil.copytree(self.copy.root / ID, self.copy.root / "another")
        self.refused("UNUSED_EXPERIMENT: no claim rests on another")

    def test_a_second_result_is_refused(self) -> None:
        shutil.copy(self.copy.root / ID / "observations.tsv", self.copy.root / ID / "observations-2.tsv")
        with self.assertRaisesRegex(EvidenceError, "NOT_ONE_RECORD"):
            self.copy.faults()

    def test_a_result_beside_the_harness_is_refused(self) -> None:
        shutil.copy(self.copy.root / ID / "observations.tsv", self.copy.root.parent / "answer-truth/run.tsv")
        self.refused("RESULT_OUTSIDE_EVIDENCE: answer-truth/run.tsv")

    def test_a_study_without_a_claim_is_refused(self) -> None:
        (self.copy.root.parent / "index-shards").mkdir()
        self.refused("NOT_AN_EXPERIMENT: index-shards")

    def test_no_record_is_a_failure(self) -> None:
        for name in ("agent-answers", "first-answer", "lists-accuracy", "uses-accuracy"):
            shutil.rmtree(self.copy.root / name)
        with self.assertRaisesRegex(EvidenceError, "NO_RECORDS"):
            self.copy.faults()

    def test_a_test_needs_a_plan_from_before_the_run(self) -> None:
        self.change(lambda record: record.update(plan="none"))
        with self.assertRaisesRegex(ContractError, "needs a plan"):
            self.copy.faults()

    def test_a_result_without_a_plan_cannot_carry_a_tested_claim(self) -> None:
        def describe(record: dict[str, object]) -> None:
            measures = as_object(record["measures"], ID)
            record["measures"] = {**measures, "trusted": {**as_object(measures["trusted"], ID), "test": "described"}}

        self.change(describe)
        with self.assertRaisesRegex(EvidenceError, "WRONG_SUPPORT"):
            self.copy.faults()

    def test_a_claim_of_no_gain_is_refused_when_the_planned_test_finds_one(self) -> None:
        path = self.copy.root / ID / "observations.tsv"
        header, *rows = path.read_text().splitlines()
        cells = [row.split("\t") for row in rows]
        path.write_text("\n".join([header, *("\t".join([name, "TRUSTED", "MISLEADING", *rest]) for name, _, _, *rest in cells)]) + "\n")
        self.refused("CLAIM_FAILS: no-trust-gain-shown")

    def change(self, edit: Callable[[dict[str, object]], object]) -> None:
        path = self.copy.root / ID / "experiment.json"
        record = json.loads(path.read_text())
        edit(record)
        path.write_text(json.dumps(record))

    def test_accept_replaces_the_record_and_refuses_an_older_run(self) -> None:
        rows = self.copy.root / ID / "observations.tsv"
        new = self.copy.repository / "new.tsv"
        header, first, *rest = rows.read_text().splitlines()
        cells = first.split("\t")
        verdict = header.split("\t").index("kast_verdict")
        cells[verdict] = "CAUTIOUS" if cells[verdict] == "TRUSTED" else "TRUSTED"
        new.write_text("\n".join([header, "\t".join(cells), *rest]) + "\n")
        run = Run("2027-01-05", "0.0.9999", "a" * 40, "b" * 40)
        printed = io.StringIO()
        with contextlib.redirect_stdout(printed):
            evidence.accept(self.copy.root, ID, new, run, "c" * 40, self.copy.repository)
        self.assertRegex(printed.getvalue(), r"(?m)^agent-answers\.trusted\.treatment: \d+ -> \d+$")
        self.assertEqual(new.read_text(), rows.read_text())
        self.refused("PAGE_DIFFERS")
        with self.assertRaisesRegex(EvidenceError, "OLDER_RUN"):
            evidence.accept(self.copy.root, ID, new, Run("2026-01-01", "0", "a" * 40, "b" * 40), "c" * 40, self.copy.repository)

    def test_a_refused_record_leaves_the_kept_one(self) -> None:
        kept = (self.copy.root / ID / "observations.tsv").read_text()
        bad = self.copy.repository / "bad.tsv"
        bad.write_text("id\tkast_verdict\nx\tTRUSTED\n")
        with self.assertRaises(ContractError):
            evidence.accept(self.copy.root, ID, bad, Run("2027-01-05", "1", "a" * 40, "b" * 40), "c" * 40, self.copy.repository)
        self.assertEqual(kept, (self.copy.root / ID / "observations.tsv").read_text())

    def test_a_record_that_cannot_be_computed_leaves_the_kept_one(self) -> None:
        directory = self.copy.root / ID
        kept = {path.name: path.read_text() for path in directory.iterdir()}
        header, first, *rest = kept["observations.tsv"].splitlines()
        cells = first.split("\t")
        cells[header.split("\t").index("source_usd")] = "0"
        bad = self.copy.repository / "bad.tsv"
        bad.write_text("\n".join([header, "\t".join(cells), *rest]) + "\n")
        with self.assertRaisesRegex(EvidenceError, "NOT_A_RATIO"):
            evidence.accept(self.copy.root, ID, bad, Run("2027-01-05", "1", "a" * 40, "b" * 40), "c" * 40, self.copy.repository)
        self.assertEqual(kept, {path.name: path.read_text() for path in directory.iterdir()})

    def test_a_run_with_only_complete_lists_is_accepted(self) -> None:
        rows = self.copy.root / "lists-accuracy/observations.tsv"
        new = self.copy.repository / "new.tsv"
        new.write_text(rows.read_text().replace("NOT_COMPLETE", "EXACT"))
        with contextlib.redirect_stdout(io.StringIO()) as printed:
            evidence.accept(self.copy.root, "lists-accuracy", new, Run("2027-01-05", "1", "a" * 40, "b" * 40), "none", self.copy.repository)
        self.assertIn("lists-accuracy.not-complete.hits: 689 -> 0", printed.getvalue())

    def uses_with(self, *grades: str) -> dict[str, evidence.Result]:
        """The uses record with these grades in its first compiled rows, and NOT_COMPLETE in each other one."""
        path = self.copy.root / "uses-accuracy/observations.tsv"
        text = path.read_text()
        for grade in grades:
            text = text.replace("EXACT_COMPLETE\tEXACT_COMPLETE", f"{grade}_\t{grade}_", 1)
        text = text.replace("EXACT_COMPLETE\tEXACT_COMPLETE", "NOT_COMPLETE\tNOT_COMPLETE")
        for grade in grades:
            text = text.replace(f"{grade}_\t{grade}_", f"{grade}\t{grade}")
        path.write_text(text)
        return evidence.compute(evidence.read_experiment(path.parent))

    def test_an_incomplete_answer_is_outside_the_rate_of_wrong_lists(self) -> None:
        found = self.uses_with("EXACT_COMPLETE", "WRONG_COMPLETE", "NO_ANSWER")
        for wrong, unfinished in (("wrong", "not-complete"), ("wrong-module", "not-complete-module")):
            rate, rest = found[wrong], found[unfinished]
            assert isinstance(rate, evidence.ShareResult) and isinstance(rest, evidence.ShareResult)
            self.assertEqual((1, 2), (rate.hits, rate.units))
            self.assertEqual((671, 673), (rest.hits, rest.units))

    def test_a_run_without_a_complete_list_has_no_rate(self) -> None:
        with self.assertRaisesRegex(EvidenceError, "EMPTY_SAMPLE: no row of uses-accuracy is in the sample of wrong"):
            self.uses_with("NO_ANSWER")

    def trials(self, edit: Callable[[list[str]], list[str]]) -> None:
        """Change the cells of each KotlinPoet trial. They are id, subject, revision, arm, machine and the two times."""
        path = self.copy.root / "first-answer/observations.tsv"
        rows = [line.split("\t") for line in path.read_text().splitlines()]
        path.write_text("".join("\t".join(edit(row) if row[1] == "kotlinpoet" else row) + "\n" for row in rows))

    def test_a_restore_that_is_slower_in_one_revision_refuses_the_claim(self) -> None:
        self.trials(lambda row: [*row[:5], "900", "900"] if row[2:4] == ["edit", "restored"] else row)
        self.refused("CLAIM_FAILS: restored-start-is-faster: first-answer.kotlinpoet does not show PLANNED_FASTER")

    def test_trials_on_other_machines_are_not_compared(self) -> None:
        self.trials(lambda row: [*row[:4], row[3], *row[5:]])
        with self.assertRaisesRegex(EvidenceError, "TOO_FEW_PAIRS"):
            self.copy.faults()

    def test_a_lost_trial_refuses_the_record(self) -> None:
        path = self.copy.root / "first-answer/observations.tsv"
        path.write_text("".join(line for line in path.read_text().splitlines(keepends=True) if "kotlinpoet-edit-cold-6" not in line))
        with self.assertRaisesRegex(EvidenceError, "UNEQUAL_TRIALS"):
            self.copy.faults()

    def test_planned_times_need_a_plan_and_a_limit(self) -> None:
        path = self.copy.root / "first-answer/experiment.json"
        kept = path.read_text()
        plan = f'"plan": "{json.loads(kept)["plan"]}"'
        for old, new, fault in (('"1/160"', '"1/2"', "N of 20 or more"), (plan, '"plan": "none"', "need a plan")):
            with self.subTest(new):
                self.assertIn(old, kept)
                path.write_text(kept.replace(old, new))
                with self.assertRaisesRegex(ContractError, fault):
                    self.copy.faults()


if __name__ == "__main__":
    unittest.main()
