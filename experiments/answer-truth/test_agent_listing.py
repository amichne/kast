"""The listing changes only its description. Match actual declaration coordinates in receipts."""

import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import agent_discovery as trial
import agent_discovery_report as report
import agent_navigation as study
import agent_navigation_session as session
from agent_discovery import Listing


class ListingTest(unittest.TestCase):
    def setUp(self):
        self.packet = study.Packet("discover01", ("some/Thing.kt:42:add", "other/Data.kt:18:add"))

    def test_same_task_and_both_runner_orders(self):
        before = trial.prompt(self.packet, Listing.PREVIOUS)
        after = trial.prompt(self.packet, Listing.REVISED)
        self.assertEqual(before, trial.prompt(self.packet, trial.Condition.LOCAL))
        self.assertEqual(before.replace(trial.DESCRIPTION, trial.REVISED), after)
        self.assertIn("kast uses --name NAME --file PATH --line LINE", after)
        for i in range(1, 14):
            jobs = trial.order(i, listing=True)
            expected = tuple(Listing) if i % 2 else tuple(reversed(Listing))
            sol = [(study.Runner.SOL, c) for c in expected]
            luna = [(study.Runner.LUNA, c) for c in reversed(expected)]
            self.assertEqual(jobs, sol + luna)

    def test_direct_target_does_not_depend_on_flag_order(self):
        for use, label in [
            ("--line 42 --name add --file some/Thing.kt --relation-in some", "uses.A"),
            ("--name=add --json --file=./other/Data.kt --line=18", "uses.B"),
            ("--line 42 --name add --file some/Thing.kt --dispatch", "uses"),
            ("--line 42 --name add --file other/Data.kt", "uses"),
            ("--line 42 --name add --name add --file some/Thing.kt", "uses"),
            ("--ref abc --file other/Data.kt --line 18", "uses"),
            ("--name add --file other/Data.kt", "uses"),
            ("--help", "help"),
        ]:
            with self.subTest(use=use):
                request = trial.request(Path("views"), Listing.REVISED, "kast uses " + use)
                self.assertEqual(trial.command_label(self.packet, request), label)

    def test_first_command_excludes_documentation_and_keeps_failed_queries(self):
        for events, expected in [
            ("source:0:13:4 skill:0:22:5 help:0:8:1 uses.A:0:8:4", True),
            ("uses.B:0:8:2 uses.A:0:8:3", True),
            ("source:0:19:7", False),
            ("uses.A:2:5:2 uses.A:0:8:2", False),
            ("find:0:12:3 uses.B:0:12:3", False),
            ("uses:0:8:3", False),
        ]:
            self.assertEqual(report.direct_first(events), expected)

    def test_only_the_listing_follow_up_labels_targets(self):
        p = study.plan(trial.PLAN)[0]
        path, line, name = p.targets[1].rsplit(":", 2)
        cmd = f"kast uses --name {name} --file {path} --line {line}"
        for arm in [trial.Condition.LOCAL, trial.Condition.INSTALLED, *Listing]:
            request = trial.session_request(Path("views"), p.name, arm.value, cmd)
            self.assertEqual(request.kind, "uses.B" if isinstance(arm, Listing) else "uses")
            self.assertIn(f"views/{arm}/scripts/kast-recipe", request.argv)

    def test_receipts_use_query_start_order_even_for_parallel_inspections(self):
        with TemporaryDirectory() as scratch, patch.object(session.fcntl, "flock") as lock:
            folder = Path(scratch) / "runs/discover01-sol-revised"
            folder.mkdir(parents=True)

            def observe(*args):
                lock.assert_called_once()
                self.assertEqual(lock.call_args.args[1], session.fcntl.LOCK_EX)
                return session.subprocess.CompletedProcess([], 0, b"")

            with patch.object(session, "run_inspection", side_effect=observe), \
                    patch.object(session.navigation_report, "o200k", return_value=[0]):
                self.assertEqual(session.main(folder, "kast find add"), 0)
                self.assertEqual((folder / "events").read_text(), "find\t0\t0\t0\n")

    def test_all_recorded_assignments_bind_the_menu_and_same_patch_to_the_same_grade(self):
        tasks = study.plan(trial.PLAN)
        groups = [report.read(tasks, report.RECORDS), report.read(tasks, report.LISTINGS, listing=True)]
        self.assertEqual([len(g) for g in groups], [78, 52])
        grades = {}
        for item in groups[0] + groups[1]:
            self.assertEqual(grades.setdefault(item.build.digest, item.build.result), item.build.result)
            self.assertLessEqual(item.receipt.successes, item.receipt.attempts)
            if isinstance(item.condition, Listing):
                if report.direct_first(item.events):
                    self.assertTrue(item.receipt.queried)
            else:
                self.assertFalse(item.receipt.queried)
        self.assertEqual(len({x.version for group in groups for x in group}), 1)
        self.assertEqual(len({(r.runner, r.packet.name, r.condition) for group in groups for r in group}), 130)

    def test_frozen_listing_assets_match_the_local_menu_except_for_the_revised_skill(self):
        original = dict(line.split("\t") for line in report.run.ASSETS.read_text().splitlines())
        menus = dict(line.split("\t") for line in report.run.LISTINGS.read_text().splitlines())
        for name in [*report.run.FILES, "help.txt"]:
            self.assertEqual(original["local/" + name], menus["previous/" + name])
            self.assertEqual(menus["previous/" + name] != menus["revised/" + name], name == "SKILL.md")
