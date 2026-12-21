"""Reconstruct exactly the recorded patch, including omissions, without writing to the workspace."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import agent_migrations as edits
from agent_navigation import Arm


class ReplayTest(unittest.TestCase):
    def test_a_malformed_build_or_inconsistent_test_result_invalidates_the_record(self):
        baseline = (edits.DATA / "runs.tsv").read_text()
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "changes.tsv").write_bytes((edits.DATA / "changes.tsv").read_bytes())
            cases = [
                baseline.replace(edits.study.nav.REVISION, "1" * 40),
                baseline.replace("\tpass\t46\t", "\tpass\t0\t", 1),
                baseline.replace("\tpass\t66\t", "\tunknown\t66\t", 1),
                baseline.replace("\tcompile-error\t0\t", "\tcompile-error\t66\t"),
                baseline.replace("\tstandard\t", "\tinvalid\t", 1),
                baseline.replace("\tstandard\t-\t9\t", "\tstandard\twrong.kt:7\t8\t", 1),
            ]
            with patch.object(edits, "DATA", root):
                for index, rows in enumerate(cases):
                    (root / "runs.tsv").write_text(rows)
                    with self.subTest(index=index), self.assertRaises(ValueError):
                        edits.sessions()

    def test_patch_keeps_the_omission_and_does_not_change_the_checkout(self):
        path = "core/core/src/main/kotlin/demo/App.kt"
        first = edits.Change(f"{path}:1", 5, "map", "mapBoth")
        last = edits.Change(f"{path}:2", 3, "map", "mapBoth")
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source = root / path
            source.parent.mkdir(parents=True)
            original = "fun map() = 1\nx.map()\n"
            source.write_text(original)
            diff = edits.patch(root, [first, last], last.site).decode()
            self.assertIn("+fun mapBoth() = 1", diff)
            self.assertNotIn("+x.mapBoth()", diff)
            self.assertEqual(source.read_text(), original)
            with self.assertRaises(ValueError):
                edits.patch(root, [first], last.site)
            with self.assertRaises(ValueError):
                edits.patch(root, [first, first], "-")
            with self.assertRaises(ValueError):
                edits.patch(root, [edits.Change(first.site, 2, "wrong", "after")], "-")

    def test_absolute_or_parent_paths_and_invalid_coordinates_fail(self):
        for name, col in [("/tmp/F.kt:1", 1), ("core/../F.kt:1", 1), ("core/F.kt:0", 1), ("core/F.kt:2", 0)]:
            with self.subTest(name=name), self.assertRaises(ValueError):
                edits.Change(name, col, "map", "mapBoth")

    def test_all_tasks_have_a_pair_on_each_runner_and_one_genuine_missing_line(self):
        records = edits.sessions()
        self.assertEqual(len(records), 12)
        failures = [s for s, row in records.items() if row["outcome"] != "pass"]
        self.assertEqual(failures, ["mapping-luna-source"])
        self.assertTrue(records[failures[0]]["omitted"].endswith("/ViewModel.kt:21"))
        for task in edits.TASKS:
            first = edits.prompt(task, Arm.SOURCE)
            second = edits.prompt(task, Arm.KAST)
            self.assertNotIn("kast", first.lower())
            self.assertTrue(second.startswith(first))
            self.assertIn("kast uses --name NAME", second)
            self.assertNotIn("SCOPE", second)
