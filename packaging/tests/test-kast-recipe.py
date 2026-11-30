"""Run the shipped kast-recipe command against a strictly scripted kast executable.

The fake replays only the expected calls in order. An unexpected call, an extra call, or an unconsumed
expectation fails the case. The recipe itself, its paging, parsing and refusals, run unchanged.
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
RECIPE = ROOT / "agent-tools/skills/kast/scripts/kast-recipe"
BUDGET = "16000000"

FAKE = """#!{python}
import json, os, sys
plan_path = os.environ["FAKE_KAST_PLAN"]
log_path = os.environ["FAKE_KAST_LOG"]
plan = json.load(open(plan_path))
with open(log_path) as log:
    calls = [json.loads(line) for line in log if line.strip()]
argv = sys.argv[1:]
stdin = sys.stdin.read() if not sys.stdin.isatty() else ""
with open(log_path, "a") as log:
    log.write(json.dumps({{"argv": argv, "stdin": stdin}}) + "\\n")
if len(calls) >= len(plan):
    sys.stderr.write("unexpected kast call: %r\\n" % (argv,))
    sys.exit(97)
expected = plan[len(calls)]
if argv[:len(expected["prefix"])] != expected["prefix"]:
    sys.stderr.write("call %d: expected prefix %r, got %r\\n" % (len(calls), expected["prefix"], argv))
    sys.exit(98)
