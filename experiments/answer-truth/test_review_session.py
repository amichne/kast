"""Run a disposable review with a real read-only source tree on Linux."""

import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import review_session as session


class MeterTest(unittest.TestCase):
    def test_only_a_documented_task_read_can_expire_without_a_shell_command(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "routes-09/source"
            root.mkdir(parents=True)
            (root / "commands.tsv").write_text("start_ns\tend_ns\texit\tinput_bytes\toutput_bytes\n")
            late = 1500 * 10**9 + 6
            with self.assertRaises(ValueError):
                session.timed_work(root, 0, now_ns=late)
            marker = {"case": "routes-09", "arm": "source", "task_access_utc_ns": 1005,
                      "clock_sync_wall_ns": 1010, "clock_sync_mono_ns": 10, "reason": "read, then declined"}
            path = root / "outside-read.json"
            path.write_text(json.dumps(marker))
            with self.assertRaises(ValueError):
                session.timed_work(root, 0, now_ns=late - 1)
            self.assertEqual((session.Work(0, 0, 1_500_000, 0), True),
                             session.timed_work(root, 0, now_ns=late))
            for change in ({"arm": "kast"}, {"reason": ""}, {"task_access_utc_ns": 1011}):
                path.write_text(json.dumps({**marker, **change}))
                with self.assertRaises(ValueError):
                    session.timed_work(root, 0, now_ns=late)

    def test_an_expired_review_is_retained_and_a_live_one_cannot_be_scored(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "commands.tsv").write_text("start_ns\tend_ns\texit\tinput_bytes\toutput_bytes\n"
                                               "5000000\t6000000\t0\t3\t4\n")
            (root / "queries.tsv").write_text("label\tmilliseconds\nF01\t3\n")
            with self.assertRaises(ValueError):
                session.timed_work(root, 1, now_ns=100000000)
            late = 1500_006_000_000
            expected = (session.Work(1, 4, 1500000, 3), True)
            self.assertEqual(expected, session.timed_work(root, 1, now_ns=late))
            (root / "submitted").write_text(str(late))
            self.assertEqual(expected, session.timed_work(root, 1, now_ns=late))
            (root / "submitted").write_text("11000000")
            self.assertEqual((session.Work(1, 4, 6, 3), False), session.timed_work(root, 1, now_ns=late))

    def test_counts_failures_and_charges_for_every_query(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "commands.tsv").write_text(
                "start_ns\tend_ns\texit\tinput_bytes\toutput_bytes\n"
                "1000000\t2000000\t1\t9\t111\n3000000\t7000000\t0\t3\t4\n"
            )
            (root / "submitted").write_text("11000000")
            self.assertEqual(session.Work(2, 115, 10, 0), session.work(root, 0))
            with self.assertRaises(ValueError):
                session.work(root, 2)
            (root / "queries.tsv").write_text("label\tmilliseconds\nF01\t3\nF02\t5\n")
            observed = session.work(root, 2)
            self.assertEqual(session.Work(2, 115, 10, 8), observed)
            self.assertEqual(18, observed.total_ms)
            with self.assertRaises(ValueError):
                session.work(root, 0)


@unittest.skipUnless(shutil.which("bwrap") and shutil.which("rg"), "Linux review tools are not installed")
class SessionTest(unittest.TestCase):
    def test_migration_edits_only_the_private_copy_and_submits_once(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            src = root / "repo/src"
            (src / "test/java").mkdir(parents=True)
            (src / "main/java").mkdir(parents=True)
            production = src / "main/java/A.java"
            consumer = src / "test/java/T.java"
            production.write_text("class A {}\n")
            consumer.write_text("class T {}\n")
            episode = root / "migration"
            episode.mkdir()
            session.isolate(episode, src, ".", writable_tests=True)
            commands = """
                set -eu
                test ! -w src/main/java/A.java
                sed -i 's/class T/class Test/' src/test/java/T.java
                git diff -- src/test/java | grep -q '+class Test'
            """
            subprocess.run(session.sandbox(episode), input=commands, text=True, check=True)
            self.assertEqual(0, session.shell(episode, submit=True))
            self.assertEqual("class Test {}\n", (episode / "edits/T.java").read_text())
            self.assertEqual("class T {}\n", consumer.read_text())
            with self.assertRaises(ValueError):
                session.shell(episode, submit=True)

    def test_source_can_script_but_cannot_see_the_answer_or_the_other_arm(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "answer").write_text("outside")
            src = root / "fixture/lib/src"
            src.mkdir(parents=True)
            (src / "A.kt").write_text("fun correct() = 0\n")
            episode = root / "source"
            episode.mkdir()
            (episode / "changes.tsv").write_text("public input\n")
            (episode / "files.tsv").write_text("K001\tlib/src/A.kt\n")
            (episode / "task.txt").write_text("review\n")
            session.isolate(episode, src, "lib")
            program = f"""
                set -eu
                test ! -e {root / 'answer'}
                test ! -e evidence
                test ! -w files.tsv
                grep -q K001 files.tsv
                ! command -v kast
                ! test -w lib/src/A.kt
                git grep -q correct -- lib/src
                rg -l correct lib/src > /tmp/matches
                python3 -c "import csv;print(open('changes.tsv').read().strip())"
            """
            result = subprocess.run(session.sandbox(episode), input=program, text=True, capture_output=True)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual("public input\n", result.stdout)
            command = session.sandbox(episode)
            self.assertEqual(b"lib/src/A.kt\n", subprocess.check_output(command, input=b"cat /tmp/matches"))
            self.assertEqual("fun correct() = 0\n", (src / "A.kt").read_text())
