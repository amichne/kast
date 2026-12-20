"""Check the two-runner handoff before distributing any tasks."""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_batch as batch
import agent_navigation as study
import agent_selection as selection
from agent_navigation import Arm


class AgentBatchTest(unittest.TestCase):
    def test_alternate_arm_order_between_runners_and_changes(self):
        first = batch.assignments("select01")
        self.assertEqual([s.name for s in first], [
            "select01-sol-source", "select01-sol-kast", "select01-luna-kast", "select01-luna-source",
        ])
        self.assertEqual([s.name for s in batch.assignments("select02")], [
            "select02-sol-kast", "select02-sol-source", "select02-luna-source", "select02-luna-kast",
        ])
        for s in first:
            self.assertEqual(s.task, selection.prompt(study.plan(selection.TARGETS)[0], s.arm))
            self.assertEqual("kast uses" in s.task, s.arm == Arm.KAST)

    def test_other_stages_keep_their_own_instructions(self):
        for packet, phrase in [("check1", "Find all"), ("budget1", "32768"), ("clear02", "indented"),
                               ("review01", "Review two"), ("mapping", "mapBoth")]:
            with self.subTest(packet=packet):
                tasks = batch.assignments(packet)
                self.assertEqual(len(tasks), 4)
                self.assertTrue(all(phrase in t.task for t in tasks))
        self.assertEqual(len(batch.assignments("smoke")), 2)
        for packet in ("select21", "check0", "../new", "review99"):
            with self.assertRaises(ValueError):
                batch.assignments(packet)

    def test_refuse_unverified_stale_or_different_running_product(self):
        rev = selection.REVISION
        version = "0.0.5696"
        def checked(state="VERIFIED", source=rev, loaded=version):
            status = {"product": {"state": state, "value": {"sourceRevision": source, "version": version}},
                      "loadedVersion": {"state": "VERIFIED", "value": loaded}}
            return batch.installed(rev, version, status)
        self.assertEqual(checked(), f"{rev} {version}")
        for args in [dict(state="UNAVAILABLE"), dict(source="0" * 40), dict(loaded="0.0.0")]:
            with self.assertRaises(ValueError):
                checked(**args)

    def test_existing_session_prevents_any_creation_and_preserves_submission(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            sessions = batch.assignments("select01")
            existing = root / "runs" / sessions[-1].name
            existing.mkdir(parents=True)
            (existing / "answer").write_text("A -\n")
            with self.assertRaises(FileExistsError):
                batch.prepare(root, sessions, f"{selection.REVISION} 0.0.5696 {selection.REVISION}")
            self.assertEqual(list((root / "runs").iterdir()), [existing])
            self.assertEqual((existing / "answer").read_text(), "A -\n")

    def test_prepare_produces_replayable_inputs_without_answers(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            sessions = batch.assignments("select02")
            version = f"{selection.REVISION} 0.0.5696 {selection.REVISION}"
            batch.prepare(root, sessions, version)
            for task in sessions:
                session = root / "runs" / task.name
                self.assertEqual((session / "task").read_text(), task.task)
                self.assertEqual((session / "version").read_text().strip(), version)
                self.assertEqual((session / "look").resolve().name, "agent_navigation_session.py")
                self.assertFalse((session / "answer").exists())
                self.assertTrue((session / "home").is_dir())