sys.stdout.write(expected["stdout"])
sys.exit(expected.get("status", 0))
"""


class KastRecipeCase(unittest.TestCase):
    def setUp(self) -> None:
        self.directory = Path(tempfile.mkdtemp(prefix="kast-recipe-test-"))
        self.addCleanup(lambda: subprocess.run(["rm", "-rf", str(self.directory)], check=False))
        self.fake = self.directory / "kast"
        self.fake.write_text(FAKE.format(python=sys.executable))
        self.fake.chmod(0o700)
        self.log = self.directory / "calls.jsonl"
        self.log.write_text("")

    def run_recipe(self, plan: list[dict], *arguments: str) -> tuple[subprocess.CompletedProcess[str], list[dict]]:
        plan_path = self.directory / "plan.json"
        plan_path.write_text(json.dumps(plan))
        self.log.write_text("")
        environment = {
            "PATH": os.environ["PATH"],
            "KAST_RECIPE_KAST": str(self.fake),
            "FAKE_KAST_PLAN": str(plan_path),
            "FAKE_KAST_LOG": str(self.log),
            # Agents commonly select TOON; every recipe parser reads JSON, so each call must override it.
            "KAST_OUTPUT_TOON": "1",
        }
        result = subprocess.run(
            ["sh", str(RECIPE), *arguments], cwd=self.directory, env=environment, capture_output=True, text=True,
            stdin=subprocess.DEVNULL, timeout=60,
        )
        calls = [json.loads(line) for line in self.log.read_text().splitlines() if line.strip()]
        self.assertEqual(len(plan), len(calls), f"unconsumed or extra kast calls: {calls}\n{result.stderr}")
        for call in calls:
            self.assertEqual("--json", call["argv"][-1], f"call does not select JSON over TOON: {call['argv']}")
        return result, calls


VERDICT = (
    '{"type":"complete","status":"complete","exhaustive":true,"failures":0,"omissions":0,'
    '"total":2,"excluded_callback_calls":4,"evidence_complete":true}'
)
RESULT = "result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e"


class VerdictTest(KastRecipeCase):
    def test_requested_symbol_fields_reach_every_continuation(self) -> None:
        fields = "name,signature,location"
        for query_fields in (["--fields", fields], ["--fields=" + fields]):
            with self.subTest(query_fields=query_fields):
                plan = [
                    {"prefix": ["query", "--name", "value", *query_fields, "--retain"],
                     "stdout": f'["1 {RESULT}",{VERDICT},[{{"name":"first"}}]]'},
                    {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "1", "--output",
                                "symbols", "--fields", fields, "--max-returned-bytes", BUDGET],
                     "stdout": f'["2 {RESULT}",[{{"name":"second"}}]]'},
                    {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "2", "--output",
                                "symbols", "--fields", fields, "--max-returned-bytes", BUDGET],
                     "stdout": f'["null {RESULT}",[{{"name":"third"}}]]'},
                ]
                result, _ = self.run_recipe(plan, "verdict", "--name", "value", *query_fields)
                self.assertEqual(0, result.returncode)
                self.assertEqual(["first", "second", "third"], [r["name"] for r in json.loads(result.stdout)["items"]])

    def test_reads_every_page_and_keeps_the_retained_handle(self) -> None:
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "callers", "--retain",
                        "--max-returned-bytes", BUDGET, "--jq"],
             "stdout": f'["1 result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e",{VERDICT},[{{"name":"first"}}]]'},
            {"prefix": ["result", "read", "--ref", "result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e", "--cursor", "1", "--output", "symbols",
                        "--max-returned-bytes", BUDGET, "--jq"],
             "stdout": '["null result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e",[{"name":"second"}]]'},
        ]
        result, _ = self.run_recipe(plan, "verdict", "--ref", "exact:v5:A", "--relation", "callers")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            {"verdict": json.loads(VERDICT), "result": "result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e", "items": [{"name": "first"}, {"name": "second"}]},
            json.loads(result.stdout),
        )

    def test_evidence_beyond_the_first_page_is_read_after_the_last_row(self) -> None:
        # The first page presented only an evidence prefix. The remaining evidence settles evidence_complete; the
        # excluded-call count is Kast's summary over the original facts and is never recounted from pages.
        partial = VERDICT.replace('"evidence_complete":true', '"evidence_complete":false')
        evidence_read = ["result", "read", "--ref", RESULT, "--cursor", "2", "--evidence-cursor"]
        plan = [
            {"prefix": ["query"], "stdout": f'["null {RESULT}",{partial},[{{"name":"only"}}]]'},
            {"prefix": [*evidence_read, "0", "--output", "symbols", "--max-returned-bytes", BUDGET, "--jq"],
             "stdout": '["MORE 3 0",null]'},
            {"prefix": [*evidence_read, "3", "--output", "symbols", "--max-returned-bytes", BUDGET, "--jq"],
             "stdout": '["FINAL 5 0",null]'},
        ]
        result, _ = self.run_recipe(plan, "verdict", "--ref", "exact:v5:A", "--relation", "references")
        self.assertEqual(0, result.returncode, result.stderr)
        verdict = json.loads(result.stdout)["verdict"]
        self.assertEqual((4, True), (verdict["excluded_callback_calls"], verdict["evidence_complete"]))

    def test_deferred_evidence_keeps_the_verdict_incomplete(self) -> None:
        partial = VERDICT.replace('"excluded_callback_calls":4,"evidence_complete":true',
                                  '"excluded_callback_calls":0,"evidence_complete":false')
        plan = [
            {"prefix": ["query"], "stdout": f'["null {RESULT}",{partial},[]]'},
            {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "2", "--evidence-cursor", "0"],
             "stdout": '["FINAL 4 1",null]'},
        ]
        result, _ = self.run_recipe(plan, "verdict", "--ref", "exact:v5:A", "--relation", "references")
        self.assertEqual(0, result.returncode, result.stderr)
        verdict = json.loads(result.stdout)["verdict"]
        self.assertEqual((0, False), (verdict["excluded_callback_calls"], verdict["evidence_complete"]))

    def test_unretained_evidence_stays_as_the_first_page_reported(self) -> None:
        partial = VERDICT.replace('"evidence_complete":true', '"evidence_complete":false')
        plan = [{"prefix": ["query"], "stdout": f'["null none",{partial},[]]'}]
        result, _ = self.run_recipe(plan, "verdict", "--ref", "exact:v5:A", "--relation", "references")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(json.loads(partial), json.loads(result.stdout)["verdict"])

    def test_an_evidence_cursor_that_does_not_advance_is_refused(self) -> None:
        partial = VERDICT.replace('"evidence_complete":true', '"evidence_complete":false')
        plan = [
            {"prefix": ["query"], "stdout": f'["null {RESULT}",{partial},[]]'},
            {"prefix": ["result", "read"], "stdout": '["MORE 0 0",null]'},
        ]
        result, _ = self.run_recipe(plan, "verdict", "--ref", "exact:v5:A", "--relation", "references")
        self.assertEqual(64, result.returncode)
        self.assertEqual({"type": "recipe_rejected", "reason": "EVIDENCE_CURSOR_STALLED"}, json.loads(result.stdout))

    def test_flags_the_recipe_owns_are_refused_before_any_kast_call(self) -> None:
        for flag in ("--jq", "--json", "--retain"):
            result, _ = self.run_recipe([], "verdict", "--ref", "exact:v5:A", flag)
            self.assertEqual(64, result.returncode)
            self.assertEqual({"type": "recipe_rejected", "reason": "FLAG_OWNED_BY_RECIPE"}, json.loads(result.stdout))

    def test_a_kast_rejection_passes_through_with_its_status(self) -> None:
        rejection = '{"type":"rejected","failure":"INVALID_COMMAND"}'
        plan = [{"prefix": ["query"], "stdout": rejection, "status": 2}]
        result, _ = self.run_recipe(plan, "verdict", "--name", "x")
        self.assertEqual(2, result.returncode)
        self.assertEqual(json.loads(rejection), json.loads(result.stdout))


class CallSitesTest(KastRecipeCase):
    def test_lines_come_from_kast_and_documentation_links_are_counted_not_listed(self) -> None:
        (self.directory / "a.kt").write_text("fun a() = Unit\ncall()\n * See [call].\n")
        rows = "a.kt|candidate:v5:x|CODE;a.kt|candidate:v5:y|CODE"
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences",
                        "--relation-in", "src", "--retain", "--max-returned-bytes", BUDGET, "--jq"],
             "stdout": f'["null result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e",{VERDICT},"{rows}"]'},
            {"prefix": ["source", "read", "--ref", "candidate:v5:x", "--jq"], "stdout": "2"},
            {"prefix": ["source", "read", "--ref", "candidate:v5:y", "--jq"], "stdout": "3"},
        ]
        result, _ = self.run_recipe(plan, "call-sites", "--ref", "exact:v5:A", "--relation-in", "src")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            {"verdict": json.loads(VERDICT), "sites": [{"file": "a.kt", "line": 2, "context": "CODE"}],
             "documentation_links": 1, "import_lines": 0, "callable_references": 0},
            json.loads(result.stdout),
        )

    def test_callable_references_are_counted_not_listed_and_an_outer_call_on_the_line_remains(self) -> None:
        # Line 1 passes ::build to an outer call; only the CODE occurrence of the outer call is a call site.
        (self.directory / "a.kt").write_text("register(::build)\nbuild()\n")
        rows = "a.kt|candidate:v5:ref|CALLABLE_REFERENCE;a.kt|candidate:v5:outer|CODE;a.kt|candidate:v5:call|CODE"
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A"], "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]'},
            {"prefix": ["source", "read", "--ref", "candidate:v5:outer"], "stdout": "1"},
            {"prefix": ["source", "read", "--ref", "candidate:v5:call"], "stdout": "2"},
        ]
        result, _ = self.run_recipe(plan, "call-sites", "--ref", "exact:v5:A")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            {"verdict": json.loads(VERDICT),
             "sites": [{"file": "a.kt", "line": 1, "context": "CODE"}, {"file": "a.kt", "line": 2, "context": "CODE"}],
             "documentation_links": 0, "import_lines": 0, "callable_references": 1},
            json.loads(result.stdout),
        )

    def test_counts_imports_across_pages_and_preserves_other_contexts(self) -> None:
        (self.directory / "a.kt").write_text("val c: C\ncall()\n")
        first = "a.kt|candidate:v5:import1|IMPORT"
        rest = ("a.kt|candidate:v5:t|TYPE;a.kt|candidate:v5:import2|IMPORT;"
                "a.kt|candidate:v5:alias|ALIASED_IMPORT;a.kt|candidate:v5:c|CODE")
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A"], "stdout": f'["1 {RESULT}",{VERDICT},"{first}"]'},
            {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "1"],
             "stdout": f'["null {RESULT}","{rest}"]'},
            {"prefix": ["source", "read", "--ref", "candidate:v5:t"], "stdout": "1"},
            {"prefix": ["source", "read", "--ref", "candidate:v5:c"], "stdout": "2"},
        ]
        result, _ = self.run_recipe(plan, "call-sites", "--ref", "exact:v5:A")
        self.assertEqual(0, result.returncode)
        self.assertEqual({"verdict": json.loads(VERDICT), "documentation_links": 0, "import_lines": 3,
                          "callable_references": 0, "sites": [{"file": "a.kt", "line": 1, "context": "TYPE"},
                                    {"file": "a.kt", "line": 2, "context": "CODE"}]}, json.loads(result.stdout))

    def test_flags_outside_the_relation_scope_are_refused(self) -> None:
        result, _ = self.run_recipe([], "call-sites", "--ref", "exact:v5:A", "--in", "src")
        self.assertEqual(64, result.returncode)
        self.assertEqual("FLAG_NOT_A_RELATION_SCOPE", json.loads(result.stdout)["reason"])


class DeclarationSelectorTest(KastRecipeCase):
    def setUp(self) -> None:
        super().setUp()
        (self.directory / "A File.kt").touch()
        self.discovery = {
            "prefix": ["query", "--name", "submit", "--in", "A File.kt"],
            "stdout": f'["null {RESULT}",{VERDICT},["exact:v5:A","exact:v5:B"]]',
        }
        self.lines = [
            {"prefix": ["source", "read", "--ref", "exact:v5:A"], "stdout": "[10,15]"},
            {"prefix": ["source", "read", "--ref", "exact:v5:B"], "stdout": "[42,50]"},
        ]

    def test_line_selects_second_ref_and_preserves_relation_scope(self) -> None:
        sites = {"prefix": ["query", "--ref", "exact:v5:B", "--relation", "references", "--output", "occurrences",
                            "--relation-in", "src"], "stdout": f'["null {RESULT}",{VERDICT},""]'}
        result, _ = self.run_recipe([self.discovery, *self.lines, sites], "call-sites", "--relation-in", "src",
                                    "--file", "A File.kt", "--line", "44", "--name", "submit")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([], json.loads(result.stdout)["sites"])

    def test_multiple_matches_or_missing_line_returns_every_choice(self) -> None:
        candidates = [
            {"location": "A File.kt:10", "signature": {"valueParameters": []}, "ref": "exact:v5:A"},
            {"location": "A File.kt:42", "signature": {"valueParameters": ["kotlin/Int"]}, "ref": "exact:v5:B"},
        ]
        details = [{"prefix": ["query", "--ref", c["ref"]], "stdout": json.dumps(c)} for c in candidates]
        for flags, reason in [([], "AMBIGUOUS_DECLARATION"), (["--line", "41"], "NO_DECLARATION_AT_LINE")]:
            result, _ = self.run_recipe([self.discovery, *self.lines, *details],
                                        "verdict", "--name", "submit", "--file", "A File.kt", *flags)
            self.assertEqual(64, result.returncode)
            self.assertEqual({"type": "recipe_rejected", "reason": reason, "candidates": candidates},
                             json.loads(result.stdout))

    def test_offset_copies_the_single_ref_and_empty_selection_stops(self) -> None:
        discovery = {"prefix": ["query", "--file", "A File.kt", "--offset", "0"],
                     "stdout": f'["null {RESULT}",{VERDICT},["exact:v5:A"]]'}
        sites = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references"],
                 "stdout": f'["null {RESULT}",{VERDICT},""]'}
        result, _ = self.run_recipe([discovery, sites], "call-sites", "--file", "A File.kt", "--offset", "0")
        self.assertEqual(0, result.returncode)
        selected = {"prefix": ["query", "--ref", "exact:v5:A", "--fields", "name,signature,location"],
                    "stdout": f'["null {RESULT}",{VERDICT},[{{"name":"submit"}}]]'}
        result, _ = self.run_recipe([discovery, selected], "verdict", "--file", "A File.kt", "--offset", "0")
        self.assertEqual("submit", json.loads(result.stdout)["items"][0]["name"])
        discovery["stdout"] = f'["null {RESULT}",{VERDICT},[]]'
        result, _ = self.run_recipe([discovery], "call-sites", "--file", "A File.kt", "--offset", "0")
        self.assertEqual(64, result.returncode)
        self.assertEqual("NO_DECLARATION", json.loads(result.stdout)["reason"])

    def test_empty_name_selection_stops_with_a_source_set_recovery(self) -> None:
        self.discovery["stdout"] = f'["null {RESULT}",{VERDICT},[]]'
        result, calls = self.run_recipe([self.discovery], "call-sites", "--name", "submit", "--file", "A File.kt")
        self.assertEqual(64, result.returncode)
        rejection = json.loads(result.stdout)
        self.assertEqual(("recipe_rejected", "NO_DECLARATION"), (rejection["type"], rejection["reason"]))
        self.assertIn("--source-set SET", rejection["recovery"])
        self.assertIn("--relation-source-set SET", rejection["recovery"])
        self.assertEqual(1, len(calls))

    def test_incomplete_selection_cannot_authorize_a_relation(self) -> None:
        self.discovery["stdout"] = self.discovery["stdout"].replace('"exhaustive":true', '"exhaustive":false')
        result, _ = self.run_recipe([self.discovery], "call-sites", "--name", "submit", "--file", "A File.kt")
        self.assertEqual(64, result.returncode)
        self.assertEqual("SELECTION_INCOMPLETE", json.loads(result.stdout)["reason"])


class ImpactTest(KastRecipeCase):
    def test_issued_seed_is_copied_unchanged_and_a_qualified_run_reports_its_frontiers(self) -> None:
        seed = '{"enclosing":"exact:v5:e","callable":"exact:v5:c","anchor":{"start":10,"end":25}}'
        qualified = ('{"type":"qualified","document":{"retention":{"kind":"retained",'
                     '"reference":"result:v1:5f0b6c1e-2a3d-4e5f-8a9b-0c1d2e3f4a5b"}}}')
        terminal = '"terminal":{"type":"UNRESOLVED_FLOW","cause":"%s"}'
        findings = "{%s,%s,%s}" % (terminal % "EXTERNAL_CALL", terminal % "EXTERNAL_CALL", terminal % "UNSUPPORTED_PROPERTY")
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "callers", "--output", "occurrences",
                        "--max-returned-bytes", BUDGET, "--jq"], "stdout": seed},
            {"prefix": ["query", "--request", "-", "--jq"], "stdout": qualified, "status": 10},
            {"prefix": ["query", "--request", "-", "--json"], "stdout": findings, "status": 10},
        ]
        result, calls = self.run_recipe(plan, "impact", "--ref", "exact:v5:A")
        self.assertEqual(10, result.returncode, result.stderr)
        request = json.loads(calls[1]["stdin"])["request"]
        self.assertEqual([json.loads(seed)], request["source"]["seeds"])
        self.assertEqual("KOTLIN_FORWARD_V1", request["source"]["flow"])
        self.assertEqual("RETAIN", request["retention"])
        self.assertEqual("result:v1:5f0b6c1e-2a3d-4e5f-8a9b-0c1d2e3f4a5b", json.loads(calls[2]["stdin"])["request"]["result"])
        self.assertEqual(
            {"type": "qualified", "result": "result:v1:5f0b6c1e-2a3d-4e5f-8a9b-0c1d2e3f4a5b", "frontiers": [
                {"frontier": "UNRESOLVED_FLOW:EXTERNAL_CALL", "count": 2},
                {"frontier": "UNRESOLVED_FLOW:UNSUPPORTED_PROPERTY", "count": 1}]},
            json.loads(result.stdout),
        )

    def test_no_seed_and_invalid_inputs_are_refused(self) -> None:
        plan = [{"prefix": ["query"], "stdout": "null"}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--seed", "3")
        self.assertEqual("PRODUCER_SEED_UNAVAILABLE", json.loads(result.stdout)["reason"])
        for arguments, reason in ((("--seed", "0"), "SEED_INDEX_INVALID"), (("--flow", "JAVA"), "FLOW_INVALID")):
            result, _ = self.run_recipe([], "impact", "--ref", "exact:v5:A", *arguments)
            self.assertEqual(64, result.returncode)
            self.assertEqual(reason, json.loads(result.stdout)["reason"])


if __name__ == "__main__":
    unittest.main()
