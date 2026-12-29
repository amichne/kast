"""Run a disposable review with a real read-only source tree on Linux."""

import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import review_session as session


@unittest.skipUnless(shutil.which("bwrap") and shutil.which("rg"), "Linux review tools are not installed")
class SessionTest(unittest.TestCase):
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
            (episode / "task.txt").write_text("review\n")
            session.isolate(episode, src, "lib")
            program = f"""
                set -eu
                test ! -e {root / 'answer'}
                test ! -e evidence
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
