"""Keep the recipe check matched on evidence, with frozen guidance and independent shells."""

import hashlib
import shutil
import tempfile
import unittest
from pathlib import Path

import ci_routes as routes
import recipe_check as check
from name_frequency import Arm
from test_route_report import receipt


class RecipeCheckTest(unittest.TestCase):
    def test_only_the_new_section_is_shared_on_the_four_unscreened_http4k_sets(self):
        self.assertEqual(["routes-06", "routes-02"], list(check.REGRESSION))
        self.assertEqual(sorted(routes.core_catalog().keys() - set(routes.core_screen())), list(check.TRANSFER))
        text = check.recipe().decode()
        self.assertTrue(text.startswith("## Trace a test to a change"))
        self.assertIn("value_parameters", text)
        self.assertIn("invoke", text)
        self.assertNotIn("## Follow value flow", text)
        self.assertNotIn("routes-", text)

    def test_a_mismatch_cannot_be_graded_as_a_recipe_comparison(self):
        case = routes.lookup("routes-06")
        control = {**receipt(case, Arm.KAST), "condition": "control", "reports_sha256": "a" * 64,
                   "notes_sha256": hashlib.sha256(b"").hexdigest()}
        guided = {**receipt(case, Arm.KAST, omit=True), "condition": "recipe", "reports_sha256": "a" * 64,
                  "notes_sha256": hashlib.sha256(check.recipe()).hexdigest()}
        self.assertEqual(1, check.pair([guided, control], case)[1].grade.missed)
        for key, value in (("arm", "source"), ("condition", "control"), ("notes_sha256", "a"*64),
                           ("reports_sha256", "b"*64), ("task_sha256", "-"), ("model", "another"),
                           ("kast", "older"), ("main", "elsewhere"), ("complete_reports", 2)):
            with self.subTest(field=key), self.assertRaises(ValueError):
                check.pair([control, dict(guided, **{key: value})], case)
        with self.assertRaises(ValueError):
            check.pair([guided, guided, control], case)

    @unittest.skipUnless(shutil.which("bwrap") and shutil.which("rg"), "Linux review tools are not installed")
    def test_copy_preserves_reports_without_work_files_or_timers(self):
        with tempfile.TemporaryDirectory() as directory:
            run = Path(directory)
            original = run / "control/routes-02/kast"
            (original / "evidence").mkdir(parents=True)
            src = run / "src"
            src.mkdir()
            (src / "A.kt").write_text("class A")
            (original / "source").symlink_to(src)
            for i in range(1, 6):
                (original / "evidence" / f"F0{i}.json").write_bytes(b"{}")
            for table in ("changes.tsv", "tests.tsv", "files.tsv", "task.txt", "session.tsv", "queries.tsv"):
                (original / table).write_bytes(b"same")
            (original / "commands.tsv").write_bytes(b"header\n")
            (original / "work").mkdir()
            (original / "work"/"private").touch()
            peer = run / "recipe/routes-02/kast"
            check.prepare_peer(original, peer)
            self.assertFalse((peer / "work/private").exists())
            self.assertFalse((peer / "submitted").exists())
            self.assertEqual(b"", (original / "evidence/notes.md").read_bytes())
            self.assertEqual(check.recipe(), (peer / "evidence/notes.md").read_bytes())
            self.assertEqual(b"same", (peer / "queries.tsv").read_bytes())
            self.assertFalse((peer / "evidence/F01.json").samefile(original / "evidence/F01.json"))
            (original / "commands.tsv").write_bytes(b"header\nstep\n")
            with self.assertRaises(ValueError):
                check.prepare_peer(original, run / "second")
