"""Run the shipped kast-recipe command against a strictly scripted kast executable.

The fake replays only the expected calls in order; a run of entries marked unordered may arrive in any order,
as concurrent calls do. An unexpected call, an extra call, or an unconsumed expectation fails the case. The recipe itself, its paging, parsing and refusals, run unchanged.
"""

from __future__ import annotations

import json
import os
import select
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from typing import TextIO
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
RECIPE = ROOT / "agent-tools/skills/kast/scripts/kast-recipe"
FIXTURES = ROOT / "kotlin/apps/control/src/test/resources/recipe"
BUDGET = "16000000"
ROWS = "1000"

FAKE = """#!{python}
import fcntl, json, os, shutil, subprocess, sys
plan_path = os.environ["FAKE_KAST_PLAN"]
log_path = os.environ["FAKE_KAST_LOG"]
plan = json.load(open(plan_path))
argv = sys.argv[1:]
stdin = sys.stdin.read() if not sys.stdin.isatty() else ""
request = ""
if "--request" in argv and argv.index("--request") + 1 < len(argv) and argv[argv.index("--request") + 1] != "-":
    request = open(argv[argv.index("--request") + 1]).read()
# Concurrent calls take turns: each reads what is consumed and records its own choice under one lock.
with open(log_path, "a+") as log:
    fcntl.flock(log, fcntl.LOCK_EX)
    log.seek(0)
    consumed = {{json.loads(line)["index"] for line in log if line.strip()}}
    pending = [index for index in range(len(plan)) if index not in consumed]
    # An ordered entry must be the next call. A run of unordered entries may be consumed in any order.
    window = []
    for index in pending:
        if window and not plan[index].get("unordered"):
            break
        window.append(index)
        if not plan[index].get("unordered"):
            break
    chosen = next((i for i in window if argv[:len(plan[i]["prefix"])] == plan[i]["prefix"]), None)
    log.write(json.dumps({{"argv": argv, "stdin": stdin, "request": request,
                          "index": -1 - len(consumed) if chosen is None else chosen}}) + "\\n")
if not pending:
    sys.stderr.write("unexpected kast call: %r\\n" % (argv,))
    sys.exit(97)
if chosen is None:
    sys.stderr.write("call %d: expected prefix %r, got %r\\n" % (len(consumed), plan[pending[0]]["prefix"], argv))
    sys.exit(98)
# Keep the small expected projections separate from the production-serialized CLI replies.
# A portable host without jq replays the projections. With jq the shipped filter must match each one.
entry = plan[chosen]
if "gate" in entry:
    with open(entry["gate"], "rb") as gate:
        assert gate.read(1) == b"+"
if "fixture" in entry:
    name = entry["fixture"]
    fixtures = os.environ["FAKE_KAST_FIXTURES"]
    with open(os.path.join(fixtures, "projections.expected.json")) as stream:
        expected = json.load(stream)[name]
    stdout = json.dumps(expected, separators=(",", ":"))
    program = argv[argv.index("--jq") + 1]
    if shutil.which("jq"):
        selected = ".[$fixture] | (" + program + ")"
        replies = os.path.join(fixtures, "answers.json")
        actual = subprocess.run(["jq", "-c", "--arg", "fixture", name, selected, replies],
                                text=True, stdout=subprocess.PIPE, check=True).stdout
        if json.loads(actual) != expected:
            sys.exit("%s expected %s, projected %s" % (name, stdout, actual))
        stdout = actual
else:
    stdout = entry["stdout"]
sys.stdout.write(stdout)
sys.exit(entry.get("status", 0))
"""


def fixture(name: str, *prefix: str, status: int = 0) -> dict:
    """Script one CLI invocation using a named production response from RecipePageFixtures."""
    return {"prefix": list(prefix), "fixture": name, "status": status}


def canonical(name: str) -> dict:
    return json.loads((FIXTURES / "answers.json").read_text())[name]["document"]


