"""Check the prepared-checkout harness: the repository it commits and its comparison of Kast's answer.

`materialize` runs unchanged against a private destination. `check` runs against a scripted `kast`
that accepts exactly one call with the expected arguments and replays one document.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HARNESS = ROOT / "config/prepared-checkout/prepared-checkout"
CALLERS = "callers/src/main/kotlin/fixture/preparedcheckout/callers/"
KEPT = {"file": CALLERS + "Kept.kt", "qualifiedIdentity": "fixture.preparedcheckout.callers.keptDeposit"}
ADDED = {"file": CALLERS + "Added.kt", "qualifiedIdentity": "fixture.preparedcheckout.callers.addedDeposit"}
REMOVED = {"file": CALLERS + "Removed.kt", "qualifiedIdentity": "fixture.preparedcheckout.callers.removedDeposit"}
ARGV = ["query", "--workspace", "{workspace}", "--name", "record", "--in", "ledger", "--relation", "callers", "--json"]

FAKE = """#!{python}
import json, os, sys
calls = os.environ["FAKE_KAST_CALLS"]
if os.path.exists(calls):
    sys.stderr.write("unexpected second kast call\\n")
    sys.exit(97)
open(calls, "w").write(json.dumps(sys.argv[1:]))
sys.stdout.write(os.environ["FAKE_KAST_STDOUT"])
sys.exit(int(os.environ["FAKE_KAST_EXIT"]))
"""


def document(callers: list[dict], omissions: int = 0, total: int | None = None, exhaustive: bool = True) -> str:
    """One reply of `kast query`. When total is more than the callers, the reply is the first page of a longer answer."""
    items = [{"connections": [{"source": {"file": caller["file"], "qualified_identity": caller["qualifiedIdentity"]}}]}
             for caller in callers]
    rows = len(items)
    total = rows if total is None else total
    first_page = {"row_window": {"type": "MORE", "start": 0, "end": rows, "total": total}, "next_cursor": rows}
    return json.dumps({"type": "COMPLETE", "document": {"status": "COMPLETE", "items": items,
        "original_evidence_summary": {"failure_count": 0, "omission_count": omissions},
        "coverage": {"exhaustive": exhaustive},
        "evidence_window": {"type": "FINAL", "start": 0, "end": 2, "total": 2},
        "invocation": {"accumulated_row_count": total, "stop": {"type": "COMPLETED"}},
        **(first_page if rows < total else {})}})


class PreparedCheckoutTest(unittest.TestCase):
    def setUp(self) -> None:
        self.scratch = tempfile.TemporaryDirectory()
        self.root = Path(self.scratch.name)

    def tearDown(self) -> None:
        self.scratch.cleanup()

    def harness(self, *arguments: str, env: dict[str, str] | None = None) -> tuple[int, dict]:
        run = subprocess.run([sys.executable, str(HARNESS), *arguments], capture_output=True, text=True,
                             env=env or dict(os.environ))
        return run.returncode, json.loads(run.stdout)

    def git(self, repository: Path, *arguments: str) -> str:
        return subprocess.run(["git", "-C", str(repository), *arguments], check=True, capture_output=True,
                              text=True).stdout.strip()

    def test_materialize_commits_the_branch_as_one_added_and_one_modified_caller(self) -> None:
        repository = self.root / "repo"
        status, result = self.harness("materialize", str(repository))
        self.assertEqual((0, "MATERIALIZED"), (status, result["type"]))
        self.assertEqual(f"A\t{CALLERS}Added.kt\nM\t{CALLERS}Removed.kt",
                         self.git(repository, "diff", "--name-status", "main", "branch"))
        self.assertEqual(result["commits"]["main"], self.git(repository, "rev-parse", "HEAD"))
        for tree in ("main", "branch"):
            files = self.git(repository, "ls-tree", "-r", "--name-only", tree).splitlines()
            self.assertIn("gradlew", files)
            self.assertIn("gradle/wrapper/gradle-wrapper.properties", files)
        again = self.root / "again"
        self.assertEqual(result["commits"], self.harness("materialize", str(again))[1]["commits"])
        self.assertEqual((1, "DESTINATION_EXISTS"), (lambda s, r: (s, r["type"]))(*self.harness(
            "materialize", str(repository))))

    def check(self, tree: str, stdout: str, exit_code: int = 0) -> tuple[int, dict]:
        bin_dir = self.root / "bin"
        bin_dir.mkdir(exist_ok=True)
        fake = bin_dir / "kast"
        fake.write_text(FAKE.format(python=sys.executable))
        fake.chmod(0o755)
        calls = self.root / "calls.json"
        calls.unlink(missing_ok=True)
        workspace = self.root / "workspace"
        workspace.mkdir(exist_ok=True)
        env = {**os.environ, "PATH": f"{bin_dir}{os.pathsep}{os.environ['PATH']}", "FAKE_KAST_CALLS": str(calls),
               "FAKE_KAST_STDOUT": stdout, "FAKE_KAST_EXIT": str(exit_code)}
        status, result = self.harness("check", "--workspace", str(workspace), "--tree", tree, env=env)
        expected_argv = [part.format(workspace=workspace.resolve()) for part in ARGV]
        self.assertEqual(expected_argv, json.loads(calls.read_text()))
        return status, result

    def test_check_matches_the_branch_callers_in_any_order(self) -> None:
        status, result = self.check("branch", document([KEPT, ADDED, KEPT]))
        self.assertEqual((0, "MATCHED"), (status, result["type"]))
        self.assertEqual([ADDED, KEPT], result["observed"])

    def test_check_rejects_the_main_callers_for_the_branch(self) -> None:
        status, result = self.check("branch", document([KEPT, REMOVED]))
        self.assertEqual((1, "MISMATCHED"), (status, result["type"]))
        self.assertEqual([ADDED, KEPT], result["expected"])

    def test_check_treats_an_answer_with_omissions_as_incomplete(self) -> None:
        status, result = self.check("main", document([KEPT, REMOVED], omissions=1))
        self.assertEqual((1, "QUERY_INCOMPLETE"), (status, result["type"]))

    def test_check_rejects_the_first_page_even_when_its_callers_are_the_expected_ones(self) -> None:
        # Kast reports COMPLETE and exhaustive on each page, so only the row counts show the rows that did not arrive.
        status, result = self.check("branch", document([KEPT, ADDED], total=3))
        self.assertEqual((1, "QUERY_TRUNCATED"), (status, result["type"]))

    def test_check_rejects_fewer_rows_than_the_query_accumulated(self) -> None:
        reply = json.loads(document([KEPT, ADDED], total=3))
        del reply["document"]["row_window"], reply["document"]["next_cursor"]
        status, result = self.check("branch", json.dumps(reply))
        self.assertEqual((1, "QUERY_TRUNCATED"), (status, result["type"]))

    def test_check_treats_an_answer_that_is_not_exhaustive_as_incomplete(self) -> None:
        status, result = self.check("branch", document([KEPT, ADDED], exhaustive=False))
        self.assertEqual((1, "QUERY_INCOMPLETE"), (status, result["type"]))

    def test_check_reports_a_rejected_query(self) -> None:
        rejected = json.dumps({"type": "REJECTED_DOCUMENT", "document": {"status": "REJECTED"}})
        status, result = self.check("main", rejected, exit_code=4)
        self.assertEqual((1, "QUERY_REJECTED"), (status, result["type"]))
        self.assertIn("REJECTED_DOCUMENT", result["stdout"])


if __name__ == "__main__":
    unittest.main()