class KastRecipeCase(unittest.TestCase):
    def setUp(self) -> None:
        self.directory = Path(tempfile.mkdtemp(prefix="kast-recipe-test-"))
        self.addCleanup(shutil.rmtree, self.directory)
        self.fake = self.directory / "kast"
        self.fake.write_text(FAKE.format(python=sys.executable))
        self.fake.chmod(0o700)
        self.log = self.directory / "calls.jsonl"
        self.log.write_text("")

    def environment(self, plan: list[dict]) -> dict[str, str]:
        plan_path = self.directory / "plan.json"
        plan_path.write_text(json.dumps(plan))
        self.log.write_text("")
        return {
            "PATH": os.environ["PATH"],
            "TMPDIR": str(self.directory),
            "KAST_RECIPE_KAST": str(self.fake),
            "FAKE_KAST_PLAN": str(plan_path),
            "FAKE_KAST_FIXTURES": str(FIXTURES),
            "FAKE_KAST_LOG": str(self.log),
        }

    def run_recipe(
        self, plan: list[dict], *arguments: str, text: bool = False, stdin: str | None = None
    ) -> tuple[subprocess.CompletedProcess[str], list[dict]]:
        """Run the recipe with the scripted kast. JSON is the default here; text=True reads the text reply."""
        environment = self.environment(plan)
        result = subprocess.run(
            ["sh", str(RECIPE), *arguments, *([] if text else ["--json"])], cwd=self.directory, env=environment, capture_output=True, text=True,
            input=stdin, stdin=subprocess.DEVNULL if stdin is None else None, timeout=60,
        )
        calls = [json.loads(line) for line in self.log.read_text().splitlines() if line.strip()]
        self.assertEqual(len(plan), len(calls), f"unconsumed or extra kast calls: {calls}\n{result.stderr}")
        for call in calls:
            self.assertEqual("--json", call["argv"][-1], f"call does not select JSON: {call['argv']}")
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
                        "--max-returned-bytes", BUDGET, "--max-results", ROWS, "--jq"],
             "stdout": f'["1 result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e",{VERDICT},[{{"name":"first"}}]]'},
            {"prefix": ["result", "read", "--ref", "result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e", "--cursor", "1", "--output", "symbols",
                        "--max-returned-bytes", BUDGET, "--max-results", ROWS, "--jq"],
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
        for flag in ("--jq", "--retain"):
            result, _ = self.run_recipe([], "verdict", "--ref", "exact:v5:A", flag)
            self.assertEqual(64, result.returncode)
            self.assertEqual({"type": "recipe_rejected", "reason": "FLAG_OWNED_BY_RECIPE"}, json.loads(result.stdout))

    def test_a_kast_rejection_passes_through_with_its_status(self) -> None:
        rejection = '{"type":"rejected","failure":"INVALID_COMMAND"}'
        plan = [{"prefix": ["query"], "stdout": rejection, "status": 2}]
        result, _ = self.run_recipe(plan, "verdict", "--name", "x")
        self.assertEqual(2, result.returncode)
        self.assertEqual(json.loads(rejection), json.loads(result.stdout))

    def test_a_rejected_answer_keeps_its_cause_and_next_query_without_its_rows(self) -> None:
        # Kast projects a rejected answer and keeps exit 10. The recipe's guard reads it as the rejection document
        # without preview rows or the question, so the cause and its recovery arrive in one call.
        detail = {
            "cause": {"type": "CALLBACK_GRAPH_UNPROVEN", "graphFailure": {"type": "STORED_LAMBDA"}},
            "explanation": "The callback graph has an unresolved proof obligation.",
            "evidence": {"type": "RETAINED", "result": RESULT, "preview": [{"name": "row"}],
                         "question": {"output": {"type": "SYMBOLS"}},
                         "nextQuery": {"request": {"type": "READ_RESULT", "result": RESULT}}},
        }
        answer = {"type": "rejected_document",
                  "document": {"operation": "query.run", "status": "rejected",
                               "rejection": {"type": "COMPLETION_UNPROVEN", "detail": detail},
                               "next_action": "adjust_budget_or_scope"}}
        compact = json.loads(json.dumps(answer))
        del compact["document"]["rejection"]["detail"]["evidence"]["preview"]
        del compact["document"]["rejection"]["detail"]["evidence"]["question"]
        plan = [{"prefix": ["query", "--ref", "exact:v5:A"], "stdout": json.dumps(compact, separators=(",", ":")),
                 "status": 10}]
        result, calls = self.run_recipe(plan, "verdict", "--ref", "exact:v5:A", "--relation", "callers")
        self.assertEqual(10, result.returncode, result.stderr)
        printed = json.loads(result.stdout)
        rejection = printed["document"]["rejection"]
        self.assertEqual("CALLBACK_GRAPH_UNPROVEN", rejection["detail"]["cause"]["type"])
        self.assertEqual(RESULT, rejection["detail"]["evidence"]["nextQuery"]["request"]["result"])
        argv = calls[0]["argv"]
        program = argv[argv.index("--jq") + 1]
        self.assertTrue(program.startswith('if .document.status == "rejected" then {type, document:'), program)
        jq = shutil.which("jq")
        if jq is not None:
            # The guard itself, under a reference jq: the rejection loses only its rows and question.
            evaluated = subprocess.run([jq, "-c", program], input=json.dumps(answer), capture_output=True, text=True,
                                       check=True)
            self.assertEqual(compact, json.loads(evaluated.stdout))
            complete = {"type": "complete", "document": {"status": "complete", "items": []}}
            evaluated = subprocess.run([jq, "-c", program], input=json.dumps(complete), capture_output=True, text=True,
                                       check=True)
            self.assertNotIn("rejection", evaluated.stdout)


class CallerVerdictTest(KastRecipeCase):
    FLAGS = ("--ref", "exact:v5:T", "--relation", "callers", "--packs=acme-steps")
    NEXT = ("result", "read", "--ref", RESULT, "--cursor", "1")

    @staticmethod
    def attribution(name: str) -> dict:
        directory = ROOT / "kotlin/protocol/wire/src/test/resources/caller-attribution"
        return json.loads((directory / f"{name}.expected.json").read_text())

    @staticmethod
    def request(name: str) -> str:
        return json.dumps(json.loads((FIXTURES / "requests.json").read_text())[name], indent=2)

    def assert_basis(self, reply: dict, page: str) -> None:
        self.assertEqual(canonical(page)["question"]["completion"], reply["verdict"]["completion"])

    def test_symbols_keep_the_completion_and_each_connection_across_pages(self) -> None:
        plan = [
            fixture("symbolsFirst", "query", *self.FLAGS),
            fixture("symbolsLast", *self.NEXT, "--output", "symbols"),
        ]
        result, calls = self.run_recipe(plan, "verdict", *self.FLAGS)
        self.assertEqual(0, result.returncode, result.stderr)
        for call in calls:
            argv = call["argv"]
            projection = argv[argv.index("--jq") + 1]
            self.assertIn("attribution", projection)
            if argv[0] == "query":
                self.assertIn(".document.question.completion", projection)
        answer = json.loads(result.stdout)
        self.assert_basis(answer, "symbolsFirst")
        self.assertEqual((2, True), (answer["verdict"]["total"], answer["verdict"]["evidence_complete"]))
        self.assertEqual(["direct", "run"], [row["name"] for row in answer["items"]])
        for name, row in zip(("symbolsFirst", "symbolsLast"), answer["items"], strict=True):
            original, = canonical(name)["items"]
            for edge, proof in zip(original["connections"], row["connections"], strict=True):
                for key in ("source", "target"):
                    self.assertEqual(edge[key]["selector"], proof[key])
                for key in ("meaning", "occurrence", "provenance", "coverage", "attribution"):
                    self.assertEqual(edge[key], proof[key])
        result, _ = self.run_recipe(plan, "verdict", *self.FLAGS, text=True)
        self.assertIn("Model: COMPILER_RESOLVED_DECLARED_EFFECTS_V1", result.stdout)
        self.assertIn("Selected pack acme-steps v1", result.stdout)
        self.assertIn("applied steps.step.", result.stdout)
        self.assertIn("- direct in Steps.kt, ref exact:v5:direct\n"
                      "  lexical (compiler evidence) at Steps.kt, UTF-16 offset 100\n", result.stdout)
        self.assertIn("- run in Steps.kt, ref exact:v5:run\n"
                      "  callback-invoker (workspace rule acme-steps / steps.step) at Steps.kt, UTF-16 offset 30\n"
                      "  lexical (compiler evidence) at Steps.kt, UTF-16 offset 90\n", result.stdout)

    def test_chained_callers_name_the_endpoints_of_each_proof(self) -> None:
        args = ("verdict", *self.FLAGS, "--relation", "callers")
        result, _ = self.run_recipe([fixture("chain", "query")], *args, text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("demo.Steps.run -> demo.target  callback-invoker (workspace rule acme-steps / steps.step)", result.stdout)
        self.assertIn("outer -> demo.Steps.run  lexical (compiler evidence)", result.stdout)
        result, _ = self.run_recipe([fixture("overloads", "query")], *args, text=True)
        self.assertIn("exact:v5:run -> demo.target  callback-invoker", result.stdout)
        self.assertIn("exact:v5:outer -> exact:v5:run  lexical", result.stdout)

    def test_retained_occurrences_preserve_qualified_exits_and_each_proof(self) -> None:
        request = self.directory / "read.json"
        request.write_text(self.request("occurrences"))
        for stem, status in (("occurrences", 0), ("delivery", 11), ("timeout", 124)):
            with self.subTest(status=status):
                first = stem + "First"
                document = canonical(first)
                self.assertEqual("occurrences", document["question"]["output"]["type"])
                self.assertNotIn("presentation_output", document)
                plan = [
                    fixture(first, "query", "--request", str(request), status=status),
                    fixture(stem + "Last", *self.NEXT, "--output", "occurrences", status=status),
                ]
                result, calls = self.run_recipe(plan, "verdict", "--request", str(request))
                self.assertEqual(request.read_text(), calls[0]["request"])
                self.assertNotIn("--fields", calls[1]["argv"])
                self.assertEqual(status, result.returncode, result.stderr)
                answer = json.loads(result.stdout)
                self.assertEqual("qualified" if status else "complete", answer["verdict"]["type"])
                self.assert_basis(answer, first)
                self.assertEqual([self.attribution("lexical"), self.attribution("callback-invoker")],
                                 [item["relation"]["attribution"] for item in answer["items"]])

    def test_unrecognized_delivery_and_timeout_failures_pass_through(self) -> None:
        failure = '{"type":"failure","cause":"unavailable"}'
        for status in (11, 124):
            with self.subTest(status=status):
                plan = [{"prefix": ["query"], "stdout": failure, "status": status}]
                result, _ = self.run_recipe(plan, "verdict", *self.FLAGS)
                self.assertEqual((status, failure), (result.returncode, result.stdout.strip()))

    def test_reading_retained_symbols_preserves_overridden_and_explicit_empty_fields(self) -> None:
        for stem, fields in (("fields", "name,location"), ("emptyFields", "")):
            request = self.request(stem)
            for args in (("--request", "-"), ("--request=-",)):
                with self.subTest(fields=fields, args=args):
                    plan = [
                        fixture(stem + "First", "query", *args),
                        fixture(stem + "Last", *self.NEXT, "--output", "symbols", "--fields", fields),
                    ]
                    result, calls = self.run_recipe(plan, "verdict", *args, stdin=request)
                    self.assertEqual(0, result.returncode, result.stderr)
                    self.assertEqual(request, calls[0]["stdin"])
                    answer = json.loads(result.stdout)
                    rows = answer["items"]
                    self.assertEqual(["exact:v5:first", "exact:v5:second"], [item["ref"] for item in rows])
                    self.assertEqual(["first", "second"] if fields else [None, None], [item["name"] for item in rows])
                    self.assertEqual([bool(fields)] * 2, [bool(item["file"]) for item in rows])

    def test_a_suffix_cannot_claim_to_cover_the_whole_retained_result(self) -> None:
        for case, window in (("rowSuffix", "row_window"), ("evidenceSuffix", "evidence_window")):
            with self.subTest(case=case):
                self.assertEqual(1, canonical(case)[window]["start"])
                args = ("--request", "-")
                result, calls = self.run_recipe([fixture(case, "query", *args)], "verdict", *args,
                                                stdin=self.request(case))
                self.assertEqual(64, result.returncode, result.stderr)
                self.assertEqual({"type": "recipe_rejected", "reason": "VERDICT_REQUIRES_START"},
                                 json.loads(result.stdout))
                self.assertEqual(1, len(calls))

    def test_an_unsupported_paged_presentation_never_silently_switches_to_symbols(self) -> None:
        request = self.directory / "walk.json"
        request.write_text(self.request("traversal"))
        flags = ("--request=" + str(request),)
        result, _ = self.run_recipe([fixture("traversalFirst", "query", *flags)], "verdict", *flags)
        self.assertEqual(64, result.returncode, result.stderr)
        self.assertIn("PAGE_OUTPUT_UNSUPPORTED", result.stdout + result.stderr)

    def test_pack_only_invoker_keeps_its_rule_without_a_direct_caller(self) -> None:
        result, _ = self.run_recipe([fixture("invoker", "query", *self.FLAGS)], "verdict", *self.FLAGS)
        self.assertEqual(0, result.returncode, result.stderr)
        answer = json.loads(result.stdout)
        self.assert_basis(answer, "invoker")
        self.assertEqual(1, answer["verdict"]["total"])
        self.assertEqual(self.attribution("callback-invoker"), answer["items"][0]["connections"][0]["attribution"])

    def test_in_place_and_deferred_proofs_stay_with_their_occurrences(self) -> None:
        proofs = ["callback-in-place-pack-rule", "callback-in-place-compiler-scan",
                  "callback-in-place-binary-contract", "callback-deferred"]
        plan = [fixture("proofs", "query")]
        args = ("verdict", *self.FLAGS[:-1], "--packs", "--output", "occurrences")
        result, _ = self.run_recipe(plan, *args)
        self.assertEqual(0, result.returncode, result.stderr)
        answer = json.loads(result.stdout)
        self.assert_basis(answer, "proofs")
        self.assertEqual([self.attribution(proof) for proof in proofs],
                         [item["relation"]["attribution"] for item in answer["items"]])
        result, _ = self.run_recipe(plan, *args, text=True)
        self.assertIn("callback-in-place (workspace rule acme-flow / flow.once)", result.stdout)
        self.assertIn("callback-in-place (compiler-scan)", result.stdout)
        self.assertIn("callback-in-place (binary-contract)", result.stdout)
        self.assertIn("callback-deferred (compiler evidence)", result.stdout)


    def test_only_an_invoker_and_deferred_evidence_are_preserved_on_a_qualified_occurrence(self) -> None:
        plan = [
            fixture("qualifiedOccurrence", "query", *self.FLAGS, "--output=occurrences", status=10),
            fixture("qualifiedEvidence", *self.NEXT, "--evidence-cursor", "0", "--output", "occurrences", status=10),
        ]
        args = ("verdict", *self.FLAGS, "--output=occurrences")
        result, _ = self.run_recipe(plan, *args)
        self.assertEqual(10, result.returncode, result.stderr)
        projected = json.loads(result.stdout)
        verdict = projected["verdict"]
        self.assert_basis(projected, "qualifiedOccurrence")
        self.assertEqual(("qualified", False, False), (verdict["status"], verdict["exhaustive"], verdict["evidence_complete"]))
        edge = projected["items"][0]["relation"]
        self.assertEqual(self.attribution("callback-invoker"), edge["attribution"])
        self.assertEqual(canonical("qualifiedOccurrence")["items"][0]["relation"]["occurrence"], edge["occurrence"])
        result, _ = self.run_recipe(plan, *args, text=True)
        self.assertEqual(10, result.returncode)
        self.assertIn("Verdict: not complete: status qualified, not exhaustive, evidence incomplete", result.stdout)
        self.assertIn("callback-invoker (workspace rule acme-steps / steps.step)", result.stdout)

    def test_deferred_rows_keep_their_detail_selector_and_leave_evidence_incomplete(self) -> None:
        for ordinal, (first, last) in enumerate((("deferredFirst", "callerLast"), ("callerFirst", "deferredLast"))):
            with self.subTest(ordinal=ordinal):
                plan = [
                    fixture(first, "query", *self.FLAGS),
                    fixture(last, *self.NEXT, "--output", "symbols"),
                ]
                if ordinal == 1:
                    plan.append(fixture("evidenceFinal", "result", "read", "--ref", RESULT,
                                        "--cursor", "2", "--evidence-cursor", "0", "--output", "symbols"))
                result, _ = self.run_recipe(plan, "verdict", *self.FLAGS)
                self.assertEqual(0, result.returncode, result.stderr)
                answer = json.loads(result.stdout)
                self.assertEqual(RESULT, answer["result"])
                row = answer["items"][ordinal]
                self.assertEqual(canonical((first, last)[ordinal])["items"][0], row)
                self.assertEqual("DEFERRED_DETAIL", row["type"])
                self.assertEqual(ordinal, row["detail"]["selector"]["ordinal"])
                self.assertEqual(self.attribution("callback-invoker"),
                                 answer["items"][1 - ordinal]["connections"][0]["attribution"])
                self.assertEqual("complete", answer["verdict"]["status"])
                self.assertFalse(answer["verdict"]["evidence_complete"])
                result, _ = self.run_recipe(plan, "verdict", *self.FLAGS, text=True)
                self.assertIn("Verdict: not complete: status complete, evidence incomplete", result.stdout)
                self.assertIn("DEFERRED_DETAIL", result.stdout)

    def test_a_retained_rejection_keeps_only_the_completion_from_the_question(self) -> None:
        detail = canonical("rejected")["rejection"]["detail"]
        self.assertTrue(detail["evidence"]["preview"])
        plan = [fixture("rejected", "query", *self.FLAGS, status=10)]
        result, _ = self.run_recipe(plan, "verdict", *self.FLAGS)
        self.assertEqual(10, result.returncode, result.stderr)
        projected = json.loads(result.stdout)
        self.assertNotIn("verdict", projected)
        self.assertNotIn("items", projected)
        rejection = projected["document"]["rejection"]["detail"]
        self.assertEqual(detail["cause"], rejection["cause"])
        evidence = rejection["evidence"]
        self.assertNotIn("preview", evidence)
        self.assertEqual("RETAINED", evidence["type"])
        self.assertEqual(RESULT, evidence["result"])
        self.assertEqual({"completion"}, set(evidence["question"]))
        self.assertEqual(detail["evidence"]["question"]["completion"], evidence["question"]["completion"])

    def test_empty_applied_rules_are_distinct_from_the_static_model(self) -> None:
        for name, flags in (("emptyPack", self.FLAGS), ("static", self.FLAGS[:-1])):
            with self.subTest(name=name):
                plan = [fixture(name, "query", *flags)]
                result, _ = self.run_recipe(plan, "verdict", *flags)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assert_basis(json.loads(result.stdout), name)
                result, _ = self.run_recipe(plan, "verdict", *flags, text=True)
                if name == "emptyPack":
                    self.assertIn("Model: COMPILER_RESOLVED_DECLARED_EFFECTS_V1", result.stdout)
                    self.assertIn("Selected pack acme-steps v1", result.stdout)
                    self.assertIn("no rules applied.", result.stdout)
                else:
                    self.assertIn("Model: COMPILER_RESOLVED_STATIC_V1", result.stdout)
                    self.assertNotIn("Selected pack", result.stdout)


class CallSitesTest(KastRecipeCase):
    def test_lines_come_from_kast_and_documentation_links_are_counted_not_listed(self) -> None:
        (self.directory / "a.kt").write_text("fun a() = Unit\ncall()\n * See [call].\n")
        rows = "a.kt|candidate:v5:x|CODE;a.kt|candidate:v5:y|CODE"
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences",
                        "--relation-in", "src", "--retain", "--max-returned-bytes", BUDGET, "--max-results", ROWS,
                        "--jq"],
             "stdout": f'["null result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e",{VERDICT},"{rows}"]'},
            {"prefix": ["source", "read", "--ref", "candidate:v5:x", "--jq"], "stdout": "2"},
            {"prefix": ["source", "read", "--ref", "candidate:v5:y", "--jq"], "stdout": "3"},
        ]
        result, _ = self.run_recipe(plan, "call-sites", "--ref", "exact:v5:A", "--relation-in", "src")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            {"verdict": json.loads(VERDICT), "sites": [{"file": "a.kt", "line": 2, "context": "CODE"}],
             "documentation_links": 1, "import_lines": 0, "callable_references": 0, "labels": 0},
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
             "documentation_links": 0, "import_lines": 0, "callable_references": 1, "labels": 0},
            json.loads(result.stdout),
        )

    def test_labels_are_counted_not_listed(self) -> None:
        # Kast resolves this@asResult to the function, but the label names a receiver; it does not call it.
        (self.directory / "a.kt").write_text("this@asResult.invoke(t)\nasResult()\n")
        rows = "a.kt|candidate:v5:label|LABEL;a.kt|candidate:v5:call|CODE"
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A"], "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]'},
            {"prefix": ["source", "read", "--ref", "candidate:v5:call"], "stdout": "2"},
        ]
        result, _ = self.run_recipe(plan, "call-sites", "--ref", "exact:v5:A")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            {"verdict": json.loads(VERDICT), "sites": [{"file": "a.kt", "line": 2, "context": "CODE"}],
             "documentation_links": 0, "import_lines": 0, "callable_references": 0, "labels": 1},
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
                          "callable_references": 0, "labels": 0,
                          "sites": [{"file": "a.kt", "line": 1, "context": "TYPE"},
                                    {"file": "a.kt", "line": 2, "context": "CODE"}]}, json.loads(result.stdout))

    def test_flags_outside_the_relation_scope_are_refused(self) -> None:
        result, _ = self.run_recipe([], "call-sites", "--ref", "exact:v5:A", "--in", "src")
        self.assertEqual(64, result.returncode)
        self.assertEqual("FLAG_NOT_A_RELATION_SCOPE", json.loads(result.stdout)["reason"])


EMPTY_VERDICT = (
    '{"type":"complete","status":"complete","exhaustive":true,"failures":0,"omissions":0,'
    '"total":0,"excluded_callback_calls":0,"evidence_complete":true}'
)
QUALIFIED_VERDICT = (
    '{"type":"qualified","status":"qualified","exhaustive":false,"failures":1,"omissions":0,'
    '"total":0,"excluded_callback_calls":0,"evidence_complete":true}'
)


class DispatchSitesTest(KastRecipeCase):
    # Declaration rows are "ref|signature|name|file|start", after "kind|" for the subject: the signature variant is "qualified" with the qualified
    # name, a local variant such as LOCAL_FUNCTION with the simple name, or "unavailable". Site rows are
    # "file|candidate|context|target file|target start|owner|start"; a site binds to the target at that file and start.
    # The owner is "type/payload": "declaration/<qualified name>", "local/<enclosing qualified name>/<variant>/<name>",
    # "file/<context>", "unavailable/<cause>" or "none/".
    def plan(self, supers_verdict: str = EMPTY_VERDICT, supers_rows: str = "") -> list[dict]:
        sites = ("src/main/Use.kt|candidate:v5:i|CODE|src/main/Store.kt|10|declaration/demo.viaInterface|;"
                 "src/test/UseTest.kt|candidate:v5:d|CODE|src/main/Disk.kt|20|declaration/demo.testViaDisk|;"
                 "src/main/Use.kt|candidate:v5:imp|IMPORT|src/main/Disk.kt|20|file/IMPORT|")
        return [
            {"prefix": ["query", "--ref", "exact:v5:S", "--fields", "name,signature,location", "--retain"],
             "stdout": f'["null {RESULT}",{VERDICT},["function|exact:v5:S|qualified|demo.Store.save|src/main/Store.kt|10"]]'},
            {"prefix": ["query", "--ref", "exact:v5:S", "--relation", "supers", "--fields", "name,signature,location",
                        "--retain"],
             "stdout": f'["null {RESULT}",{supers_verdict},[{supers_rows}]]'},
            {"prefix": ["query", "--request"],
             "stdout": f'["null {RESULT}",{VERDICT},["exact:v5:D|qualified|demo.DiskStore.save|src/main/Disk.kt|20",'
                       '"exact:v5:F|qualified|demo.FakeStore.save|src/test/Fake.kt|30"]]'},
            {"prefix": ["query", "--request"], "stdout": f'["null {RESULT}",{VERDICT},"{sites}"]'},
            {"prefix": ["source", "read", "--ref", "candidate:v5:i"], "stdout": "2"},
            {"prefix": ["source", "read", "--ref", "candidate:v5:d"], "stdout": "1"},
        ]

    def write_sources(self) -> None:
        for path, text in {"src/main/Use.kt": "package demo\nfun viaInterface(s: Store) = s.save()\n",
                           "src/test/UseTest.kt": "fun testViaDisk() = DiskStore().save()\n"}.items():
            (self.directory / path).parent.mkdir(parents=True, exist_ok=True)
            (self.directory / path).write_text(text)

    def test_each_hop_has_its_own_scope_and_excluded_overrides_are_listed(self) -> None:
        self.write_sources()
        result, calls = self.run_recipe(
            self.plan(), "dispatch-sites", "--ref", "exact:v5:S", "--impl-production-only", "--impl-exclude",
            "*.Fake*", "--site-source-set", "main", "--site-source-set", "test")
        self.assertEqual(0, result.returncode, result.stderr)
        overrides = json.loads(calls[2]["request"])["request"]
        self.assertEqual([{"type": "WALK", "relation": "OVERRIDES",
                           "expansionScope": {"type": "SOURCE_DOMAIN", "sourcePolicy": "PRODUCTION_ONLY",
                                              "generatedSources": "INCLUDE"}},
                          {"type": "DISTINCT_SYMBOLS"}], overrides["steps"])
        self.assertEqual(["exact:v5:S"], overrides["source"]["symbolRefs"])
        sites = json.loads(calls[3]["request"])["request"]
        self.assertEqual(["exact:v5:S", "exact:v5:D"], sites["source"]["symbolRefs"])
        self.assertEqual([{"type": "EXPAND_RELATION", "relation": "REFERENCES",
                           "expansionScope": {"type": "SOURCE_DOMAIN", "sourcePolicy": "PRODUCTION_AND_TEST",
                                              "generatedSources": "INCLUDE", "sourceSets": ["main", "test"]}}],
                         sites["steps"])
        self.assertEqual({
            "complete": True,
            "verdicts": {"supers": json.loads(EMPTY_VERDICT), "overrides": json.loads(VERDICT),
                         "sites": json.loads(VERDICT)},
            "subject": "demo.Store.save",
            "targets": [{"target": "demo.Store.save", "role": "subject", "file": "src/main/Store.kt"},
                        {"target": "demo.DiskStore.save", "role": "override", "file": "src/main/Disk.kt"}],
            "excluded_overrides": [{"target": "demo.FakeStore.save", "file": "src/test/Fake.kt",
                                    "reason": "EXCLUDED"}],
            "sites": [{"file": "src/main/Use.kt", "line": 2, "context": "CODE", "target": "demo.Store.save",
                       "target_role": "subject", "caller": "demo.viaInterface"},
                      {"file": "src/test/UseTest.kt", "line": 1, "context": "CODE", "target": "demo.DiskStore.save",
                       "target_role": "override", "caller": "demo.testViaDisk"}],
            "documentation_links": 0, "import_lines": 1, "callable_references": 0, "labels": 0,
        }, json.loads(result.stdout))

    def test_package_flags_scope_each_hop_by_the_destination_package(self) -> None:
        # A package spans source roots, so it scopes a hop where one --site-in directory cannot.
        self.write_sources()
        result, calls = self.run_recipe(
            self.plan(), "dispatch-sites", "--ref", "exact:v5:S", "--impl-package", "demo",
            "--site-package", "demo.web")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"type": "SOURCE_DOMAIN", "sourcePolicy": "PRODUCTION_AND_TEST",
                          "generatedSources": "INCLUDE", "packageName": "demo"},
                         json.loads(calls[2]["request"])["request"]["steps"][0]["expansionScope"])
        self.assertEqual({"type": "SOURCE_DOMAIN", "sourcePolicy": "PRODUCTION_AND_TEST",
                          "generatedSources": "INCLUDE", "packageName": "demo.web"},
                         json.loads(calls[3]["request"])["request"]["steps"][0]["expansionScope"])

    def test_a_package_that_is_a_path_is_refused_before_kast_runs(self) -> None:
        result, calls = self.run_recipe([], "dispatch-sites", "--ref", "exact:v5:S", "--site-package",
                                        "org/example/web")
        self.assertEqual(64, result.returncode)
        self.assertEqual("PACKAGE_NAME_INVALID", json.loads(result.stdout)["reason"])
        self.assertEqual([], calls)

    def test_supers_become_targets_and_the_workspace_domain_has_no_scope(self) -> None:
        # Selecting an implementation climbs to the declaration it implements; its uses can dispatch here.
        self.write_sources()
        plan = self.plan(supers_rows='"exact:v5:I|qualified|demo.Store.save|src/main/Store.kt|10"')
        plan[0]["stdout"] = f'["null {RESULT}",{VERDICT},["function|exact:v5:S|qualified|demo.DiskStore.save|src/main/Disk.kt|20"]]'
        plan[2]["stdout"] = f'["null {RESULT}",{EMPTY_VERDICT},[]]'
        result, calls = self.run_recipe(plan, "dispatch-sites", "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("expansionScope", calls[2]["request"])
        self.assertNotIn("expansionScope", calls[3]["request"])
        self.assertEqual(["exact:v5:S", "exact:v5:I"], json.loads(calls[3]["request"])["request"]["source"]["symbolRefs"])
        document = json.loads(result.stdout)
        self.assertEqual([{"target": "demo.DiskStore.save", "role": "subject", "file": "src/main/Disk.kt"},
                          {"target": "demo.Store.save", "role": "super", "file": "src/main/Store.kt"}],
                         document["targets"])
        self.assertEqual(["super", "subject"], [site["target_role"] for site in document["sites"]])

    def test_a_qualified_part_leaves_the_answer_incomplete(self) -> None:
        self.write_sources()
        result, _ = self.run_recipe(self.plan(supers_verdict=QUALIFIED_VERDICT), "dispatch-sites", "--ref",
                                    "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertFalse(document["complete"])
        self.assertEqual(json.loads(QUALIFIED_VERDICT), document["verdicts"]["supers"])

    def test_a_local_override_is_a_target_labelled_by_its_signature_variant_and_its_sites_bind_to_it(self) -> None:
        # An override inside an anonymous object is a compiler-resolved declaration without a qualified name.
        self.write_sources()
        local_source = ("fun local() {\n    val store = object : Store {\n        override fun save() = Unit\n    }\n"
                        "    store.save()\n}\n")
        (self.directory / "src/test/LocalTest.kt").write_text(local_source)
        local_start = local_source.index("override fun save")
        call_start = local_source.index("store.save()") + len("store.")
        plan = self.plan()
        plan[2]["stdout"] = (f'["null {RESULT}",{VERDICT},["exact:v5:D|qualified|demo.DiskStore.save|src/main/Disk.kt|20",'
                             f'"exact:v5:L|LOCAL_FUNCTION|save|src/test/LocalTest.kt|{local_start}"]]')
        sites = (f"src/test/LocalTest.kt|candidate:v5:l|CODE|src/test/LocalTest.kt|{local_start}|declaration/demo.local|{call_start}")
        plan[3]["stdout"] = f'["null {RESULT}",{VERDICT},"{sites}"]'
        del plan[4:]
        result, calls = self.run_recipe(plan, "dispatch-sites", "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["exact:v5:S", "exact:v5:D", "exact:v5:L"],
                         json.loads(calls[3]["request"])["request"]["source"]["symbolRefs"])
        document = json.loads(result.stdout)
        label = "local function save at src/test/LocalTest.kt:3"
        self.assertEqual({"target": label, "role": "override", "file": "src/test/LocalTest.kt"}, document["targets"][2])
        self.assertEqual([{"file": "src/test/LocalTest.kt", "line": 5, "context": "CODE", "target": label,
                           "target_role": "override", "caller": "demo.local"}], document["sites"])
        self.assertTrue(document["complete"])

    def test_include_patterns_name_qualified_declarations_so_a_local_override_is_not_included(self) -> None:
        self.write_sources()
        (self.directory / "src/test/LocalTest.kt").write_text("val store = object : Store {\n    override fun save() = Unit\n}\n")
        plan = self.plan()
        plan[2]["stdout"] = (f'["null {RESULT}",{VERDICT},["exact:v5:D|qualified|demo.DiskStore.save|src/main/Disk.kt|20",'
                             '"exact:v5:L|LOCAL_FUNCTION|save|src/test/LocalTest.kt|33"]]')
        result, calls = self.run_recipe(plan, "dispatch-sites", "--ref", "exact:v5:S", "--impl-include", "*.DiskStore.*")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([{"target": "local function save at src/test/LocalTest.kt:2", "file": "src/test/LocalTest.kt",
                           "reason": "NOT_INCLUDED"}], json.loads(result.stdout)["excluded_overrides"])
        self.assertEqual(["exact:v5:S", "exact:v5:D"], json.loads(calls[3]["request"])["request"]["source"]["symbolRefs"])

    def test_a_declaration_without_a_signature_is_still_refused(self) -> None:
        plan = self.plan()[:3]
        plan[2]["stdout"] = f'["null {RESULT}",{VERDICT},["exact:v5:M|unavailable|save|src/main/M.kt|5"]]'
        result, _ = self.run_recipe(plan, "dispatch-sites", "--ref", "exact:v5:S")
        self.assertEqual(64, result.returncode)
        self.assertEqual({"type": "recipe_rejected", "reason": "SIGNATURE_UNAVAILABLE"}, json.loads(result.stdout))

    def test_a_site_bound_to_no_listed_target_is_refused(self) -> None:
        self.write_sources()
        plan = self.plan()
        plan[3]["stdout"] = f'["null {RESULT}",{VERDICT},"src/main/Use.kt|candidate:v5:i|CODE|src/main/Other.kt|10|declaration/demo.x|"]'
        del plan[4:]
        result, _ = self.run_recipe(plan, "dispatch-sites", "--ref", "exact:v5:S")
        self.assertEqual(64, result.returncode)
        self.assertEqual("TARGET_UNRECOGNIZED", json.loads(result.stdout)["reason"])

    def subject_of_kind(self, kind: str) -> subprocess.CompletedProcess:
        """dispatch-sites on a subject of KIND, with no relation read planned: one would fail the fake as unexpected."""
        plan = self.plan()[:1]
        plan[0]["stdout"] = f'["null {RESULT}",{VERDICT},["{kind}|exact:v5:S|qualified|demo.Store|src/main/Store.kt|10"]]'
        result, calls = self.run_recipe(plan, "dispatch-sites", "--ref", "exact:v5:S")
        self.assertEqual(1, len(calls))
        return result

    def test_a_subject_that_cannot_be_overridden_is_refused_before_any_relation_read(self) -> None:
        described = {"classlike": "a class, interface or object", "constructor": "a constructor",
                     "enum-entry": "an enum entry", "type-alias": "a type alias"}
        for kind, words in described.items():
            with self.subTest(kind=kind):
                result = self.subject_of_kind(kind)
                self.assertEqual(64, result.returncode)
                document = json.loads(result.stdout)
                self.assertEqual(("recipe_rejected", "SUBJECT_NOT_OVERRIDABLE", kind),
                                 (document["type"], document["reason"], document["kind"]))
                self.assertIn(f"The subject is {words}.", document["recovery"])

    def test_a_subject_kind_the_recipe_does_not_know_is_refused(self) -> None:
        result = self.subject_of_kind("receiver")
        self.assertEqual(64, result.returncode)
        self.assertEqual({"type": "recipe_rejected", "reason": "SUBJECT_KIND_UNRECOGNIZED"}, json.loads(result.stdout))

    def test_a_property_subject_is_read_like_a_function(self) -> None:
        self.write_sources()
        plan = self.plan()
        plan[0]["stdout"] = plan[0]["stdout"].replace("function|", "property|")
        result, _ = self.run_recipe(plan, "dispatch-sites", "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("demo.Store.save", json.loads(result.stdout)["subject"])

    def site_plan(self, owner: str) -> list[dict]:
        plan = self.plan()
        plan[3]["stdout"] = f'["null {RESULT}",{VERDICT},"src/main/Use.kt|candidate:v5:i|CODE|src/main/Store.kt|10|{owner}|"]'
        del plan[5:]
        return plan

    def test_a_use_owned_by_a_local_declaration_names_its_enclosing_declaration_and_the_local(self) -> None:
        # A val in a function body has no qualified name: the site names the function that contains it, and the val.
        self.write_sources()
        result, _ = self.run_recipe(self.site_plan("local/demo.Holder.run/LOCAL_PROPERTY/held"), "dispatch-sites",
                                    "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([{"file": "src/main/Use.kt", "line": 2, "context": "CODE", "target": "demo.Store.save",
                           "target_role": "subject", "caller": "demo.Holder.run", "local_owner": "local property held"}],
                         json.loads(result.stdout)["sites"])
        for owner, label in (("local/demo.Holder.run/LOCAL_FUNCTION/use", "local function use"),
                             ("local/demo.Holder.run/ANONYMOUS_OBJECT/<anonymous-object>", "anonymous object")):
            result, _ = self.run_recipe(self.site_plan(owner), "dispatch-sites", "--ref", "exact:v5:S")
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(label, json.loads(result.stdout)["sites"][0]["local_owner"])

    def test_a_use_whose_owner_kast_could_not_prove_keeps_kasts_cause(self) -> None:
        self.write_sources()
        result, _ = self.run_recipe(self.site_plan("unavailable/ENCLOSING_DECLARATION_UNAVAILABLE"), "dispatch-sites",
                                    "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        site = json.loads(result.stdout)["sites"][0]
        self.assertEqual("", site["caller"])
        self.assertEqual("ENCLOSING_DECLARATION_UNAVAILABLE", site["owner_unavailable"])

    def test_an_owner_type_or_local_variant_the_recipe_does_not_know_is_refused(self) -> None:
        self.write_sources()
        for owner, reason in (("unrecognized/shared-owned", "OWNER_UNRECOGNIZED"),
                              ("declaration/", "OWNER_UNRECOGNIZED"),
                              ("local//LOCAL_PROPERTY/held", "OWNER_UNRECOGNIZED"),
                              ("local/demo.Holder.run/LOCAL_CLASS/Held", "SIGNATURE_UNRECOGNIZED")):
            # The owner is read before the site's line, so no source read follows.
            result, _ = self.run_recipe(self.site_plan(owner)[:4], "dispatch-sites", "--ref", "exact:v5:S")
            self.assertEqual(64, result.returncode, owner)
            self.assertEqual(reason, json.loads(result.stdout)["reason"], owner)

    def test_unrepresentable_values_and_conflicting_policies_are_refused_before_kast(self) -> None:
        result, _ = self.run_recipe([], "dispatch-sites", "--ref", "exact:v5:S", "--impl-exclude", 'a"b')
        self.assertEqual(64, result.returncode)
        self.assertEqual("VALUE_NOT_REPRESENTABLE", json.loads(result.stdout)["reason"])
        result, _ = self.run_recipe([], "dispatch-sites", "--ref", "exact:v5:S", "--site-production-only",
                                    "--site-tests-only")
        self.assertEqual(64, result.returncode)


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

    def test_a_ref_with_a_digest_segment_is_selected_unchanged(self) -> None:
        # Kast 0.0.5209 issues `exact:v3:PAYLOAD:DIGEST`; the selector once refused the second colon.
        ref = "exact:v3:eyJyb290Ijoi-_x:3fb545b5e546"
        self.discovery["stdout"] = f'["null {RESULT}",{VERDICT},["{ref}"]]'
        sites = {"prefix": ["query", "--ref", ref, "--relation", "references"],
                 "stdout": f'["null {RESULT}",{VERDICT},""]'}
        result, _ = self.run_recipe([self.discovery, sites], "call-sites", "--file", "A File.kt", "--name", "submit")
        self.assertEqual(0, result.returncode, result.stdout)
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

    def test_a_compiler_generated_name_stops_with_the_owning_class_recovery(self) -> None:
        self.discovery["stdout"] = ('{"type":"rejected_document","document":{"status":"rejected","rejection":'
                                    '{"type":"execution-rejected","reason":"discovery-name-compiler-generated"},'
                                    '"next_action":"correct_request"}}')
        self.discovery["status"] = 10
        result, calls = self.run_recipe([self.discovery], "call-sites", "--name", "submit", "--file", "A File.kt")
        self.assertEqual(64, result.returncode, result.stdout)
        rejection = json.loads(result.stdout)
        self.assertEqual(("recipe_rejected", "COMPILER_GENERATED"), (rejection["type"], rejection["reason"]))
        self.assertIn("data class", rejection["explanation"])
        self.assertIn("no source declaration", rejection["explanation"])
        self.assertIn("--kind class", rejection["recovery"])
        self.assertEqual(1, len(calls))

    def test_incomplete_selection_cannot_authorize_a_relation(self) -> None:
        self.discovery["stdout"] = self.discovery["stdout"].replace('"exhaustive":true', '"exhaustive":false')
        result, _ = self.run_recipe([self.discovery], "call-sites", "--name", "submit", "--file", "A File.kt")
        self.assertEqual(64, result.returncode)
        self.assertEqual("SELECTION_INCOMPLETE", json.loads(result.stdout)["reason"])


FIND_FIELDS = ["--fields", "name,signature,location", "--retain"]
VALUE_ROW = "exact:v5:A|demo.value|a.kt|0|15|4|function"


class SiteLineTest(KastRecipeCase):
    def test_an_ascii_prefix_maps_the_offset_without_a_kast_call(self) -> None:
        (self.directory / "a.kt").write_text("fun a() = Unit\n\ncall()\n")
        rows = "a.kt|candidate:v5:x|CODE|16"
        plan = [{"prefix": ["query", "--ref", "exact:v5:A"], "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]'}]
        result, _ = self.run_recipe(plan, "call-sites", "--ref", "exact:v5:A")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([{"file": "a.kt", "line": 3, "context": "CODE"}], json.loads(result.stdout)["sites"])

    def test_a_non_ascii_prefix_maps_by_utf16_units_and_a_short_file_asks_kast(self) -> None:
        # "é" is two UTF-8 bytes and one UTF-16 unit, and "😀" four bytes and two units: offset 15 starts line 2.
        (self.directory / "a.kt").write_text("val s = \"é😀\"\ncall()\n")
        rows = "a.kt|candidate:v5:x|CODE|15;a.kt|candidate:v5:y|CODE|400"
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A"], "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]'},
            {"prefix": ["source", "read", "--ref", "candidate:v5:y"], "stdout": "1"},
        ]
        result, _ = self.run_recipe(plan, "call-sites", "--ref", "exact:v5:A")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            [{"file": "a.kt", "line": 1, "context": "CODE"}, {"file": "a.kt", "line": 2, "context": "CODE"}],
            json.loads(result.stdout)["sites"],
        )


class FindTest(KastRecipeCase):
    def declarations(self, *rows: str) -> dict:
        items = ",".join(f'"{row}"' for row in rows)
        return {"prefix": ["query", "--name", "value", *FIND_FIELDS], "stdout": f'["null {RESULT}",{VERDICT},[{items}]]'}

    def while_query_blocked(
        self,
        plan: list[dict],
        *args: str,
        preview: bool = False,
        terminal: tuple[TextIO, TextIO] | None = None,
    ) -> tuple[str, str]:
        """Release the last query only after reading the first line. Timeout is a deadlock guard."""
        gate = self.directory / "gate"
        os.mkfifo(gate)
        plan[-1]["gate"] = str(gate)
        output = terminal[1] if terminal else subprocess.PIPE
        with open(gate, "r+b", buffering=0) as release, subprocess.Popen(
            ["sh", str(RECIPE), "find", *args], cwd=self.directory, env=self.environment(plan),
            stdin=subprocess.DEVNULL, stdout=output, stderr=output, text=True,
        ) as process:
            stream = terminal[0] if terminal else (process.stderr if preview else process.stdout)
            try:
                ready, _, _ = select.select([stream], [], [], 5)
                first = stream.readline() if ready else ""
            finally:
                release.write(b"+")
                stdout, stderr = process.communicate(timeout=10)
        gate.unlink()
        calls = [json.loads(line) for line in self.log.read_text().splitlines()]
        self.assertEqual(list(range(len(plan))), sorted(call["index"] for call in calls), stderr)
        self.assertEqual(0, process.returncode, stderr)
        self.assertEqual([], list(self.directory.glob("kast-find*")))
        self.assertTrue(first, "No result before the last compiler query was released")
        if terminal:
            self.assertTrue(
                select.select([stream], [], [], 5)[0], "Missing final answer on the terminal"
            )
            return first, stream.readline()
        self.assertEqual("", stderr)
        return first, stdout

    def test_interactive_text_previews_automatically_while_a_pipe_stays_quiet(self) -> None:
        (self.directory / "a.kt").write_text("// value in a comment\n")
        piped, _ = self.run_recipe([self.declarations()], "find", "value", text=True)
        self.assertEqual(0, piped.returncode, piped.stderr)
        self.assertEqual("", piped.stderr)
        master, slave = os.openpty()
        with os.fdopen(master, "r", encoding="utf-8") as reader, os.fdopen(slave, "w") as terminal:
            first, answer = self.while_query_blocked(
                [self.declarations()], "value", terminal=(reader, terminal)
            )
        self.assertEqual("value: text matches only (compiler pending) — a.kt:1\n", first)
        self.assertEqual(piped.stdout.splitlines(keepends=True)[0], answer)

    def test_preview_gives_scoped_text_locations_before_the_compiler_answers(self) -> None:
        (self.directory / "other.kt").write_text("val value = 0")
        (self.directory / "src").mkdir()
        (self.directory / "src/a.kt").write_text("// value private text\n// value\n")
        first, answer = self.while_query_blocked(
            [self.declarations()], "value", "--preview", "--relation-in", "src",
            "--max-sites", "1", "--json",
            preview=True,
        )
        self.assertEqual("value: text matches only (compiler pending) — src/a.kt:1\n", first)
        document = json.loads(answer)
        self.assertFalse(document["complete"])
        self.assertEqual(2, document["text_only_total"])

    def test_preview_shows_the_first_exact_declaration_before_resolving_its_uses(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "client").mkdir()
        first, answer = self.while_query_blocked(
            [self.declarations(VALUE_ROW), self.uses_at("")],
            "value", "--preview", "--relation-in", "client", "--json", preview=True,
        )
        self.assertEqual("value: compiler found a declaration at a.kt:1 (uses pending)\n", first)
        self.assertEqual("a.kt:1", json.loads(answer)["declarations"][0]["at"])

    def test_incomplete_selection_emits_no_declaration_preview(self) -> None:
        incomplete = self.declarations(VALUE_ROW)
        incomplete["stdout"] = incomplete["stdout"].replace(
            '"exhaustive":true', '"exhaustive":false'
        )
        result, _ = self.run_recipe([incomplete], "find", "value", "--preview")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("SELECTION_INCOMPLETE", json.loads(result.stdout)["rejected"])
        self.assertEqual("", result.stderr)

    def test_preview_limits_locations_and_leaves_the_final_answer_unchanged(self) -> None:
        (self.directory / "hits.kt").write_text("// value in a comment\n" * 5)
        (self.directory / "unsafe\x1b.kt").write_text("// value\n")
        plain, _ = self.run_recipe([self.declarations()], "find", "value", "--max-sites", "all")
        self.assertEqual(0, plain.returncode, plain.stderr)
        self.assertEqual("", plain.stderr)
        first, answer = self.while_query_blocked(
            [self.declarations()], "value", "--preview", "--max-sites", "all", "--json",
            preview=True,
        )
        self.assertEqual(
            "value: text matches only (compiler pending) — hits.kt:1, hits.kt:2, hits.kt:3\n", first
        )
        # Parallel search may visit the two files in either order.
        self.assertEqual(json.loads(plain.stdout), json.loads(answer))

    def test_preview_never_announces_absence_or_hides_search_failure(self) -> None:
        empty, _ = self.run_recipe([self.declarations()], "find", "value", "--preview")
        self.assertEqual(0, empty.returncode, empty.stderr)
        self.assertEqual("", empty.stderr)
        failed, _ = self.run_recipe(
            [self.declarations()], "find", "value", "--preview", "--relation-in", "missing"
        )
        self.assertEqual(64, failed.returncode)
        self.assertEqual("TEXT_SEARCH_FAILED", json.loads(failed.stdout)["reason"])
        self.assertEqual("", failed.stderr)
        self.assertEqual([], list(self.directory.glob("kast-find*")))

    def test_prints_the_first_answer_while_the_second_query_is_pending(self) -> None:
        other = {
            "prefix": ["query", "--name", "other", *FIND_FIELDS],
            "stdout": f'["null {RESULT}",{VERDICT},[]]',
        }
        for json_output in (False, True):
            with self.subTest(json=json_output):
                plan = [{**entry, "unordered": True} for entry in [self.declarations(), other]]
                first, rest = self.while_query_blocked(
                    plan, "value", "other", *(["--json"] if json_output else [])
                )
                if json_output:
                    self.assertEqual(
                        ["value", "other"], [json.loads(line)["name"] for line in (first, rest)]
                    )
                else:
                    self.assertTrue(first.startswith("value: complete."))
                    self.assertTrue(rest.startswith("other: complete."))

    def test_a_documented_declaration_accounts_for_its_identifier_only(self) -> None:
        prefix = '/** value \U0001f600 */\n@Suppress("value")\nfun '
        source = prefix + 'value() =\n    "value"\n'
        (self.directory / "a.kt").write_text(source.replace("\n", "\r\n"))
        offset = len(prefix.encode("utf-16-le")) // 2
        end = len(source.rstrip().encode("utf-16-le")) // 2
        row = f"exact:v5:A|demo.value|a.kt|0|{end}|{offset}|function"
        last = {"prefix": ["source", "read", "--ref", "exact:v5:A"], "stdout": "[1,4]"}
        result, _ = self.run_recipe([self.declarations(row), last, self.uses_at("")],
                                    "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        answer = json.loads(result.stdout)
        self.assertEqual("a.kt:1-4", answer["declarations"][0]["at"])
        self.assertEqual({"a.kt": ["1: /** value \U0001f600 */", '2: @Suppress("value")', '4: "value"']},
                         answer["text_only"])

    def test_name_offsets_ignore_a_leading_bom_and_count_normalized_utf16_lines(self) -> None:
        for prefix, bom, newline in (("package demo\n\n", "\ufeff", "\n"),
                                     ("package demo\n\n", "", "\r\n"),
                                     ("package demo\n// \U0001f600\n", "\ufeff", "\r\n")):
            with self.subTest(prefix=prefix, bom=bom, newline=newline):
                source = prefix + "fun value() = 1\n"
                (self.directory / "a.kt").write_bytes((bom + source.replace("\n", newline)).encode())
                start = len(prefix.encode("utf-16-le")) // 2
                row = f"exact:v5:A|demo.value|a.kt|{start}|{start + 15}|{start + 4}|function"
                line = {"prefix": ["source", "read", "--ref", "exact:v5:A"], "stdout": "[3,3]"}
                result, _ = self.run_recipe([self.declarations(row), line, self.uses_at("")],
                                            "find", "value", "--fields", "lines")
                self.assertEqual(0, result.returncode, result.stderr)
                answer = json.loads(result.stdout)
                self.assertEqual("a.kt:3", answer["declarations"][0]["at"])
                self.assertEqual(0, answer["text_only_total"])

    def test_ascii_spans_count_the_last_character_before_the_end_even_without_a_final_newline(self) -> None:
        for ending in ("\n", ""):
            with self.subTest(ending=ending):
                prefix, body = "// prefix\n\n", "fun value() =\n    1" + ending
                suffix = "// café after the range\n" if ending else ""
                (self.directory / "a.kt").write_text(prefix + body + suffix)
                start = len(prefix)
                row = f"exact:v5:A|demo.value|a.kt|{start}|{start + len(body)}|{start + 4}|function"
                result, _ = self.run_recipe([self.declarations(row), self.uses_at("")], "find", "value")
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual("a.kt:3-4", json.loads(result.stdout)["declarations"][0]["at"])

    def test_short_prefix_uses_one_admitted_range_and_preserves_its_failures(self) -> None:
        (self.directory / "a.kt").write_text("fun value")
        bounds = {"prefix": ["source", "read", "--ref", "exact:v5:A"], "stdout": "[2,5]"}
        result, calls = self.run_recipe([self.declarations(VALUE_ROW), bounds, self.uses_at("")], "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("a.kt:2-5", json.loads(result.stdout)["declarations"][0]["at"])
        projection = calls[1]["argv"][calls[1]["argv"].index("--jq") + 1]
        self.assertIn("startInclusive", projection)
        self.assertIn("endInclusive", projection)
        for output in ("", "not a range", "[4,null]", "[3,2]", "[0,5]", "[2,4,6]"):
            with self.subTest(output=output):
                invalid = {**bounds, "stdout": output}
                result, _ = self.run_recipe([self.declarations(VALUE_ROW), invalid], "find", "value")
                self.assertEqual((64, "LINE_UNAVAILABLE"), (result.returncode, json.loads(result.stdout)["reason"]))
        failure = {**bounds, "stdout": '{"type":"lost"}', "status": 4}
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), failure], "find", "value")
        self.assertEqual((4, failure["stdout"]), (result.returncode, result.stdout.strip()))

    def test_a_single_file_scope_keeps_the_path_for_each_text_match(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n// value\n")
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), self.uses_at("")],
                                    "find", "value", "--relation-in", "a.kt", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"a.kt": ["2: // value"]}, json.loads(result.stdout)["text_only"])

    def test_a_declaration_and_a_string_on_the_same_line_leave_the_text_match(self) -> None:
        (self.directory / "a.kt").write_text('fun value() = "value"\n')
        row = "exact:v5:A|demo.value|a.kt|0|21|4|function"
        result, _ = self.run_recipe([self.declarations(row), self.uses_at("")], "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"a.kt": ['1: fun value() = "value"']}, json.loads(result.stdout)["text_only"])

    def test_a_missing_identifier_does_not_hide_an_unresolved_word(self) -> None:
        (self.directory / "a.kt").write_text('val x = "value"\n')
        row = "exact:v5:A|demo.value|a.kt|0|15||property"
        result, _ = self.run_recipe([self.declarations(row), self.uses_at("")], "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"a.kt": ['1: val x = "value"']}, json.loads(result.stdout)["text_only"])

    def test_a_java_class_accounts_for_its_own_constructors_across_pages(self) -> None:
        source = (
            '/** Widget */\n@Deprecated\npublic class Widget {\n'
            '    public Widget() {}\n    public Widget(int n) {}\n'
            '    String label = "Widget";\n}\n'
            'class Outer { class Widget { Widget() {} } }\n'
        )
        (self.directory / "Widget.java").write_text(source)
        location = canonical("widget")["items"][0]["location"]
        self.assertEqual(source.index("Widget {"), location["nameOffset"])
        self.assertEqual(source.index("\n}") + 2, location["range"]["endExclusive"])
        plan = [
            fixture("widget", "query", "--name", "Widget", *FIND_FIELDS),
            fixture("constructorsFirst", "query", "--all", "--in", "Widget.java", "--kind", "constructor",
                    "--fields", "signature,location"),
            fixture("constructorsLast", "result", "read", "--ref", RESULT, "--cursor", "1",
                    "--output", "symbols", "--fields", "signature,location"),
            self.uses_at(""),
        ]
        result, calls = self.run_recipe(plan, "find", "Widget", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        for call in calls[:3]:
            argv = call["argv"]
            self.assertIn(".location.nameOffset", argv[argv.index("--jq") + 1])
        document = json.loads(result.stdout)
        self.assertTrue(document["complete"])
        self.assertEqual(1, len(document["declarations"]))
        self.assertEqual("Widget.java:1-7", document["declarations"][0]["at"])
        self.assertEqual({"Widget.java": ["1: /** Widget */", '6: String label = "Widget";',
                                          "8: class Outer { class Widget { Widget() {} } }"]},
                         document["text_only"])

    def test_an_incomplete_constructor_query_keeps_the_class_and_the_unaccounted_word(self) -> None:
        source = "class Widget {\n    Widget() {}\n}\n"
        (self.directory / "Widget.java").write_text(source)
        row = f"exact:v5:A|demo.Widget|Widget.java|0|{len(source.rstrip())}|6|classlike"
        declaration = {"prefix": ["query", "--name", "Widget", *FIND_FIELDS],
                       "stdout": f'["null {RESULT}",{VERDICT},["{row}"]]'}
        for status, reply, reason in (
            (10, f'["null {RESULT}",{QUALIFIED_VERDICT},[]]', "CONSTRUCTOR_SELECTION_INCOMPLETE"),
            (124, f'["null {RESULT}",{QUALIFIED_VERDICT},[]]', "CONSTRUCTOR_SELECTION_INCOMPLETE"),
            (10, '{"document":{"rejection":{"type":"COMPLETION_UNPROVEN"}}}', "COMPLETION_UNPROVEN"),
            (10, '{"type":"rejected_document","document":{"status":"rejected","rejection":{"type":"execution-rejected",'
             '"reason":"discovery-directory-outside-source-roots"}}}',
             "execution-rejected/discovery-directory-outside-source-roots"),
            (10, '{"type":"rejected_document","document":{"status":"rejected","rejection":{"type":"source-rejected",'
             '"kind":"constructor","reason":"unsupported-declaration-kind"}}}',
             "source-rejected/unsupported-declaration-kind"),
        ):
            with self.subTest(status=status, reason=reason):
                inventory = {"prefix": ["query", "--all", "--in", "Widget.java", "--kind", "constructor"],
                             "stdout": reply, "status": status}
                result, _ = self.run_recipe([declaration, inventory, self.uses_at("")],
                                            "find", "Widget", "--fields", "lines")
                self.assertEqual(0, result.returncode, result.stderr)
                answer = json.loads(result.stdout)
                self.assertFalse(answer["complete"])
                self.assertEqual(reason, answer["rejected"])
                self.assertEqual("demo.Widget", answer["declarations"][0]["declaration"])
                self.assertEqual({"Widget.java": ["2: Widget() {}"]}, answer["text_only"])

        other = '{"type":"rejected_document","document":{"status":"rejected","rejection":{"type":"unknown-failure"}}}'
        inventory = {"prefix": ["query", "--all", "--in", "Widget.java", "--kind", "constructor"],
                     "stdout": other, "status": 10}
        result, _ = self.run_recipe([declaration, inventory], "find", "Widget")
        self.assertEqual((10, other), (result.returncode, result.stdout.strip()))

    def test_locals_are_searched_only_on_request_and_the_answer_says_which(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},""]'}
        declared = VALUE_ROW
        result, _ = self.run_recipe([self.declarations(declared), uses], "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("exclude", json.loads(result.stdout)["locals"])
        with_locals = {"prefix": ["query", "--name", "value", "--locals", *FIND_FIELDS],
                       "stdout": f'["null {RESULT}",{VERDICT},["{declared}"]]'}
        result, _ = self.run_recipe([with_locals, uses], "find", "value", "--locals")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("include", json.loads(result.stdout)["locals"])

    def test_listed_lines_keep_quotes_backslashes_and_tabs_and_drop_control_characters(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text('\tval x = value() + "a\\b"\t\x01\nval s = "value\\"\tok\n')
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},"b.kt|candidate:v5:c|CODE|9"]'}
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                    "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual({"b.kt": ['1: val x = value() + "a\\b"\t']}, document["declarations"][0]["sites"])
        self.assertEqual({"b.kt": ['2: val s = "value\\"\tok']}, document["text_only"])

    def uses_at(self, source: str, *markers: str) -> dict:
        """References of exact:v5:A in b.kt, one at the name inside the single occurrence of each marker."""
        rows = []
        for marker in markers:
            self.assertEqual(1, source.count(marker), marker)
            before = source[:source.index(marker) + marker.index("value")]
            # Kast reports offsets in UTF-16 units.
            rows.append(f"b.kt|candidate:v5:c|CODE|{len(before.encode('utf-16-le')) // 2}")
        return {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},"{";".join(rows)}"]'}

    def text_only(self, source: str, *markers: str) -> dict:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text(source)
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), self.uses_at(source, *markers)],
                                    "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)["text_only"]

    def find_lines(self, rows: list[str], *arguments: str) -> dict:
        """The first declaration of find for uses of exact:v5:A that Kast returns as ROWS, in that order."""
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        lines = "".join(f"val v{number} = value()\n" for number in range(1, 13))
        (self.directory / "b.kt").write_text(lines)
        (self.directory / "c.kt").write_text(lines)
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},"{";".join(rows)}"]'}
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                    "find", "value", "--fields", "lines", *arguments)
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)["declarations"][0]

    @staticmethod
    def use_on(file: str, line: int) -> str:
        """A use of value() on LINE of FILE; lines 1 to 9 are 17 characters and later lines 18."""
        start = sum(17 if number < 10 else 18 for number in range(1, line))
        return f"{file}|candidate:v5:c|CODE|{start + (9 if line < 10 else 10)}"

    def test_lines_of_a_file_are_ascending_whatever_order_kast_returns(self) -> None:
        rows = [self.use_on("c.kt", 3), self.use_on("b.kt", 11), self.use_on("b.kt", 2), self.use_on("c.kt", 1),
                self.use_on("b.kt", 7)]
        expected = {"b.kt": ["2: val v2 = value()", "7: val v7 = value()", "11: val v11 = value()"],
                    "c.kt": ["1: val v1 = value()", "3: val v3 = value()"]}
        self.assertEqual(expected, self.find_lines(rows)["sites"])
        # The same uses on other page boundaries arrive in another order and list the same.
        declaration = self.find_lines(list(reversed(rows)))
        self.assertEqual(expected, declaration["sites"])
        self.assertEqual(list(expected), list(declaration["sites"]))

    def test_max_sites_keeps_the_first_entries_of_the_listed_order(self) -> None:
        rows = [self.use_on("c.kt", 3), self.use_on("b.kt", 11), self.use_on("b.kt", 2), self.use_on("c.kt", 1),
                self.use_on("b.kt", 7)]
        declaration = self.find_lines(rows, "--max-sites", "2")
        self.assertEqual({"b.kt": ["2: val v2 = value()", "7: val v7 = value()"]}, declaration["sites"])
        self.assertEqual(5, declaration["sites_total"])

    def test_a_resolved_use_does_not_account_for_another_occurrence_on_its_line(self) -> None:
        source = "val x = value() + other.value\nval y = value()\n"
        # Kast resolved the first name on line 1 only: the second occurrence there is still unresolved text.
        self.assertEqual({"b.kt": ["1: val x = value() + other.value"]},
                         self.text_only(source, "value() + other", "y = value()"))

    def test_a_line_whose_every_occurrence_is_resolved_is_not_listed(self) -> None:
        source = "val x = value() + other.value\n// value\n"
        self.assertEqual({"b.kt": ["2: // value"]}, self.text_only(source, "value() + other", "other.value"))

    def test_an_occurrence_after_text_outside_ascii_keeps_its_position(self) -> None:
        # Kast counts UTF-16 units: the accented letter is one and the emoji is two, in two and four bytes.
        source = 'val x = "\u00e9\U0001f600" + value() + other.value\n'
        self.assertEqual({}, self.text_only(source, "value() + other", "other.value"))
        self.assertEqual({"b.kt": ['1: val x = "\u00e9\U0001f600" + value() + other.value']},
                         self.text_only(source, "value() + other"))

    def test_a_name_inside_a_longer_word_is_not_an_occurrence(self) -> None:
        source = "val x = value() + valueOf + my_value\n"
        self.assertEqual({}, self.text_only(source, "value() + valueOf"))

    def test_resolved_uses_come_first_and_text_lists_only_what_kast_did_not_resolve(self) -> None:
        (self.directory / "a.kt").write_text("package demo\nfun value() =\n    1\n")
        (self.directory / "b.kt").write_text('val x = value()\n// value is documented here\nval s = "value"\n')
        (self.directory / "notes.md").write_text("value\n")
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},"b.kt|candidate:v5:c|CODE|8"]'}
        # The declaration spans offsets 13 to 32: "fun value() =" on line 2 through "1" on line 3.
        plan = [self.declarations("exact:v5:A|demo.value|a.kt|13|32|17|function"), uses]
        result, _ = self.run_recipe(plan, "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        # The default answer is short: each declaration's span and the files that use it, with counts, and the
        # files of unresolved text matches, with counts.
        self.assertEqual(
            {"name": "value", "complete": True, "locals": "exclude",
             "declarations": [{"declaration": "demo.value", "at": "a.kt:2-3", "complete": True, "sites_total": 1,
                               "sites": {"b.kt": 1}}],
             "text_only_total": 2,
             "text_only": {"b.kt": 2}},
            json.loads(result.stdout),
        )
        result, _ = self.run_recipe(plan, "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual({"b.kt": ["1: val x = value()"]}, document["declarations"][0]["sites"])
        self.assertEqual({"b.kt": ["2: // value is documented here", '3: val s = "value"']}, document["text_only"])

    def test_several_names_print_one_line_each_and_a_refusal_leaves_the_others(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        empty = {"prefix": ["query", "--name", "other", *FIND_FIELDS], "stdout": f'["null {RESULT}",{VERDICT},[]]'}
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},""]'}
        # The names run concurrently, so their calls may interleave; the answers still print in the order given.
        plan = [{**entry, "unordered": True} for entry in [self.declarations(VALUE_ROW), uses, empty]]
        result, _ = self.run_recipe(plan, "find", "value", "a.b", "other")
        self.assertEqual(64, result.returncode, result.stderr)
        lines = [json.loads(line) for line in result.stdout.splitlines()]
        self.assertEqual(["value", None, "other"], [line.get("name") for line in lines])
        self.assertEqual("NAME_INVALID", lines[1]["reason"])
        self.assertEqual((True, []), (lines[2]["complete"], lines[2]["declarations"]))

    def test_a_non_ascii_declaration_asks_kast_for_its_last_line(self) -> None:
        # "é" is two UTF-8 bytes and one UTF-16 unit, so byte arithmetic would misplace the end.
        (self.directory / "a.kt").write_text('fun value() =\n    "é"\n')
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references"],
                "stdout": f'["null {RESULT}",{VERDICT},""]'}
        last = {"prefix": ["source", "read", "--ref", "exact:v5:A"], "stdout": "[1,2]"}
        result, _ = self.run_recipe([self.declarations("exact:v5:A|demo.value|a.kt|0|21|4|function"), last, uses],
                                    "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("a.kt:1-2", json.loads(result.stdout)["declarations"][0]["at"])

    def test_requested_fields_add_ref_verdict_counts_and_lines(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text("import demo.value\nval x = value()\n// value here\n")
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},"b.kt|candidate:v5:i|IMPORT|12;b.kt|candidate:v5:c|CODE|26"]'}
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                    "find", "value", "--fields", "ref,verdict,counts,lines")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        declaration = document["declarations"][0]
        self.assertEqual({"b.kt": ["2: val x = value()"]}, declaration["sites"])
        self.assertEqual("exact:v5:A", declaration["ref"])
        self.assertEqual("complete", declaration["verdict"]["status"])
        self.assertEqual((0, 1, 0), (declaration["documentation_links"], declaration["import_lines"],
                                     declaration["callable_references"]))
        self.assertEqual({"b.kt": ["3: // value here"]}, document["text_only"])

    def test_max_sites_caps_each_list_and_counts_every_entry(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text("value()\nvalue()\nvalue()\n")
        (self.directory / "c.kt").write_text("// value\n// value\n")
        rows = ";".join(f"b.kt|candidate:v5:{index}|CODE|{index * 8}" for index in range(3))
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]'}
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                    "find", "value", "--max-sites", "1", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual((3, {"b.kt": ["1: value()"]}), (document["declarations"][0]["sites_total"],
                                                         document["declarations"][0]["sites"]))
        self.assertEqual((2, {"c.kt": ["1: // value"]}), (document["text_only_total"], document["text_only"]))

    def test_a_test_source_file_shows_only_its_count_unless_tests_are_requested(self) -> None:
        test_dir = self.directory / "m" / "src" / "integrationTest" / "kotlin"
        test_dir.mkdir(parents=True)
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (test_dir / "T.kt").write_text("value()\nvalue()\n// value\n")
        (self.directory / "b.kt").write_text("value()\n")
        # A directory named like a source set outside src/ is production code.
        (self.directory / "test").mkdir()
        (self.directory / "test" / "c.kt").write_text("// value\n")
        test_file = "m/src/integrationTest/kotlin/T.kt"
        rows = f"{test_file}|candidate:v5:0|CODE|0;b.kt|candidate:v5:1|CODE|0;{test_file}|candidate:v5:2|CODE|8"
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]'}
        plan = [self.declarations(VALUE_ROW), uses]
        result, _ = self.run_recipe(plan, "find", "value", "--max-sites", "2", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        # Even with lines, the test file is one entry under the cap; each of its lines still counts.
        self.assertEqual((3, {test_file: 2, "b.kt": ["1: value()"]}),
                         (document["declarations"][0]["sites_total"], document["declarations"][0]["sites"]))
        self.assertEqual((2, {test_file: 1, "test/c.kt": ["1: // value"]}),
                         (document["text_only_total"], document["text_only"]))
        # The tests field lists test lines as well.
        result, _ = self.run_recipe(plan, "find", "value", "--fields", "tests")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual({test_file: ["1: value()", "2: value()"], "b.kt": ["1: value()"]},
                         document["declarations"][0]["sites"])
        self.assertEqual([test_file, "test/c.kt"], sorted(document["text_only"]))

    def test_relation_scope_reaches_kast_and_the_text_search(self) -> None:
        (self.directory / "src").mkdir()
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "src" / "b.kt").write_text("val x = value\n")
        (self.directory / "c.kt").write_text("val y = value\n")
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences",
                           "--relation-in", "src"], "stdout": f'["null {RESULT}",{VERDICT},""]'}
        result, calls = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                        "find", "value", "--relation-in", "src")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"src/b.kt": 1}, json.loads(result.stdout)["text_only"])

    def test_too_many_declarations_lists_the_first_candidates_by_file_without_relation_calls(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\nval value = 2\n")
        (self.directory / "b.kt").write_text("fun value() = 3\n")
        rows = [VALUE_ROW, "exact:v5:B|demo.Other.value|a.kt|16|29|20|property"]
        rows += [f"exact:v5:C{index}|demo.C{index}.value|b.kt|0|15|4|function" for index in range(25)]
        result, calls = self.run_recipe([self.declarations(*rows)], "find", "value", "--max-declarations", "1")
        self.assertEqual(64, result.returncode)
        rejection = json.loads(result.stdout)
        self.assertEqual(("TOO_MANY_DECLARATIONS", "value", 27),
                         (rejection["reason"], rejection["name"], rejection["total"]))
        # Twenty candidates show; the total counts all 27.
        self.assertEqual(["1: demo.value", "2: demo.Other.value"], rejection["candidates"]["a.kt"])
        self.assertEqual(18, len(rejection["candidates"]["b.kt"]))
        self.assertEqual(1, len(calls))

    def test_no_declaration_with_text_matches_is_not_complete(self) -> None:
        (self.directory / "A.java").write_text("class A { int value; }\n")
        result, _ = self.run_recipe([self.declarations()], "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertFalse(document["complete"])
        self.assertEqual({"A.java": ["1: class A { int value; }"]}, document["text_only"])

    def test_a_rejected_or_incomplete_search_names_its_reason_and_lists_the_text(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text("val x = value()\n")
        incomplete = self.declarations(VALUE_ROW)
        incomplete["stdout"] = incomplete["stdout"].replace('"exhaustive":true', '"exhaustive":false')
        kast_rejection = (
            '{"type":"rejected_document","document":{"status":"rejected","rejection":{"type":"COMPLETION_UNPROVEN",'
            '"detail":{"originalCoverage":{"limitations":["DISCOVERY_INCOMPLETE","SCOPE_PARTIAL"]}}}}}'
        )
        rejected = {"prefix": ["query", "--name", "value"], "stdout": kast_rejection, "status": 1}
        for plan, reason in (([incomplete], "SELECTION_INCOMPLETE"),
                             ([rejected], "COMPLETION_UNPROVEN:DISCOVERY_INCOMPLETE+SCOPE_PARTIAL")):
            result, _ = self.run_recipe(plan, "find", "value")
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(
                {"name": "value", "complete": False, "rejected": reason, "locals": "exclude", "declarations": [], "text_only_total": 2,
                 "text_only": {"a.kt": ["1: fun value() = 1"], "b.kt": ["1: val x = value()"]}},
                json.loads(result.stdout),
            )
        # A rejected use list marks its declaration and leaves the text lines of that use unresolved.
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references"], "stdout": kast_rejection,
                "status": 1}
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses], "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual((False, [{"declaration": "demo.value", "at": "a.kt:1", "complete": False,
                                   "rejected": "COMPLETION_UNPROVEN:DISCOVERY_INCOMPLETE+SCOPE_PARTIAL"}]),
                         (document["complete"], document["declarations"]))
        self.assertEqual({"b.kt": 1}, document["text_only"])
        # A document that names no rejection prints whole with its status.
        unknown = {"prefix": ["query", "--name", "value"], "stdout": '{"type":"other"}', "status": 3}
        result, _ = self.run_recipe([unknown], "find", "value")
        self.assertEqual((3, '{"type":"other"}'), (result.returncode, result.stdout.strip()))

    def test_unrecognized_reference_failures_keep_the_child_status_and_output(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        reference = self.uses_at("")
        for status, output in ((3, '{"type":"other"}'), (4, ""), (10, reference["stdout"])):
            with self.subTest(status=status):
                failed = {**reference, "stdout": output, "status": status}
                result, _ = self.run_recipe([self.declarations(VALUE_ROW), failed], "find", "value")
                self.assertEqual((status, output), (result.returncode, result.stdout.rstrip("\n")), result.stderr)

    def test_reference_continuation_failure_survives_a_successful_second_name(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        first = {**self.uses_at(""), "stdout": f'["1 {RESULT}",{VERDICT},"a.kt|candidate:v5:c|IMPORT"]'}
        failed = {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "1"],
                  "stdout": '{"type":"unavailable"}', "status": 4}
        other = {"prefix": ["query", "--name", "other", *FIND_FIELDS], "stdout": f'["null {RESULT}",{VERDICT},[]]'}
        plan = [{**step, "unordered": True} for step in [self.declarations(VALUE_ROW), first, failed, other]]
        result, _ = self.run_recipe(plan, "find", "value", "other")
        self.assertEqual(4, result.returncode, result.stderr)
        failure, success = result.stdout.splitlines()
        self.assertEqual(failed["stdout"], failure)
        self.assertEqual("other", json.loads(success)["name"])
        self.assertTrue(json.loads(success)["complete"])

    def test_invalid_fields_are_refused_before_per_name_work_can_start(self) -> None:
        # Refuse only the per-name workspace, allowing the ordered answer directory. This also
        # prevents a race from being the only way to observe a search started before validation.
        mktemp = self.directory / "mktemp"
        original = shutil.which("mktemp")
        if original is None:
            self.fail("mktemp is required by the recipe")
        mktemp.write_text(
            '#!/bin/sh\ncase "$*" in *"/kast-find."*) exit 73 ;; esac\n'
            f'exec {shlex.quote(original)} "$@"\n'
        )
        mktemp.chmod(0o700)
        with patch.dict(os.environ, PATH=f"{self.directory}{os.pathsep}{os.environ['PATH']}"):
            result, _ = self.run_recipe([], "find", "value", "--fields", "unknown")
        self.assertEqual((64, "FIELD_UNKNOWN"), (result.returncode, json.loads(result.stdout)["reason"]))

    def test_invalid_input_is_refused(self) -> None:
        for arguments, reason in ((("a.b",), "NAME_INVALID"),
                                  (("value", "--max-declarations", "0"), "MAX_DECLARATIONS_INVALID"),
                                  (("value", "--max-sites", "none"), "MAX_SITES_INVALID"),
                                  (("value", "--fields", "ref,text"), "FIELD_UNKNOWN")):
            result, _ = self.run_recipe([], "find", *arguments)
            self.assertEqual((64, reason), (result.returncode, json.loads(result.stdout)["reason"]))


class AffectedTest(KastRecipeCase):
    """A changed line maps to its declaration, whose uses are split into production and test files."""

    SOURCE = "fun a() {\n    call()\n}\nfun b() = 1\n"
    CHANGED = SOURCE.replace("call()", "call() // changed")
    # Kast reports offsets in the changed file.
    A_END = CHANGED.index("}\n") + 1
    B_START = CHANGED.index("fun b")
    LISTED = ('["null RESULT",VERDICT,["exact:v5:A|function|0|' + str(A_END) + '|a",'
              '"exact:v5:B|function|' + str(B_START) + '|' + str(B_START + len("fun b() = 1")) + '|b"]]')

    def commit_and_change(self) -> None:
        for path, text in {"src/main/a.kt": self.SOURCE, "src/main/Use.kt": "a()\n",
                           "src/test/UseTest.kt": "\na()\n"}.items():
            (self.directory / path).parent.mkdir(parents=True, exist_ok=True)
            (self.directory / path).write_text(text)
        git = ["git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false"]
        for command in (["init", "-q"], ["add", "src"], ["commit", "-q", "-m", "base"]):
            subprocess.run([*git, *command], cwd=self.directory, check=True, capture_output=True)
        (self.directory / "src/main/a.kt").write_text(self.CHANGED)

    def uses(self) -> dict:
        rows = "src/main/Use.kt|candidate:v5:u|CODE|0;src/test/UseTest.kt|candidate:v5:t|CODE|1"
        return {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references"],
                "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]'}

    maxDiff = None

    def run_affected(self, plan: list[dict]) -> dict:
        # git is the one real effect here; the scripted kast still rejects any call outside the plan.
        result, _ = self.run_recipe(plan, "affected", "--base", "HEAD")
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)

    def test_a_changed_line_lists_the_uses_of_its_declaration(self) -> None:
        self.commit_and_change()
        listed = self.LISTED.replace("RESULT", RESULT).replace("VERDICT", VERDICT)
        document = self.run_affected([{"prefix": ["query", "--all", "--in", "src/main/a.kt"], "stdout": listed},
                                      self.uses()])
        self.assertEqual(
            {"type": "affected", "base": "HEAD", "complete": True, "incomplete": [],
             "changed": [{"name": "a", "kind": "function", "file": "src/main/a.kt", "first": 1, "last": 3,
                          "complete": True, "production": ["src/main/Use.kt:1"], "tests": ["src/test/UseTest.kt:2"],
                          "uses_in_diff": 0, "verdict": json.loads(VERDICT), "rejection": None}],
             "unmapped_lines": 0, "deleted_files": [], "untracked_sources": [], "scripts_outside_source_roots": [],
             "request": "Check every use listed in changed against the diff. Report each use that the diff breaks "
                        "as its own finding, at that use's file and line."},
            document,
        )

    def test_a_callable_reference_is_a_listed_use(self) -> None:
        # items.any(helper::a) passes a as a value; a changed signature of a breaks it like a call.
        self.commit_and_change()
        listed = self.LISTED.replace("RESULT", RESULT).replace("VERDICT", VERDICT)
        rows = "src/main/Use.kt|candidate:v5:u|CALLABLE_REFERENCE|0;src/test/UseTest.kt|candidate:v5:t|CODE|1"
        document = self.run_affected([
            {"prefix": ["query", "--all", "--in", "src/main/a.kt"], "stdout": listed},
            {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references"],
             "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]'},
        ])
        [entry] = document["changed"]
        self.assertEqual((True, ["src/main/Use.kt:1"], ["src/test/UseTest.kt:2"]),
                         (entry["complete"], entry["production"], entry["tests"]))

    def commit_source(self, base: str, changed: str) -> None:
        """Commit src/main/a.kt as base and leave it changed; uses live in files the diff leaves alone."""
        for path, text in {"src/main/a.kt": base, "src/main/Use.kt": "use()\n"}.items():
            (self.directory / path).parent.mkdir(parents=True, exist_ok=True)
            (self.directory / path).write_text(text)
        git = ["git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false"]
        for command in (["init", "-q"], ["add", "src"], ["commit", "-q", "-m", "base"]):
            subprocess.run([*git, *command], cwd=self.directory, check=True, capture_output=True)
        (self.directory / "src/main/a.kt").write_text(changed)

    @staticmethod
    def row(ref: str, kind: str, text: str, declaration: str, name: str) -> str:
        start = text.index(declaration)
        return f"{ref}|{kind}|{start}|{start + len(declaration)}|{name}"

    def listing(self, *rows: str) -> dict:
        return {"prefix": ["query", "--all", "--in", "src/main/a.kt", "--kind", "class", "--kind", "constructor",
                           "--kind", "enum-entry", "--kind", "function", "--kind", "property", "--kind", "type-alias"],
                "stdout": f'["null {RESULT}",{VERDICT},[' + ",".join(f'"{row}"' for row in rows) + "]]"}

    @staticmethod
    def references(ref: str, rows: str = "") -> dict:
        return {"prefix": ["query", "--ref", ref, "--relation", "references"],
                "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]', "unordered": True}

    def test_a_new_constructor_property_also_lists_the_calls_of_its_constructor(self) -> None:
        # A positional Java call breaks when a parameter is added, even one with a default.
        base = "class P(\n    val a: Int,\n)\n"
        changed = "class P(\n    val a: Int,\n    val b: Boolean = false,\n)\n"
        self.commit_source(base, changed)
        document = self.run_affected([
            self.listing(self.row("exact:v5:C", "classlike", changed, changed, "P"),
                         self.row("exact:v5:K", "constructor", changed, changed[changed.index("("):-1], "P"),
                         self.row("exact:v5:A", "property", changed, "val a: Int", "a"),
                         self.row("exact:v5:B", "property", changed, "val b: Boolean = false", "b")),
            self.references("exact:v5:B"),
            self.references("exact:v5:K", "src/main/Use.kt|candidate:v5:u|CODE|0"),
        ])
        self.assertEqual(
            [("b", "property", 3, 3, []), ("P", "constructor", 1, 4, ["src/main/Use.kt:1"])],
            [(e["name"], e["kind"], e["first"], e["last"], e["production"]) for e in document["changed"]],
        )
        self.assertTrue(document["complete"])

    def test_an_inserted_blank_line_changes_no_declaration(self) -> None:
        base = "class C {\n    fun f() = 1\n}\n"
        changed = "class C {\n    fun f() = 1\n\n    fun g() = 2\n}\n"
        self.commit_source(base, changed)
        document = self.run_affected([
            self.listing(self.row("exact:v5:C", "classlike", changed, changed[:-1], "C"),
                         self.row("exact:v5:F", "function", changed, "fun f() = 1", "f"),
                         self.row("exact:v5:G", "function", changed, "fun g() = 2", "g")),
            self.references("exact:v5:G"),
        ])
        self.assertEqual(["g"], [entry["name"] for entry in document["changed"]])
        self.assertEqual(0, document["unmapped_lines"])

    def test_a_line_made_blank_and_a_blank_line_in_a_file_with_a_raw_string_still_map(self) -> None:
        # Blanking a line removes its text; a raw string can hold a blank line as part of its value.
        for base, changed in (("class C {\n    val x = 1\n}\n", "class C {\n\n}\n"),
                              ('class C {\n    val s = """a"""\n}\n', 'class C {\n\n    val s = """a"""\n}\n')):
            with self.subTest(changed=changed):
                self.setUp()
                self.commit_source(base, changed)
                document = self.run_affected([
                    self.listing(self.row("exact:v5:C", "classlike", changed, changed[:-1], "C")),
                    self.references("exact:v5:C"),
                ])
                self.assertEqual(["C"], [entry["name"] for entry in document["changed"]])

    def test_a_refused_listing_maps_with_its_proven_rows_and_stays_incomplete(self) -> None:
        self.commit_and_change()
        refused = ('{"type":"rejected_document","document":{"status":"rejected","rejection":{"type":"COMPLETION_UNPROVEN",'
                   f'"detail":{{"evidence":{{"type":"RETAINED","result":"{RESULT}","preview":[]}}}}}}}}}}')
        proven = f'["null {RESULT}",["exact:v5:A|function|0|{self.A_END}|a"]]'
        document = self.run_affected([
            {"prefix": ["query", "--all", "--in", "src/main/a.kt"], "stdout": refused, "status": 10},
            {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "0", "--output", "symbols",
                        "--fields", "name,location"], "stdout": proven, "status": 10},
            self.uses(),
        ])
        self.assertFalse(document["complete"])
        self.assertEqual(["DECLARATIONS_QUALIFIED:src/main/a.kt"], document["incomplete"])
        [entry] = document["changed"]
        self.assertEqual(("a", False, ["src/main/Use.kt:1"]), (entry["name"], entry["complete"], entry["production"]))

    def test_a_listing_without_proven_rows_counts_its_lines_unmapped(self) -> None:
        self.commit_and_change()
        refused = '{"type":"rejected_document","document":{"status":"rejected"}}'
        document = self.run_affected([{"prefix": ["query", "--all", "--in", "src/main/a.kt"], "stdout": refused,
                                       "status": 10}])
        self.assertEqual((False, ["DECLARATIONS_REJECTED:unreported:src/main/a.kt"], [], 1),
                         (document["complete"], document["incomplete"], document["changed"], document["unmapped_lines"]))


    @staticmethod
    def execution_rejected(reason: str) -> str:
        return ('{"type":"rejected_document","document":{"status":"rejected","rejection":'
                f'{{"type":"execution-rejected","reason":"{reason}"}}}}}}')

    def test_a_rejected_listing_keeps_the_type_and_reason_kast_gave(self) -> None:
        self.commit_and_change()
        refused = self.execution_rejected("discovery-source-set-not-in-model")
        document = self.run_affected([{"prefix": ["query", "--all", "--in", "src/main/a.kt"], "stdout": refused,
                                       "status": 10}])
        self.assertEqual(
            (False, ["DECLARATIONS_REJECTED:execution-rejected/discovery-source-set-not-in-model:src/main/a.kt"], 1),
            (document["complete"], document["incomplete"], document["unmapped_lines"]))

    def commit_script_change(self) -> None:
        self.commit_and_change()
        (self.directory / "src/main/a.kt").write_text(self.SOURCE)
        (self.directory / "build.gradle.kts").write_text("plugins { kotlin(\"jvm\") }\n")
        git = ["git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false"]
        for command in (["add", "build.gradle.kts"], ["commit", "-q", "-m", "script"]):
            subprocess.run([*git, *command], cwd=self.directory, check=True, capture_output=True)
        (self.directory / "build.gradle.kts").write_text("plugins { kotlin(\"jvm\") }\nversion = \"2\"\n")

    def test_a_kotlin_script_outside_every_source_root_is_listed_apart_and_leaves_the_answer_complete(self) -> None:
        # A build script is compiled apart from the sources, so no source file can use its declarations.
        self.commit_script_change()
        refused = self.execution_rejected("discovery-directory-outside-source-roots")
        document = self.run_affected([{"prefix": ["query", "--all", "--in", "build.gradle.kts"], "stdout": refused,
                                       "status": 10}])
        self.assertEqual((True, [], [], 0, ["build.gradle.kts"]),
                         (document["complete"], document["incomplete"], document["changed"],
                          document["unmapped_lines"], document["scripts_outside_source_roots"]))

    def test_the_text_reply_names_the_scripts_outside_every_source_root(self) -> None:
        self.commit_script_change()
        refused = self.execution_rejected("discovery-directory-outside-source-roots")
        result, _ = self.run_recipe([{"prefix": ["query", "--all", "--in", "build.gradle.kts"], "stdout": refused,
                                      "status": 10}], "affected", "--base", "HEAD", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("Kotlin scripts outside every source root, whose declarations no source file can use: "
                      "build.gradle.kts.\n", result.stdout)

    def test_a_kotlin_script_in_a_root_the_policy_leaves_out_stays_rejected(self) -> None:
        # Only a directory that meets no imported source root proves that no source file can use the script.
        self.commit_script_change()
        refused = self.execution_rejected("discovery-directory-in-excluded-source-roots")
        document = self.run_affected([{"prefix": ["query", "--all", "--in", "build.gradle.kts"], "stdout": refused,
                                       "status": 10}])
        self.assertEqual(
            (False, ["DECLARATIONS_REJECTED:execution-rejected/discovery-directory-in-excluded-source-roots:"
                     "build.gradle.kts"], [], 1),
            (document["complete"], document["incomplete"], document["scripts_outside_source_roots"],
             document["unmapped_lines"]))

    def test_a_kotlin_source_outside_every_source_root_stays_rejected(self) -> None:
        self.commit_and_change()
        refused = self.execution_rejected("discovery-directory-outside-source-roots")
        document = self.run_affected([{"prefix": ["query", "--all", "--in", "src/main/a.kt"], "stdout": refused,
                                       "status": 10}])
        self.assertEqual(
            (False, ["DECLARATIONS_REJECTED:execution-rejected/discovery-directory-outside-source-roots:src/main/a.kt"],
             []),
            (document["complete"], document["incomplete"], document["scripts_outside_source_roots"]))

    def test_listings_of_several_files_run_together_and_report_in_file_order(self) -> None:
        self.commit_and_change()
        (self.directory / "src/main/Use.kt").write_text("a() // changed\n")
        refused = ('{"type":"rejected_document","document":{"status":"rejected","rejection":{"type":"COMPLETION_UNPROVEN",'
                   f'"detail":{{"evidence":{{"type":"RETAINED","result":"{RESULT}","preview":[]}}}}}}}}}}')
        proven = f'["null {RESULT}",["exact:v5:A|function|0|{self.A_END}|a"]]'
        # git lists src/main/Use.kt before src/main/a.kt; the two listings may reach kast in either order.
        document = self.run_affected([
            {"prefix": ["query", "--all", "--in", "src/main/a.kt"], "stdout": refused, "status": 10,
             "unordered": True},
            {"prefix": ["query", "--all", "--in", "src/main/Use.kt"],
             "stdout": '{"type":"rejected_document","document":{"status":"rejected"}}', "status": 10,
             "unordered": True},
            {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "0", "--output", "symbols",
                        "--fields", "name,location"], "stdout": proven, "status": 10, "unordered": True},
            self.uses(),
        ])
        self.assertEqual(
            (False, ["DECLARATIONS_REJECTED:unreported:src/main/Use.kt", "DECLARATIONS_QUALIFIED:src/main/a.kt"], 1),
            (document["complete"], document["incomplete"], document["unmapped_lines"]),
        )
        [entry] = document["changed"]
        self.assertEqual(("a", False), (entry["name"], entry["complete"]))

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
            {"prefix": ["query", "--impact-seed", seed, "--flow", "kotlin-forward-v1", "--output", "value-paths",
                        "--retain", "--max-returned-bytes", BUDGET, "--jq"], "stdout": qualified, "status": 10},
            {"prefix": ["query", "--request", "-", "--json"], "stdout": findings, "status": 10},
        ]
        result, calls = self.run_recipe(plan, "impact", "--ref", "exact:v5:A")
        self.assertEqual(10, result.returncode, result.stderr)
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
        plan = [{"prefix": ["query"], "stdout": '"unseeded 0 "'}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A")
        self.assertEqual(64, result.returncode)
        self.assertEqual(
            {"type": "recipe_rejected", "reason": "PRODUCER_SEED_UNAVAILABLE", "causes": [],
             "recovery": "No callers row invokes it as a call that produces a value."},
            json.loads(result.stdout),
        )
        for arguments, reason in ((("--seed", "0"), "SEED_INDEX_INVALID"), (("--flow", "JAVA"), "FLOW_INVALID")):
            result, _ = self.run_recipe([], "impact", "--ref", "exact:v5:A", *arguments)
            self.assertEqual(64, result.returncode)
            self.assertEqual(reason, json.loads(result.stdout)["reason"])

    def test_a_missing_seed_reports_why_kast_issued_none_for_each_invoking_row(self) -> None:
        plan = [{"prefix": ["query"], "stdout": '"unseeded 1 CONVENTION_CALL:1,JAVA_CALL_SITE:2"'}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--seed", "2")
        self.assertEqual(64, result.returncode)
        document = json.loads(result.stdout)
        self.assertEqual(
            ("PRODUCER_SEED_UNAVAILABLE",
             [{"cause": "CONVENTION_CALL", "count": 1}, {"cause": "JAVA_CALL_SITE", "count": 2}]),
            (document["reason"], document["causes"]),
        )
        self.assertIn("Callers rows invoke it without a seed: CONVENTION_CALL 1, JAVA_CALL_SITE 2.", document["recovery"])
        self.assertIn("Only 1 callers rows carry a seed; choose --seed 1 to 1.", document["recovery"])
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--seed", "2", text=True)
        self.assertEqual(64, result.returncode)
        self.assertEqual("Refused: PRODUCER_SEED_UNAVAILABLE.", result.stdout.splitlines()[0])
        self.assertIn("JAVA_CALL_SITE 2", result.stdout.splitlines()[1])



class TextReplyTest(KastRecipeCase):
    """Without --json, each JSON line a command builds is printed as text. The expected text is written out here."""

    maxDiff = None

    def test_find_prints_each_declaration_its_uses_and_the_unresolved_text(self) -> None:
        (self.directory / "a.kt").write_text("package demo\nfun value() =\n    1\n")
        (self.directory / "b.kt").write_text('val x = value()\n// value is documented here\nval s = "value"\n')
        declarations = {"prefix": ["query", "--name", "value", *FIND_FIELDS],
                        "stdout": f'["null {RESULT}",{VERDICT},["exact:v5:A|demo.value|a.kt|13|32|17|function"]]'}
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},"b.kt|candidate:v5:c|CODE|8"]'}
        result, _ = self.run_recipe([declarations, uses], "find", "value", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "value: complete. Locals not searched.\n"
            "- demo.value at a.kt lines 2-3, used 1 time.\n"
            "  - b.kt: 1\n"
            "Text matches that no declaration or use accounts for, 2:\n"
            "  - b.kt: 2\n",
            result.stdout,
        )
        result, _ = self.run_recipe([declarations, uses], "find", "value", "--fields", "lines,ref", text=True)
        self.assertEqual(
            "value: complete. Locals not searched.\n"
            "- demo.value at a.kt lines 2-3, used 1 time.\n"
            "  ref: exact:v5:A\n"
            "  - b.kt:\n"
            "      1: val x = value()\n"
            "Text matches that no declaration or use accounts for, 2:\n"
            "  - b.kt:\n"
            "      2: // value is documented here\n"
            '      3: val s = "value"\n',
            result.stdout,
        )

    def test_find_without_a_declaration_lists_the_text_and_a_refusal_keeps_its_line(self) -> None:
        (self.directory / "b.kt").write_text("// other\n")
        empty = {"prefix": ["query", "--name", "other", *FIND_FIELDS], "stdout": f'["null {RESULT}",{VERDICT},[]]'}
        result, _ = self.run_recipe([empty], "find", "a.b", "other", text=True)
        self.assertEqual(64, result.returncode, result.stderr)
        self.assertEqual(
            "Refused: NAME_INVALID.\n"
            "other: not complete. No declaration has this name. Locals not searched.\n"
            "Text matches, 1:\n"
            "  - b.kt:\n"
            "      1: // other\n",
            result.stdout,
        )

    def test_a_capped_list_says_how_many_entries_it_leaves_out(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text("value\nvalue\nvalue\n")
        declarations = {"prefix": ["query", "--name", "value", *FIND_FIELDS],
                        "stdout": f'["null {RESULT}",{VERDICT},["{VALUE_ROW}"]]'}
        uses = {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references", "--output", "occurrences"],
                "stdout": f'["null {RESULT}",{VERDICT},""]'}
        result, _ = self.run_recipe([declarations, uses], "find", "value", "--fields", "lines", "--max-sites", "1",
                                    text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "value: complete. Locals not searched.\n"
            "- demo.value at a.kt line 1, no uses.\n"
            "Text matches that no declaration or use accounts for, 3:\n"
            "  - b.kt:\n"
            "      1: value\n"
            "  (2 more not shown; pass --max-sites all to list them.)\n",
            result.stdout,
        )

    def test_verdict_and_call_sites_state_completeness_first(self) -> None:
        plan = [{"prefix": ["query", "--ref", "exact:v5:A", "--relation", "callers", "--retain"],
                 "stdout": f'["null {RESULT}",{VERDICT},[{{"name":"first","signature":null,"ref":"exact:v5:F","file":"a.kt"}}]]'}]
        result, _ = self.run_recipe(plan, "verdict", "--ref", "exact:v5:A", "--relation", "callers", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Verdict: complete; 4 stored-lambda calls left out, 2 rows.\n"
            f"Result: {RESULT}\n"
            "- first in a.kt, ref exact:v5:F\n",
            result.stdout,
        )
        (self.directory / "a.kt").write_text("fun a() = Unit\ncall()\n * See [call].\n")
        rows = "a.kt|candidate:v5:x|CODE;a.kt|candidate:v5:y|CODE"
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "references"],
             "stdout": f'["null {RESULT}",{QUALIFIED_VERDICT},"{rows}"]'},
            {"prefix": ["source", "read", "--ref", "candidate:v5:x"], "stdout": "2"},
            {"prefix": ["source", "read", "--ref", "candidate:v5:y"], "stdout": "3"},
        ]
        result, _ = self.run_recipe(plan, "call-sites", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Uses: not complete: status qualified, not exhaustive, 1 failure, 1 site:\n"
            "- a.kt: 2\n"
            "Left out: 1 documentation link, 0 imports, 0 callable references, 0 labels.\n",
            result.stdout,
        )

    def test_refusals_and_kast_rejections_keep_their_reason_and_status(self) -> None:
        result, _ = self.run_recipe([], "verdict", "--ref", "exact:v5:A", "--retain", text=True)
        self.assertEqual((64, "Refused: FLAG_OWNED_BY_RECIPE.\n"), (result.returncode, result.stdout))
        rejection = '{"type":"rejected","document":{"rejection":{"type":"reference-rejected"},"next_action":"reacquire"}}'
        result, _ = self.run_recipe([{"prefix": ["query"], "stdout": rejection, "status": 2}], "verdict", "--name", "x",
                                    text=True)
        self.assertEqual(2, result.returncode)
        self.assertEqual(
            "type: rejected\n"
            "document:\n"
            "  rejection:\n"
            "    type: reference-rejected\n"
            "  next_action: reacquire\n",
            result.stdout,
        )

    def test_dispatch_sites_name_each_target_and_site(self) -> None:
        dispatch = DispatchSitesTest(methodName="test_supers_become_targets_and_the_workspace_domain_has_no_scope")
        dispatch.directory, dispatch.fake, dispatch.log = self.directory, self.fake, self.log
        dispatch.write_sources()
        result, _ = self.run_recipe(dispatch.plan(), "dispatch-sites", "--ref", "exact:v5:S", "--impl-exclude",
                                    "*.Fake*", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Dispatch sites of demo.Store.save: complete.\n"
            "Targets:\n"
            "  - demo.Store.save (subject) in src/main/Store.kt\n"
            "  - demo.DiskStore.save (override) in src/main/Disk.kt\n"
            "Excluded overrides:\n"
            "  - demo.FakeStore.save in src/test/Fake.kt: EXCLUDED\n"
            "Sites, 2:\n"
            "  - src/main/Use.kt:2 binds demo.Store.save (subject) from demo.viaInterface\n"
            "  - src/test/UseTest.kt:1 binds demo.DiskStore.save (override) from demo.testViaDisk\n"
            "Left out: 0 documentation links, 1 import, 0 callable references, 0 labels.\n",
            result.stdout,
        )

    def test_dispatch_sites_name_a_local_owner_and_an_unproven_owner(self) -> None:
        dispatch = DispatchSitesTest(methodName="test_supers_become_targets_and_the_workspace_domain_has_no_scope")
        dispatch.directory, dispatch.fake, dispatch.log = self.directory, self.fake, self.log
        dispatch.write_sources()
        for owner, expected in (
                ("local/demo.Holder.run/LOCAL_PROPERTY/held", "from demo.Holder.run (local property held)"),
                ("unavailable/UNRESOLVED_DECLARATION", "from an owner Kast could not prove (UNRESOLVED_DECLARATION)")):
            result, _ = self.run_recipe(dispatch.site_plan(owner), "dispatch-sites", "--ref", "exact:v5:S", text=True)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertIn("  - src/main/Use.kt:2 binds demo.Store.save (subject) " + expected + "\n", result.stdout)

    def test_affected_lists_each_use_the_diff_leaves_and_asks_for_each_to_be_checked(self) -> None:
        affected = AffectedTest(methodName="test_a_changed_line_lists_the_uses_of_its_declaration")
        affected.directory = self.directory
        affected.commit_and_change()
        listed = AffectedTest.LISTED.replace("RESULT", RESULT).replace("VERDICT", VERDICT)
        plan = [{"prefix": ["query", "--all", "--in", "src/main/a.kt"], "stdout": listed}, affected.uses()]
        result, _ = self.run_recipe(plan, "affected", "--base", "HEAD", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "For each declaration this diff changes (base HEAD), the code that uses it and that the diff does not "
            "edit.\n"
            "\n"
            "- `a`, function at src/main/a.kt lines 1-3, used 0 times inside the diff. Uses the diff does not edit:\n"
            "  - src/main/Use.kt:1 (production)\n"
            "  - src/test/UseTest.kt:2 (test)\n"
            "\n"
            "Check every use listed above against the diff. Report each use that the diff breaks as its own finding, "
            "at that use's file and line.\n",
            result.stdout,
        )

    def test_a_qualified_impact_names_where_its_paths_stop(self) -> None:
        seed = '{"enclosing":"exact:v5:e","callable":"exact:v5:c","anchor":{"start":10,"end":25}}'
        retained = "result:v1:5f0b6c1e-2a3d-4e5f-8a9b-0c1d2e3f4a5b"
        qualified = f'{{"type":"qualified","document":{{"retention":{{"kind":"retained","reference":"{retained}"}}}}}}'
        findings = '{"terminal":{"type":"UNRESOLVED_FLOW","cause":"EXTERNAL_CALL"}}'
        plan = [{"prefix": ["query", "--ref", "exact:v5:A"], "stdout": seed},
                {"prefix": ["query", "--impact-seed", seed], "stdout": qualified, "status": 10},
                {"prefix": ["query", "--request", "-", "--json"], "stdout": findings, "status": 10}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual(
            "Impact qualified; the paths stop at:\n"
            "  - UNRESOLVED_FLOW:EXTERNAL_CALL: 1\n"
            f"Result: {retained}\n",
            result.stdout,
        )

class AffectedSupersTest(KastRecipeCase):
    """A call bound to a member that a changed override overrides can run the change, so its uses are listed too."""

    maxDiff = None
    BASE = "package demo\nclass Impl : Store {\n    override fun save() = 1\n}\n"
    PLAIN = "package demo\nclass Impl {\n    fun save() = 1\n}\n"
    SUPER_ROW = '"exact:v5:T|qualified|demo.Store.save|src/main/Store.kt|10"'

    def change(self, base: str) -> None:
        AffectedTest.commit_source(self, base, base.replace("= 1", "= 2"))

    def listing(self, base: str) -> dict:
        changed = base.replace("= 1", "= 2")
        start = changed.index("    ") + 4
        end = changed.index("= 2") + 3
        return {"prefix": ["query", "--all", "--in", "src/main/a.kt"],
                "stdout": f'["null {RESULT}",{VERDICT},["exact:v5:A|function|{start}|{end}|save"]]'}

    def supers(self, verdict: str = VERDICT, rows: str = SUPER_ROW, status: int = 0) -> dict:
        return {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "supers"],
                "stdout": f'["null {RESULT}",{verdict},[{rows}]]', "status": status}

    @staticmethod
    def uses(ref: str, rows: str) -> dict:
        return {"prefix": ["query", "--ref", ref, "--relation", "references"],
                "stdout": f'["null {RESULT}",{VERDICT},"{rows}"]', "unordered": True}

    def test_an_override_lists_the_uses_of_the_member_it_overrides(self) -> None:
        self.change(self.BASE)
        plan = [self.listing(self.BASE), self.supers(), self.uses("exact:v5:A", ""),
                self.uses("exact:v5:T", "src/main/Use.kt|candidate:v5:u|CODE|0")]
        result, _ = self.run_recipe(plan, "affected", "--base", "HEAD")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual((True, []), (document["complete"], document["incomplete"]))
        own, inherited = document["changed"]
        self.assertEqual(("save", 3, 3, []), (own["name"], own["first"], own["last"], own["production"]))
        self.assertEqual(
            {"name": "demo.Store.save", "kind": "function", "file": "src/main/Store.kt", "overridden_by": "save",
             "complete": True, "production": ["src/main/Use.kt:1"], "tests": [], "uses_in_diff": 0,
             "verdict": json.loads(VERDICT), "rejection": None},
            inherited,
        )
        result, _ = self.run_recipe(plan, "affected", "--base", "HEAD", text=True)
        self.assertIn(
            "- `demo.Store.save`, function at src/main/Store.kt, which `save` overrides: a call bound to it can run the "
            "change. Used 0 times inside the diff. Uses the diff does not edit:\n  - src/main/Use.kt:1 (production)\n",
            result.stdout,
        )

    def test_a_kotlin_declaration_without_override_reads_no_supers(self) -> None:
        self.change(self.PLAIN)
        document = json.loads(self.run_recipe([self.listing(self.PLAIN), self.uses("exact:v5:A", "")],
                                              "affected", "--base", "HEAD")[0].stdout)
        self.assertEqual((True, ["save"]), (document["complete"], [e["name"] for e in document["changed"]]))

    def test_an_unproven_supers_list_leaves_the_answer_incomplete(self) -> None:
        self.change(self.BASE)
        for supers in (self.supers(verdict=QUALIFIED_VERDICT, rows=""),
                       self.supers(rows="", status=10)):
            document = json.loads(self.run_recipe([self.listing(self.BASE), supers, self.uses("exact:v5:A", "")],
                                                  "affected", "--base", "HEAD")[0].stdout)
            self.assertEqual((False, ["SUPERS_INCOMPLETE:save"]), (document["complete"], document["incomplete"]))
            self.assertEqual(["save"], [e["name"] for e in document["changed"]])


class ImpactScopeTest(KastRecipeCase):
    SEED = '{"enclosing":"exact:v5:e","callable":"exact:v5:c","anchor":{"start":10,"end":25}}'
    COMPLETE = '{"type":"complete","status":"complete","paths":1,"result":"result:v1:1"}'

    def plan(self) -> list[dict]:
        return [{"prefix": ["query", "--ref", "exact:v5:A", "--relation", "callers"], "stdout": self.SEED},
                {"prefix": ["query", "--impact-seed", self.SEED], "stdout": self.COMPLETE}]

    def test_the_relation_scope_and_named_packs_reach_the_seed_query_and_the_run(self) -> None:
        result, calls = self.run_recipe(
            self.plan(), "impact", "--ref", "exact:v5:A", "--relation-production-only", "--seed", "1",
            "--relation-in", "src/main", "--packs=acme-steps,acme-mocking")
        self.assertEqual(0, result.returncode, result.stderr)
        seed = calls[0]["argv"]
        self.assertEqual(
            ["--relation-production-only", "--relation-in", "src/main", "--packs=acme-steps,acme-mocking"],
            seed[seed.index("occurrences") + 1:seed.index("--max-returned-bytes")])
        run = calls[1]["argv"]
        self.assertEqual(
            ["--retain", "--packs=acme-steps,acme-mocking", "--max-returned-bytes"],
            run[run.index("value-paths") + 1:run.index(BUDGET)])

    def test_every_pack_reaches_the_run_and_no_selection_sends_none(self) -> None:
        _, calls = self.run_recipe(self.plan(), "impact", "--ref", "exact:v5:A", "--packs")
        self.assertIn("--packs", calls[0]["argv"])
        self.assertIn("--packs", calls[1]["argv"])
        _, calls = self.run_recipe(self.plan(), "impact", "--ref", "exact:v5:A")
        self.assertFalse([word for word in calls[1]["argv"] if word.startswith("--packs")])

    def test_the_flow_reaches_the_run_in_the_cli_spelling(self) -> None:
        _, calls = self.run_recipe(self.plan(), "impact", "--ref", "exact:v5:A", "--flow", "KOTLIN_JAVA_FORWARD_V2")
        run = calls[1]["argv"]
        self.assertEqual("kotlin-java-forward-v2", run[run.index("--flow") + 1])

    def test_a_malformed_selection_or_flag_runs_no_query(self) -> None:
        for arguments in (["--packs=a,,b"], ["--packs=a\"b"], ["--packs="], ["--relation-in"], ["--tests-only"]):
            result, _ = self.run_recipe([], "impact", "--ref", "exact:v5:A", *arguments)
            self.assertEqual(64, result.returncode, arguments)


if __name__ == "__main__":
    unittest.main()
