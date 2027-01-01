"""Run the shipped kast-recipe command against a strictly scripted kast executable.

The fake replays only the expected calls in order; a run of entries marked unordered may arrive in any order,
as concurrent calls do. An unexpected call, an extra call, or an unconsumed expectation fails the case. The recipe itself, its paging, parsing and refusals, run unchanged.

A scripted `report sites` report replays its projection from sites-projections.expected.json, so a host without
jq still runs every case. Where jq is installed, the shipped program must produce each record. After a change to a
projection or a report, run this file once with KAST_RECIPE_RECORD=1 and review the diff.
"""

from __future__ import annotations

import json
import os
import re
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

from jsonschema import Draft202012Validator

ROOT = Path(__file__).resolve().parents[2]
RECIPE = ROOT / "agent-tools/skills/kast/scripts/kast-recipe"
FIXTURES = ROOT / "kotlin/apps/control/src/test/resources/recipe"
AGENT_SCHEMA = json.loads((ROOT / "kotlin/apps/control/src/main/resources/agent-commands.schema.json").read_text())
Draft202012Validator.check_schema(AGENT_SCHEMA)
# The schema definition of each command's JSON, by the first argument of the recipe.
AGENT_OUTPUTS = {"find": "find", "callers": "callers", "callees": "callees", "implementations": "implementations",
                 "uses": "uses", "walk": "walk",
                 "affected": "affected", "impact": "impact", "check": "check", "collect": "collect"}
# The statuses with which a command prints its own documents: a report, a refusal of an invalid request (2), or a
# refusal of a valid request that it cannot answer (64). Any other status passes a Kast document through unchanged, and
# these cases script some of those as bare markers.
AGENT_STATUSES = (0, 2, 10, 64)


def unordered_gaps(document: object) -> list[object]:
    """Each `gaps` list in DOCUMENT that does not have the published order of the gaps."""
    order = AGENT_SCHEMA["$defs"]["Gap"]["enum"]
    if isinstance(document, list):
        return [found for value in document for found in unordered_gaps(value)]
    if not isinstance(document, dict):
        return []
    found = [entry for value in document.values() for entry in unordered_gaps(value)]
    gaps = document.get("gaps")
    if isinstance(gaps, list) and gaps != [gap for gap in order if gap in gaps]:
        found.append(gaps)
    return found


def agent_output_validator(command: str) -> Draft202012Validator:
    """The validator of COMMAND's JSON, from the schema that `kast describe COMMAND --section output` prints."""
    return Draft202012Validator({**AGENT_SCHEMA, "$ref": f"#/$defs/{AGENT_OUTPUTS[command]}Output"})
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
elif "report" in entry:
    # A scripted `report sites` report. Its projection by the shipped program is recorded under a digest of
    # both; a host without jq replays the record, and with jq the program must still produce it.
    import hashlib
    program = argv[argv.index("--jq") + 1]
    report = json.dumps(entry["report"], separators=(",", ":"), ensure_ascii=False)
    key = hashlib.sha256((program + "\\0" + report).encode()).hexdigest()[:24]
    record_path = os.path.join(os.environ["FAKE_KAST_FIXTURES"], "sites-projections.expected.json")
    # Only recording writes; a checkout can be read-only. Concurrent recorders take turns under the lock.
    recording = bool(os.environ.get("KAST_RECIPE_RECORD"))
    with open(record_path, "a+" if recording else "r") as record:
        if recording:
            fcntl.flock(record, fcntl.LOCK_EX)
        record.seek(0)
        text = record.read()
        recorded = json.loads(text) if text.strip() else {{}}
        if shutil.which("jq"):
            stdout = subprocess.run(["jq", "-c", program], input=report, text=True,
                                    stdout=subprocess.PIPE, check=True).stdout
            if recording:
                recorded[key] = json.loads(stdout)
                record.seek(0)
                record.truncate()
                record.write(json.dumps(dict(sorted(recorded.items())), indent=2, ensure_ascii=False) + "\\n")
            elif recorded.get(key) != json.loads(stdout):
                sys.exit("sites projection %s is not recorded as jq projects it; run with KAST_RECIPE_RECORD=1" % key)
        elif key in recorded:
            stdout = json.dumps(recorded[key], separators=(",", ":"), ensure_ascii=False)
        else:
            sys.exit("sites projection %s is not recorded; run with KAST_RECIPE_RECORD=1 where jq is installed" % key)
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


def setUpModule() -> None:
    """KAST_RECIPE_RECORD=1 records each sites projection afresh, so the record holds only what the cases use."""
    if os.environ.get("KAST_RECIPE_RECORD"):
        if not shutil.which("jq"):
            raise RuntimeError("recording sites projections needs jq")
        (FIXTURES / "sites-projections.expected.json").write_text("{}\n")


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
            **({"KAST_RECIPE_RECORD": "1"} if os.environ.get("KAST_RECIPE_RECORD") else {}),
        }

    def assert_agent_output(self, command: str, stdout: str) -> None:
        """Each JSON line that COMMAND prints conforms to its published schema."""
        validator = agent_output_validator(command)
        for line in stdout.splitlines():
            try:
                document = json.loads(line)
            except json.JSONDecodeError:
                continue
            errors = sorted(validator.iter_errors(document), key=lambda error: list(error.path))
            self.assertEqual([], [f"{list(error.path)}: {error.message}" for error in errors], line[:2000])
            self.assertEqual([], unordered_gaps(document), line[:2000])

    def run_recipe(
        self, plan: list[dict], *arguments: str, text: bool = False, stdin: str | None = None,
        directory: Path | None = None,
    ) -> tuple[subprocess.CompletedProcess[str], list[dict]]:
        """Run the recipe with the scripted kast. JSON is the default here; text=True reads the text reply."""
        environment = self.environment(plan)
        result = subprocess.run(
            ["sh", str(RECIPE), *arguments, *([] if text else ["--json"])], cwd=directory or self.directory,
            env=environment, capture_output=True, text=True,
            input=stdin, stdin=subprocess.DEVNULL if stdin is None else None, timeout=60,
        )
        calls = [json.loads(line) for line in self.log.read_text().splitlines() if line.strip()]
        self.assertEqual(len(plan), len(calls), f"unconsumed or extra kast calls: {calls}\n{result.stderr}")
        if not text and arguments and arguments[0] in AGENT_OUTPUTS and result.returncode in AGENT_STATUSES:
            self.assert_agent_output(arguments[0], result.stdout)
        for call in calls:
            self.assertEqual("--json", call["argv"][-1], f"call does not select JSON: {call['argv']}")
        return result, calls


COMPLETENESS = '{"state":"COMPLETE","failures":0,"omissions":0,"total":2,"excluded_callback_calls":4,"gaps":[]}'


# Kast's reply to a diagnostic check of a path without a Kotlin file, as canonicalDiagnosticRejectedDocument encodes it.
NO_KOTLIN_FILE = {"type": "REJECTED_DOCUMENT",
                  "document": {"operation": "diagnostic.check", "status": "REJECTED", "reason": "SCOPE_EMPTY",
                               "next_action": "CORRECT_REQUEST"}}


def with_gaps(summary: str, *gaps: str) -> str:
    """A complete projected summary with these gaps, so its state is partial."""
    listed = ",".join(f'"{gap}"' for gap in gaps)
    return summary.replace('{"state":"COMPLETE",', '{"state":"PARTIAL",').replace('"gaps":[]', f'"gaps":[{listed}]')

RESULT = "result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e"
# Kast proved one row, and a file for which it has no compiler facts can hold another one.
SOURCE_NOT_IMPORTED = (
    '{"type":"REJECTED_DOCUMENT","document":{"status":"REJECTED","rejection":{"type":"COMPLETION_UNPROVEN","detail":{'
    '"original_coverage":{"limitations":["SOURCE_NOT_IMPORTED"]},"evidence":{"type":"RETAINED","confirmed_rows":1,'
    '"original_evidence_summary_state":{"type":"AVAILABLE","summary":{"omission_samples":{"listed":['
    '{"file":"Shop.groovy","start":8,"end":13,"reason":"SOURCE_NOT_IMPORTED"}],"remaining":0}}}}}}}}'
)
# Kast proved one row, and no location shows where a module that uses a library that Kast cannot read can hold another.
UNREADABLE_LIBRARY = SOURCE_NOT_IMPORTED.replace('SOURCE_NOT_IMPORTED"]', 'RELATION_INCOMPLETE"]').replace(
    '"omission_samples":{"listed":[{"file":"Shop.groovy","start":8,"end":13,"reason":"SOURCE_NOT_IMPORTED"}],"remaining":0}',
    '"unreadable_libraries":[{"module":"shop.main","library":"pay.jar"}]')
LIVE_BASIS = "Live basis: /workspace, Host b41c43b0-1f11-4ca9-9ec0-b6fc88cd31c4, epoch 7.\n"


def site(file: str, line: int, text: str, column: int | None = None, context: str = "CODE") -> dict:
    """One listed site of a `report sites` report; Kast omits the column of a line it placed itself."""
    listed: dict = {"file": file, "line": line, "context": context}
    if column is not None:
        listed["column"] = column
    return {**listed, "text": text}


def at(file: str, line: int, column: int | None = None) -> dict:
    """One accounted position of a `report sites --accounted` report."""
    return {"file": file, "line": line} if column is None else {"file": file, "line": line, "column": column}


def sites_reply(ref: str, *flags: str, sites: tuple | list = (), accounted: list | None = None,
                counts: tuple[int, int, int, int] = (0, 0, 0, 0), completeness: str = COMPLETENESS,
                unordered: bool = False) -> dict:
    """Script one `report sites` call. Kast pages, places and classifies the sites; this is its report.

    COUNTS are the documentation links, import lines, callable references and labels it counted, not listed.
    """
    # Kast leaves each site's line text out on request.
    if "--omit-line-text" in flags:
        sites = [{key: value for key, value in listed.items() if key != "text"} for listed in sites]
    report = {"completeness": json.loads(completeness), "uses": list(sites),
              **dict(zip(("documentation_links", "import_lines", "callable_references", "labels"), counts))}
    if accounted is not None:
        report["accounted"] = accounted
    entry = {"prefix": ["--internal-entrypoint=query", "report", "sites", "--ref", ref, *flags], "report": report}
    if unordered:
        entry["unordered"] = True
    return entry


class CollectTest(KastRecipeCase):
    def test_requested_symbol_fields_reach_every_continuation(self) -> None:
        fields = "name,signature,location"
        for query_fields in (["--fields", fields], ["--fields=" + fields]):
            with self.subTest(query_fields=query_fields):
                plan = [
                    {"prefix": ["query", "--name", "value", *query_fields, "--retain"],
                     "stdout": f'["1 {RESULT}",{COMPLETENESS},[{{"name":"first"}}]]'},
                    {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "1", "--output",
                                "symbols", "--fields", fields, "--max-returned-bytes", BUDGET],
                     "stdout": f'["2 {RESULT}",[{{"name":"second"}}]]'},
                    {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "2", "--output",
                                "symbols", "--fields", fields, "--max-returned-bytes", BUDGET],
                     "stdout": f'["null {RESULT}",[{{"name":"third"}}]]'},
                ]
                result, _ = self.run_recipe(plan, "collect", "--name", "value", *query_fields)
                self.assertEqual(0, result.returncode)
                self.assertEqual(["first", "second", "third"], [r["name"] for r in json.loads(result.stdout)["items"]])

    def test_reads_every_page_and_keeps_the_retained_handle(self) -> None:
        plan = [
            {"prefix": ["query", "--ref", "exact:v5:A", "--relation", "callers", "--retain",
                        "--max-returned-bytes", BUDGET, "--max-results", ROWS, "--jq"],
             "stdout": f'["1 result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e",{COMPLETENESS},[{{"name":"first"}}]]'},
            {"prefix": ["result", "read", "--ref", "result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e", "--cursor", "1", "--output", "symbols",
                        "--max-returned-bytes", BUDGET, "--max-results", ROWS, "--jq"],
             "stdout": '["null result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e",[{"name":"second"}]]'},
        ]
        result, _ = self.run_recipe(plan, "collect", "--ref", "exact:v5:A", "--relation", "callers")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            {"completeness": json.loads(COMPLETENESS), "result": "result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e", "items": [{"name": "first"}, {"name": "second"}]},
            json.loads(result.stdout),
        )

    def test_evidence_beyond_the_first_page_is_read_after_the_last_row(self) -> None:
        # The first page presented only an evidence prefix. The remaining evidence settles the evidence gap; the
        # excluded-call count is Kast's summary over the original facts and is never recounted from pages.
        partial = with_gaps(COMPLETENESS, "EVIDENCE_INCOMPLETE")
        evidence_read = ["result", "read", "--ref", RESULT, "--cursor", "2", "--evidence-cursor"]
        plan = [
            {"prefix": ["query"], "stdout": f'["null {RESULT}",{partial},[{{"name":"only"}}]]'},
            {"prefix": [*evidence_read, "0", "--output", "symbols", "--max-returned-bytes", BUDGET, "--jq"],
             "stdout": '["MORE 3 0",null]'},
            {"prefix": [*evidence_read, "3", "--output", "symbols", "--max-returned-bytes", BUDGET, "--jq"],
             "stdout": '["FINAL 5 0",null]'},
        ]
        result, _ = self.run_recipe(plan, "collect", "--ref", "exact:v5:A", "--relation", "references")
        self.assertEqual(0, result.returncode, result.stderr)
        completeness = json.loads(result.stdout)["completeness"]
        self.assertEqual((4, "COMPLETE", []),
                         (completeness["excluded_callback_calls"], completeness["state"], completeness["gaps"]))

    def test_deferred_evidence_keeps_the_answer_incomplete(self) -> None:
        partial = with_gaps(COMPLETENESS, "EVIDENCE_INCOMPLETE").replace('"excluded_callback_calls":4',
                                                                          '"excluded_callback_calls":0')
        plan = [
            {"prefix": ["query"], "stdout": f'["null {RESULT}",{partial},[]]'},
            {"prefix": ["result", "read", "--ref", RESULT, "--cursor", "2", "--evidence-cursor", "0"],
             "stdout": '["FINAL 4 1",null]'},
        ]
        result, _ = self.run_recipe(plan, "collect", "--ref", "exact:v5:A", "--relation", "references")
        self.assertEqual(0, result.returncode, result.stderr)
        completeness = json.loads(result.stdout)["completeness"]
        self.assertEqual((0, "PARTIAL", ["EVIDENCE_INCOMPLETE"]),
                         (completeness["excluded_callback_calls"], completeness["state"], completeness["gaps"]))

    def test_unretained_evidence_stays_as_the_first_page_reported(self) -> None:
        partial = with_gaps(COMPLETENESS, "EVIDENCE_INCOMPLETE")
        plan = [{"prefix": ["query"], "stdout": f'["null none",{partial},[]]'}]
        result, _ = self.run_recipe(plan, "collect", "--ref", "exact:v5:A", "--relation", "references")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(json.loads(partial), json.loads(result.stdout)["completeness"])

    def test_an_evidence_cursor_that_does_not_advance_is_refused(self) -> None:
        partial = with_gaps(COMPLETENESS, "EVIDENCE_INCOMPLETE")
        plan = [
            {"prefix": ["query"], "stdout": f'["null {RESULT}",{partial},[]]'},
            {"prefix": ["result", "read"], "stdout": '["MORE 0 0",null]'},
        ]
        result, _ = self.run_recipe(plan, "collect", "--ref", "exact:v5:A", "--relation", "references")
        self.assertEqual(64, result.returncode)
        self.assertEqual({"type": "RECIPE_REJECTED", "failure": "EVIDENCE_CURSOR_STALLED"}, json.loads(result.stdout))

    def test_flags_the_recipe_owns_are_refused_before_any_kast_call(self) -> None:
        for flag in ("--jq", "--retain"):
            result, _ = self.run_recipe([], "collect", "--ref", "exact:v5:A", flag)
            self.assertEqual(2, result.returncode)
            self.assertEqual("FLAG_OWNED_BY_RECIPE", json.loads(result.stdout)["failure"])

    def test_a_kast_rejection_passes_through_with_its_status(self) -> None:
        rejection = '{"type":"REJECTED","failure":"INVALID_COMMAND"}'
        plan = [{"prefix": ["query"], "stdout": rejection, "status": 2}]
        result, _ = self.run_recipe(plan, "collect", "--name", "x")
        self.assertEqual(2, result.returncode)
        self.assertEqual(json.loads(rejection), json.loads(result.stdout))

    def test_a_rejected_answer_keeps_its_cause_and_next_query_without_its_rows(self) -> None:
        # Kast projects a rejected answer and keeps exit 10. The recipe's guard reads it as the rejection document
        # without preview rows or the question, so the cause and its recovery arrive in one call.
        detail = {
            "cause": {"type": "CALLBACK_GRAPH_UNPROVEN", "graph_failure": {"type": "STORED_LAMBDA"}},
            "explanation": "The callback graph has an unresolved proof obligation.",
            "evidence": {"type": "RETAINED", "result": RESULT, "preview": [{"name": "row"}],
                         "question": {"output": {"type": "SYMBOLS"}},
                         "next_query": {"request": {"type": "READ_RESULT", "result": RESULT}}},
        }
        answer = {"type": "REJECTED_DOCUMENT",
                  "document": {"operation": "query.run", "status": "REJECTED",
                               "rejection": {"type": "COMPLETION_UNPROVEN", "detail": detail},
                               "next_action": "adjust_budget_or_scope"}}
        compact = json.loads(json.dumps(answer))
        del compact["document"]["rejection"]["detail"]["evidence"]["preview"]
        del compact["document"]["rejection"]["detail"]["evidence"]["question"]
        plan = [{"prefix": ["query", "--ref", "exact:v5:A"], "stdout": json.dumps(compact, separators=(",", ":")),
                 "status": 10}]
        result, calls = self.run_recipe(plan, "collect", "--ref", "exact:v5:A", "--relation", "callers")
        self.assertEqual(10, result.returncode, result.stderr)
        printed = json.loads(result.stdout)
        rejection = printed["document"]["rejection"]
        self.assertEqual("CALLBACK_GRAPH_UNPROVEN", rejection["detail"]["cause"]["type"])
        self.assertEqual(RESULT, rejection["detail"]["evidence"]["next_query"]["request"]["result"])
        argv = calls[0]["argv"]
        program = argv[argv.index("--jq") + 1]
        self.assertTrue(
            program.startswith('if .type == "REJECTED_DOCUMENT" or .type == "REJECTED" then if .type == "REJECTED" then .'
                               ' else {type, document:'), program)
        jq = shutil.which("jq")
        if jq is not None:
            # The guard itself, under a reference jq: the rejection loses only its rows and question.
            evaluated = subprocess.run([jq, "-c", program], input=json.dumps(answer), capture_output=True, text=True,
                                       check=True)
            self.assertEqual(compact, json.loads(evaluated.stdout))
            complete = {"type": "COMPLETE", "document": {"status": "COMPLETE", "items": []}}
            evaluated = subprocess.run([jq, "-c", program], input=json.dumps(complete), capture_output=True, text=True,
                                       check=True)
            self.assertNotIn("rejection", evaluated.stdout)


class CallerCollectTest(KastRecipeCase):
    FLAGS = ("--ref", "exact:v5:T", "--relation", "callers", "--declared-effects=acme-steps")
    NEXT = ("result", "read", "--ref", RESULT, "--cursor", "1")

    @staticmethod
    def attribution(name: str) -> dict:
        directory = ROOT / "kotlin/protocol/wire/src/test/resources/caller-attribution"
        return json.loads((directory / f"{name}.expected.json").read_text())

    @staticmethod
    def request(name: str) -> str:
        return json.dumps(json.loads((FIXTURES / "requests.json").read_text())[name], indent=2)

    def assert_basis(self, reply: dict, page: str) -> None:
        self.assertEqual(canonical(page)["question"]["proof_model"], reply["completeness"]["proof_model"])

    def test_symbols_keep_the_proof_model_and_each_connection_across_pages(self) -> None:
        plan = [
            fixture("symbolsFirst", "query", *self.FLAGS),
            fixture("symbolsLast", *self.NEXT, "--output", "symbols"),
        ]
        result, calls = self.run_recipe(plan, "collect", *self.FLAGS)
        self.assertEqual(0, result.returncode, result.stderr)
        for call in calls:
            argv = call["argv"]
            projection = argv[argv.index("--jq") + 1]
            self.assertIn("attribution", projection)
            if argv[0] == "query":
                self.assertIn(".document.question.proof_model", projection)
        answer = json.loads(result.stdout)
        self.assert_basis(answer, "symbolsFirst")
        self.assertEqual((2, []), (answer["completeness"]["total"], answer["completeness"]["gaps"]))
        self.assertEqual(["direct", "run"], [row["name"] for row in answer["items"]])
        for name, row in zip(("symbolsFirst", "symbolsLast"), answer["items"], strict=True):
            original, = canonical(name)["items"]
            for edge, proof in zip(original["connections"], row["connections"], strict=True):
                for key in ("source", "target"):
                    self.assertEqual(edge[key]["selector"], proof[key])
                for key in ("meaning", "occurrence", "provenance", "coverage", "attribution"):
                    self.assertEqual(edge[key], proof[key])
        result, _ = self.run_recipe(plan, "collect", *self.FLAGS, text=True)
        self.assertIn("Proof model: COMPILER_RESOLVED_DECLARED_EFFECTS_V1\n"
                      "Weakest callback evidence: DECLARED_RULE\n"
                      "Selected declared effect set acme-steps v1", result.stdout)
        self.assertIn("applied steps.step.", result.stdout)
        self.assertIn("- direct in Steps.kt, ref exact:v5:direct\n"
                      "  LEXICAL (compiler evidence) at Steps.kt, UTF-16 offset 100\n", result.stdout)
        self.assertIn("- run in Steps.kt, ref exact:v5:run\n"
                      "  CALLBACK_INVOKER (workspace rule acme-steps / steps.step) at Steps.kt, UTF-16 offset 30\n"
                      "  LEXICAL (compiler evidence) at Steps.kt, UTF-16 offset 90\n", result.stdout)

    def test_chained_callers_name_the_endpoints_of_each_proof(self) -> None:
        args = ("collect", *self.FLAGS, "--relation", "callers")
        result, _ = self.run_recipe([fixture("chain", "query")], *args, text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("demo.Steps.run -> demo.target  CALLBACK_INVOKER (workspace rule acme-steps / steps.step)", result.stdout)
        self.assertIn("outer -> demo.Steps.run  LEXICAL (compiler evidence)", result.stdout)
        result, _ = self.run_recipe([fixture("overloads", "query")], *args, text=True)
        self.assertIn("exact:v5:run -> demo.target  CALLBACK_INVOKER", result.stdout)
        self.assertIn("exact:v5:outer -> exact:v5:run  LEXICAL", result.stdout)

    def test_retained_occurrences_preserve_partial_exits_and_each_proof(self) -> None:
        request = self.directory / "read.json"
        request.write_text(self.request("occurrences"))
        for stem, status in (("occurrences", 0), ("delivery", 11), ("timeout", 124)):
            with self.subTest(status=status):
                first = stem + "First"
                document = canonical(first)
                self.assertEqual("OCCURRENCES", document["question"]["output"]["type"])
                self.assertNotIn("presentation_output", document)
                plan = [
                    fixture(first, "query", "--request", str(request), status=status),
                    fixture(stem + "Last", *self.NEXT, "--output", "occurrences", status=status),
                ]
                result, calls = self.run_recipe(plan, "collect", "--request", str(request))
                self.assertEqual(request.read_text(), calls[0]["request"])
                self.assertNotIn("--fields", calls[1]["argv"])
                self.assertEqual(status, result.returncode, result.stderr)
                answer = json.loads(result.stdout)
                self.assertEqual("PARTIAL" if status else "COMPLETE", answer["completeness"]["state"])
                self.assertEqual(status != 0, "PARTIAL_REPLY" in answer["completeness"]["gaps"])
                self.assert_basis(answer, first)
                self.assertEqual([self.attribution("lexical"), self.attribution("callback-invoker")],
                                 [item["relation"]["attribution"] for item in answer["items"]])

    def test_unrecognized_delivery_and_timeout_failures_pass_through(self) -> None:
        failure = '{"type":"failure","cause":"unavailable"}'
        for status in (11, 124):
            with self.subTest(status=status):
                plan = [{"prefix": ["query"], "stdout": failure, "status": status}]
                result, _ = self.run_recipe(plan, "collect", *self.FLAGS)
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
                    result, calls = self.run_recipe(plan, "collect", *args, stdin=request)
                    self.assertEqual(0, result.returncode, result.stderr)
                    self.assertEqual(request, calls[0]["stdin"])
                    answer = json.loads(result.stdout)
                    rows = answer["items"]
                    self.assertEqual(["exact:v5:first", "exact:v5:second"], [item["ref"] for item in rows])
                    self.assertEqual(["first", "second"] if fields else [None, None], [item["name"] for item in rows])
                    self.assertEqual([bool(fields)] * 2, [bool(item["file"]) for item in rows])

    def test_a_query_file_takes_the_values_of_its_parameters(self) -> None:
        binds = ("--bind", "module=orders", "--bind=target=v1:class:shop.Order")
        for flags in (("--request", "-", *binds), (*binds, "--request=-")):
            with self.subTest(flags=flags):
                plan = [
                    fixture("fieldsFirst", "query", *flags),
                    fixture("fieldsLast", *self.NEXT, "--output", "symbols", "--fields", "name,location"),
                ]
                result, calls = self.run_recipe(plan, "collect", *flags, stdin=self.request("fields"))
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual(["query", *flags], calls[0]["argv"][:len(flags) + 1])
                self.assertNotIn("--retain", calls[0]["argv"])

    def test_a_request_document_takes_no_other_query_flag(self) -> None:
        for flags in (("--request", "-", "--all"), ("--all", "--request=-"), ("--request=a", "--request=b"),
                      ("--request", "-", "--bind", "a=b", "--in", "orders")):
            with self.subTest(flags=flags):
                result, calls = self.run_recipe([], "collect", *flags)
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertEqual("REQUEST_TAKES_ONE_FILE", json.loads(result.stdout)["failure"])
                self.assertEqual([], calls)

    def test_a_suffix_cannot_claim_to_cover_the_whole_retained_result(self) -> None:
        for case, window in (("rowSuffix", "row_window"), ("evidenceSuffix", "evidence_window")):
            with self.subTest(case=case):
                self.assertEqual(1, canonical(case)[window]["start"])
                args = ("--request", "-")
                result, calls = self.run_recipe([fixture(case, "query", *args)], "collect", *args,
                                                stdin=self.request(case))
                self.assertEqual(64, result.returncode, result.stderr)
                self.assertEqual({"type": "RECIPE_REJECTED", "failure": "COLLECT_REQUIRES_START"},
                                 json.loads(result.stdout))
                self.assertEqual(1, len(calls))

    def test_an_unsupported_paged_presentation_never_silently_switches_to_symbols(self) -> None:
        request = self.directory / "walk.json"
        request.write_text(self.request("traversal"))
        flags = ("--request=" + str(request),)
        result, _ = self.run_recipe([fixture("traversalFirst", "query", *flags)], "collect", *flags)
        self.assertEqual(64, result.returncode, result.stderr)
        self.assertIn("PAGE_OUTPUT_UNSUPPORTED", result.stdout + result.stderr)

    def test_declared_effect_only_invoker_keeps_its_rule_without_a_direct_caller(self) -> None:
        result, _ = self.run_recipe([fixture("invoker", "query", *self.FLAGS)], "collect", *self.FLAGS)
        self.assertEqual(0, result.returncode, result.stderr)
        answer = json.loads(result.stdout)
        self.assert_basis(answer, "invoker")
        self.assertEqual(1, answer["completeness"]["total"])
        self.assertEqual(self.attribution("callback-invoker"), answer["items"][0]["connections"][0]["attribution"])

    def test_in_place_and_deferred_proofs_stay_with_their_occurrences(self) -> None:
        proofs = ["callback-in-place-declared-effect", "callback-in-place-compiler-scan",
                  "callback-in-place-binary-contract", "callback-deferred"]
        plan = [fixture("proofs", "query")]
        args = ("collect", *self.FLAGS[:-1], "--declared-effects", "--output", "occurrences")
        result, _ = self.run_recipe(plan, *args)
        self.assertEqual(0, result.returncode, result.stderr)
        answer = json.loads(result.stdout)
        self.assert_basis(answer, "proofs")
        self.assertEqual([self.attribution(proof) for proof in proofs],
                         [item["relation"]["attribution"] for item in answer["items"]])
        result, _ = self.run_recipe(plan, *args, text=True)
        self.assertIn("CALLBACK_IN_PLACE (workspace rule acme-flow / flow.once)", result.stdout)
        self.assertIn("CALLBACK_IN_PLACE (COMPILER_SCAN, SCANNED_BODY)", result.stdout)
        self.assertIn("CALLBACK_IN_PLACE (BINARY_CONTRACT, ASSERTED_CONTRACT)", result.stdout)
        self.assertIn("CALLBACK_DEFERRED (REVIEWED_STANDARD_LIBRARY_CONTRACT)", result.stdout)


    def test_only_an_invoker_and_deferred_evidence_are_preserved_on_a_partial_occurrence(self) -> None:
        plan = [
            fixture("qualifiedOccurrence", "query", *self.FLAGS, "--output=occurrences", status=10),
            fixture("qualifiedEvidence", *self.NEXT, "--evidence-cursor", "0", "--output", "occurrences", status=10),
        ]
        args = ("collect", *self.FLAGS, "--output=occurrences")
        result, _ = self.run_recipe(plan, *args)
        self.assertEqual(10, result.returncode, result.stderr)
        projected = json.loads(result.stdout)
        completeness = projected["completeness"]
        self.assert_basis(projected, "qualifiedOccurrence")
        self.assertEqual(("PARTIAL", ["NOT_EXHAUSTIVE", "EVIDENCE_INCOMPLETE", "PARTIAL_REPLY"]),
                         (completeness["state"], completeness["gaps"]))
        edge = projected["items"][0]["relation"]
        self.assertEqual(self.attribution("callback-invoker"), edge["attribution"])
        self.assertEqual(canonical("qualifiedOccurrence")["items"][0]["relation"]["occurrence"], edge["occurrence"])
        result, _ = self.run_recipe(plan, *args, text=True)
        self.assertEqual(10, result.returncode)
        self.assertIn("Completeness: not complete: not exhaustive, evidence incomplete, partial reply", result.stdout)
        self.assertIn("CALLBACK_INVOKER (workspace rule acme-steps / steps.step)", result.stdout)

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
                result, _ = self.run_recipe(plan, "collect", *self.FLAGS)
                self.assertEqual(0, result.returncode, result.stderr)
                answer = json.loads(result.stdout)
                self.assertEqual(RESULT, answer["result"])
                row = answer["items"][ordinal]
                self.assertEqual(canonical((first, last)[ordinal])["items"][0], row)
                self.assertEqual("DEFERRED_DETAIL", row["type"])
                self.assertEqual(ordinal, row["detail"]["selector"]["ordinal"])
                self.assertEqual(self.attribution("callback-invoker"),
                                 answer["items"][1 - ordinal]["connections"][0]["attribution"])
                self.assertEqual(("PARTIAL", ["EVIDENCE_INCOMPLETE"]),
                                 (answer["completeness"]["state"], answer["completeness"]["gaps"]))
                result, _ = self.run_recipe(plan, "collect", *self.FLAGS, text=True)
                self.assertIn("Completeness: not complete: evidence incomplete", result.stdout)
                self.assertIn("DEFERRED_DETAIL", result.stdout)

    def test_a_retained_rejection_keeps_only_the_proof_model_from_the_question(self) -> None:
        detail = canonical("rejected")["rejection"]["detail"]
        self.assertTrue(detail["evidence"]["preview"])
        plan = [fixture("rejected", "query", *self.FLAGS, status=10)]
        result, _ = self.run_recipe(plan, "collect", *self.FLAGS)
        self.assertEqual(10, result.returncode, result.stderr)
        projected = json.loads(result.stdout)
        self.assertNotIn("completeness", projected)
        self.assertNotIn("items", projected)
        rejection = projected["document"]["rejection"]["detail"]
        self.assertEqual(detail["cause"], rejection["cause"])
        evidence = rejection["evidence"]
        self.assertNotIn("preview", evidence)
        self.assertEqual("RETAINED", evidence["type"])
        self.assertEqual(RESULT, evidence["result"])
        self.assertEqual({"proof_model"}, set(evidence["question"]))
        self.assertEqual(detail["evidence"]["question"]["proof_model"], evidence["question"]["proof_model"])

    def test_a_boundary_rejection_keeps_its_reason_and_recovery(self) -> None:
        # A workspace that cannot be prepared rejects at the managed workspace boundary, before any query. The guard
        # keeps the whole document, so its reason and recovery reach the agent instead of an empty partial answer.
        boundary = json.loads((FIXTURES / "answers.json").read_text())["boundaryRejected"]
        self.assertEqual(("REJECTED_DOCUMENT", "REJECTED", "MANAGED_WORKSPACE", "INVALID_GRADLE_HOME"),
                         (boundary["type"], boundary["document"]["status"], boundary["document"]["boundary"],
                          boundary["document"]["failure"]))
        plan = [fixture("boundaryRejected", "query", *self.FLAGS, status=4)]
        result, _ = self.run_recipe(plan, "collect", *self.FLAGS)
        self.assertEqual(4, result.returncode, result.stderr)
        self.assertEqual(boundary, json.loads(result.stdout))
        self.assertIn("GRADLE_USER_HOME", json.loads(result.stdout)["document"]["recovery"])

    def test_a_reply_rejection_without_a_document_keeps_its_failure(self) -> None:
        # The reply type, not a document field, marks a rejection; a REJECTED reply has no document to project.
        rejection = json.loads((FIXTURES / "answers.json").read_text())["inputRejected"]
        self.assertEqual(("REJECTED", "INVALID_ARGUMENTS"), (rejection["type"], rejection["failure"]))
        plan = [fixture("inputRejected", "query", *self.FLAGS, status=2)]
        result, _ = self.run_recipe(plan, "collect", *self.FLAGS)
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertEqual(rejection, json.loads(result.stdout))

    def test_empty_applied_rules_are_distinct_from_the_static_model(self) -> None:
        for name, flags in (("emptyEffectSet", self.FLAGS), ("static", self.FLAGS[:-1])):
            with self.subTest(name=name):
                plan = [fixture(name, "query", *flags)]
                result, _ = self.run_recipe(plan, "collect", *flags)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assert_basis(json.loads(result.stdout), name)
                result, _ = self.run_recipe(plan, "collect", *flags, text=True)
                self.assertNotIn("Weakest callback evidence", result.stdout)
                if name == "emptyEffectSet":
                    self.assertIn("Proof model: COMPILER_RESOLVED_DECLARED_EFFECTS_V1", result.stdout)
                    self.assertIn("Selected declared effect set acme-steps v1", result.stdout)
                    self.assertIn("no rules applied.", result.stdout)
                else:
                    self.assertIn("Proof model: COMPILER_RESOLVED_STATIC_V1", result.stdout)
                    self.assertNotIn("Selected declared effect set", result.stdout)


class CallSitesTest(KastRecipeCase):
    def test_the_relation_scope_reaches_kast_and_each_site_keeps_its_file_line_and_context(self) -> None:
        (self.directory / "src").mkdir(parents=True)
        reply = sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references", "--relation-in", "src", "--jq",
                            sites=[site("a.kt", 2, "call()", 0), site("b.kt", 1, "class B : A", 10, "TYPE")],
                            counts=(1, 2, 3, 4))
        result, _ = self.run_recipe([reply], "uses", "--ref", "exact:v5:A", "--relation-in", "src")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            {"completeness": json.loads(COMPLETENESS),
             "uses": [{"file": "a.kt", "line": 2, "context": "CODE"}, {"file": "b.kt", "line": 1, "context": "TYPE"}],
             "callable_reference_sites": [],
             "documentation_links": 1, "import_lines": 2, "callable_references": 3, "labels": 4},
            json.loads(result.stdout),
        )

    def test_callable_references_are_listed_apart_from_the_sites(self) -> None:
        reply = sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references", "--jq",
                            sites=[site("a.kt", 2, "call()", 0), site("a.kt", 5, "xs.forEach(::call)", 11,
                                                                       "CALLABLE_REFERENCE")])
        result, _ = self.run_recipe([dict(reply)], "uses", "--ref", "exact:v5:A")
        self.assertEqual(0, result.returncode, result.stderr)
        listed = json.loads(result.stdout)
        self.assertEqual(([{"file": "a.kt", "line": 2, "context": "CODE"}], [{"file": "a.kt", "line": 5}], 1),
                         (listed["uses"], listed["callable_reference_sites"], listed["callable_references"]))
        result, _ = self.run_recipe([dict(reply)], "uses", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["Uses: complete; 4 stored-lambda calls left out, 1 use and 1 callable reference:", "- a.kt: 2",
                          "Callable references to check on a signature change:", "- a.kt: 5",
                          "Left out: 0 documentation links, 0 imports, 0 labels."], result.stdout.splitlines())

    def test_a_references_only_answer_reports_them_in_the_first_line(self) -> None:
        reply = sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references", "--jq",
                            sites=[site("a.kt", 5, "first(::call)", 6, "CALLABLE_REFERENCE"),
                                   site("b.kt", 7, "second(::call)", 7, "CALLABLE_REFERENCE")])
        result, _ = self.run_recipe([reply], "uses", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["Uses: complete; 4 stored-lambda calls left out, 0 uses and 2 callable references.",
                          "Callable references to check on a signature change:", "- a.kt: 5", "- b.kt: 7",
                          "Left out: 0 documentation links, 0 imports, 0 labels."], result.stdout.splitlines())

    def test_a_refusal_from_kast_exits_as_a_recipe_refusal(self) -> None:
        refusal = '{"type":"RECIPE_REJECTED","failure":"LINE_UNAVAILABLE"}'
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "sites", "--ref", "exact:v5:A", "--omit-line-text", "--list-callable-references", "--jq"], "stdout": refusal, "status": 6}]
        result, _ = self.run_recipe(plan, "uses", "--ref", "exact:v5:A")
        self.assertEqual((64, refusal), (result.returncode, result.stdout.strip()))

    def test_a_partial_answer_passes_unchanged_with_its_status(self) -> None:
        partial = {"type": "PARTIAL", "document": {"status": "PARTIAL", "items": []}}
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "sites", "--ref", "exact:v5:A", "--omit-line-text", "--list-callable-references", "--jq"], "report": partial, "status": 10}]
        result, _ = self.run_recipe(plan, "uses", "--ref", "exact:v5:A")
        self.assertEqual((10, partial), (result.returncode, json.loads(result.stdout)))

    def test_flags_outside_the_relation_scope_are_refused(self) -> None:
        for flag in ("--in", "--accounted", "--list-callable-references"):
            with self.subTest(flag=flag):
                result, _ = self.run_recipe([], "uses", "--ref", "exact:v5:A", flag, "src")
                self.assertEqual(2, result.returncode)
                self.assertEqual("FLAG_UNKNOWN", json.loads(result.stdout)["failure"])

    def test_a_refusal_before_the_read_passes_unchanged_and_names_the_request_that_accepts_a_partial_answer(
        self,
    ) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "sites", "--ref", "exact:v5:A", "--omit-line-text", "--list-callable-references",
                            "--jq"], "stdout": KNOWN_PARTIAL_REFUSAL, "status": 10}]
        result, _ = self.run_recipe(plan, "uses", "--ref", "exact:v5:A")
        self.assertEqual((10, json.loads(KNOWN_PARTIAL_REFUSAL)), (result.returncode, json.loads(result.stdout)))
        result, _ = self.run_recipe(plan, "uses", "--ref", "exact:v5:A", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertIn("rerun_accepting_partial", result.stdout)
        self.assertIn("accepted_completeness: PARTIAL", result.stdout)

    def test_an_accepted_partial_answer_reaches_kast_and_lists_the_confirmed_sites_as_partial(self) -> None:
        completeness = with_gaps(COMPLETENESS, "OMISSIONS", "PARTIAL_REPLY").replace(
            '"omissions":0', '"omissions":1')
        # Kast exits 10 for a partial report, as it does for every partial answer.
        reply = {**sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references",
                               "--accepted-completeness=partial", "--jq", sites=[site("a.kt", 2, "call()", 0)],
                               completeness=completeness), "status": 10}
        for verb in ("uses",):
            with self.subTest(verb=verb):
                result, _ = self.run_recipe([dict(reply)], verb, "--ref", "exact:v5:A", "--accepted-completeness=partial")
                self.assertEqual(10, result.returncode, result.stderr)
                listed = json.loads(result.stdout)
                self.assertEqual(("PARTIAL", ["OMISSIONS", "PARTIAL_REPLY"]),
                                 (listed["completeness"]["state"], listed["completeness"]["gaps"]))
                self.assertEqual([{"file": "a.kt", "line": 2, "context": "CODE"}], listed["uses"])
        result, _ = self.run_recipe([dict(reply)], "uses", "--ref", "exact:v5:A", "--accepted-completeness=partial",
                                    text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual("Uses: not complete: 1 omission, partial reply; 4 stored-lambda calls left out, 1 use:",
                         result.stdout.splitlines()[0])

    def test_an_accepted_completeness_outside_complete_and_partial_runs_no_query(self) -> None:
        for flag in ("--accepted-completeness=qualified", "--accepted-completeness=PARTIAL"):
            with self.subTest(flag=flag):
                result, _ = self.run_recipe([], "uses", "--ref", "exact:v5:A", flag)
                self.assertEqual((2, "ACCEPTED_COMPLETENESS_INVALID"),
                                 (result.returncode, json.loads(result.stdout)["failure"]))


# A complete-only references query that Kast knows to be partial before its read, as `report sites` passes it.
KNOWN_PARTIAL_REFUSAL = json.dumps({
    "type": "REJECTED_DOCUMENT",
    "document": {
        "operation": "query.run", "status": "REJECTED",
        "rejection": {"type": "COMPLETION_UNPROVEN", "detail": {
            "header": {"stop": "TERMINAL_INCOMPLETE", "coverage": "PARTIAL", "confirmed_rows": {"type": "NOT_READ"},
                       "absence": "NOT_PROVEN",
                       "text": "Stopped: TERMINAL_INCOMPLETE. Coverage: PARTIAL. Confirmed rows: not read. "
                               "Absence is not proven."},
            "cause": {"type": "OMITTED_EVIDENCE"},
            "evidence": {"type": "REFUSED", "omissions": [{
                "subject": "exact:v5:A", "relation": "references",
                "evidence": {"provider": "INTELLIJ_REFERENCES_V2", "reason": "PROVIDER_INCOMPLETE",
                             "cause": {"type": "convention_search", "gap": {"type": "compiled_declaration"}}}}],
                "rerun_with": {"accepted_completeness": "PARTIAL"}}}},
        "next_action": "rerun_accepting_partial"}}, separators=(",", ":"))


EMPTY_COMPLETENESS = '{"state":"COMPLETE","failures":0,"omissions":0,"total":0,"excluded_callback_calls":0,"gaps":[]}'
PARTIAL_COMPLETENESS = (
    '{"state":"PARTIAL","failures":1,"omissions":0,"total":0,"excluded_callback_calls":0,'
    '"gaps":["NOT_EXHAUSTIVE","FAILURES","PARTIAL_REPLY"]}'
)


class DispatchSitesTest(KastRecipeCase):
    # Declaration rows are "ref|signature|name|file|start", after "kind|" for the subject: the signature variant is "qualified" with the qualified
    # name, a local variant such as LOCAL_FUNCTION with the simple name, or "unavailable". Site rows are
    # "file|candidate|context|target file|target start|owner|start"; a site binds to the target at that file and start.
    # The owner is "type/payload": "declaration/<qualified name>", "local/<enclosing qualified name>/<variant>/<name>",
    # "file/<context>", "unavailable/<cause>" or "none/".
    def plan(self, supers_completeness: str = EMPTY_COMPLETENESS, supers_rows: str = "",
             extra_sites: str = "") -> list[dict]:
        sites = ("src/main/Use.kt|candidate:v5:i|CODE|src/main/Store.kt|10|declaration/demo.viaInterface|;"
                 "src/test/UseTest.kt|candidate:v5:d|CODE|src/main/Disk.kt|20|declaration/demo.testViaDisk|;"
                 "src/main/Use.kt|candidate:v5:imp|IMPORT|src/main/Disk.kt|20|file/IMPORT|" + extra_sites)
        return [
            {"prefix": ["query", "--ref", "exact:v5:S", "--fields", "name,signature,location", "--retain"],
             "stdout": f'["null {RESULT}",{COMPLETENESS},["FUNCTION|exact:v5:S|qualified|demo.Store.save|src/main/Store.kt|10"]]'},
            {"prefix": ["query", "--ref", "exact:v5:S", "--relation", "supers", "--fields", "name,signature,location",
                        "--retain"],
             "stdout": f'["null {RESULT}",{supers_completeness},[{supers_rows}]]'},
            {"prefix": ["query", "--request"],
             "stdout": f'["null {RESULT}",{COMPLETENESS},["exact:v5:D|qualified|demo.DiskStore.save|src/main/Disk.kt|20",'
                       '"exact:v5:F|qualified|demo.FakeStore.save|src/test/Fake.kt|30"]]'},
            {"prefix": ["query", "--request"], "stdout": f'["null {RESULT}",{COMPLETENESS},"{sites}"]'},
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
            self.plan(), "uses", "--dispatch", "--ref", "exact:v5:S", "--impl-sources=production", "--impl-exclude",
            "*.Fake*", "--site-source-set", "main", "--site-source-set", "test")
        self.assertEqual(0, result.returncode, result.stderr)
        overrides = json.loads(calls[2]["request"])["request"]
        self.assertEqual([{"type": "WALK", "relation": "OVERRIDES",
                           "expansion_scope": {"type": "SOURCE_DOMAIN", "source_policy": "PRODUCTION_ONLY",
                                              "generated_sources": "INCLUDE"}},
                          {"type": "DISTINCT_SYMBOLS"}], overrides["steps"])
        self.assertEqual(["exact:v5:S"], overrides["source"]["symbol_refs"])
        sites = json.loads(calls[3]["request"])["request"]
        self.assertEqual(["exact:v5:S", "exact:v5:D"], sites["source"]["symbol_refs"])
        self.assertEqual([{"type": "EXPAND_RELATION", "relation": "REFERENCES",
                           "expansion_scope": {"type": "SOURCE_DOMAIN", "source_policy": "PRODUCTION_AND_TEST",
                                              "generated_sources": "INCLUDE", "source_sets": ["main", "test"]}}],
                         sites["steps"])
        self.assertEqual({
            "completeness": {"state": "COMPLETE", "gaps": []},
            "completeness_by_list": {"supers": json.loads(EMPTY_COMPLETENESS), "overrides": json.loads(COMPLETENESS),
                         "uses": json.loads(COMPLETENESS)},
            "subject": "demo.Store.save",
            "targets": [{"target": "demo.Store.save", "role": "subject", "file": "src/main/Store.kt"},
                        {"target": "demo.DiskStore.save", "role": "override", "file": "src/main/Disk.kt"}],
            "excluded_overrides": [{"target": "demo.FakeStore.save", "file": "src/test/Fake.kt",
                                    "reason": "EXCLUDED"}],
            "uses": [{"file": "src/main/Use.kt", "line": 2, "context": "CODE", "target": "demo.Store.save",
                       "target_role": "subject", "caller": "demo.viaInterface"},
                      {"file": "src/test/UseTest.kt", "line": 1, "context": "CODE", "target": "demo.DiskStore.save",
                       "target_role": "override", "caller": "demo.testViaDisk"}],
            "callable_reference_sites": [],
            "documentation_links": 0, "import_lines": 1, "callable_references": 0, "labels": 0,
        }, json.loads(result.stdout))

    def test_callable_references_are_listed_apart_by_file_and_line(self) -> None:
        self.write_sources()
        # Offset 13 is the start of line 2 of Use.kt, after "package demo\n".
        reference = ";src/main/Use.kt|candidate:v5:r|CALLABLE_REFERENCE|src/main/Store.kt|10|declaration/demo.viaInterface|13"
        result, _ = self.run_recipe(self.plan(extra_sites=reference), "uses", "--dispatch", "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        listed = json.loads(result.stdout)
        self.assertEqual(([{"file": "src/main/Use.kt", "line": 2}], 1, 2),
                         (listed["callable_reference_sites"], listed["callable_references"], len(listed["uses"])))
        text, _ = self.run_recipe(self.plan(extra_sites=reference), "uses", "--dispatch", "--ref", "exact:v5:S",
                                  text=True)
        self.assertEqual(0, text.returncode, text.stderr)
        self.assertIn("Uses, 2 uses and 1 callable reference:", text.stdout.splitlines())
        self.assertIn("- src/main/Use.kt: 2", text.stdout.splitlines())

    def test_package_flags_scope_each_hop_by_the_destination_package(self) -> None:
        # A package spans source roots, so it scopes a hop where one --site-in directory cannot.
        self.write_sources()
        result, calls = self.run_recipe(
            self.plan(), "uses", "--dispatch", "--ref", "exact:v5:S", "--impl-package", "demo",
            "--site-package", "demo.web")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"type": "SOURCE_DOMAIN", "source_policy": "PRODUCTION_AND_TEST",
                          "generated_sources": "INCLUDE", "package_name": "demo"},
                         json.loads(calls[2]["request"])["request"]["steps"][0]["expansion_scope"])
        self.assertEqual({"type": "SOURCE_DOMAIN", "source_policy": "PRODUCTION_AND_TEST",
                          "generated_sources": "INCLUDE", "package_name": "demo.web"},
                         json.loads(calls[3]["request"])["request"]["steps"][0]["expansion_scope"])

    def test_a_package_that_is_a_path_is_refused_before_kast_runs(self) -> None:
        result, calls = self.run_recipe([], "uses", "--dispatch", "--ref", "exact:v5:S", "--site-package",
                                        "org/example/web")
        self.assertEqual(2, result.returncode)
        self.assertEqual("PACKAGE_NAME_INVALID", json.loads(result.stdout)["failure"])
        self.assertEqual([], calls)

    def test_supers_become_targets_and_the_workspace_domain_has_no_scope(self) -> None:
        # Selecting an implementation climbs to the declaration it implements; its uses can dispatch here.
        self.write_sources()
        plan = self.plan(supers_rows='"exact:v5:I|qualified|demo.Store.save|src/main/Store.kt|10"')
        plan[0]["stdout"] = f'["null {RESULT}",{COMPLETENESS},["FUNCTION|exact:v5:S|qualified|demo.DiskStore.save|src/main/Disk.kt|20"]]'
        plan[2]["stdout"] = f'["null {RESULT}",{EMPTY_COMPLETENESS},[]]'
        result, calls = self.run_recipe(plan, "uses", "--dispatch", "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("expansion_scope", calls[2]["request"])
        self.assertNotIn("expansion_scope", calls[3]["request"])
        self.assertEqual(["exact:v5:S", "exact:v5:I"], json.loads(calls[3]["request"])["request"]["source"]["symbol_refs"])
        document = json.loads(result.stdout)
        self.assertEqual([{"target": "demo.DiskStore.save", "role": "subject", "file": "src/main/Disk.kt"},
                          {"target": "demo.Store.save", "role": "super", "file": "src/main/Store.kt"}],
                         document["targets"])
        self.assertEqual(["super", "subject"], [site["target_role"] for site in document["uses"]])

    def test_a_qualified_part_leaves_the_answer_incomplete(self) -> None:
        self.write_sources()
        result, _ = self.run_recipe(self.plan(supers_completeness=PARTIAL_COMPLETENESS), "uses", "--dispatch", "--ref",
                                    "exact:v5:S")
        # A partial answer exits 10, as every agent command does, and names each gap of its lists once.
        self.assertEqual(10, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual({"state": "PARTIAL", "gaps": json.loads(PARTIAL_COMPLETENESS)["gaps"]}, document["completeness"])
        self.assertEqual(json.loads(PARTIAL_COMPLETENESS), document["completeness_by_list"]["supers"])

    def test_a_local_override_is_a_target_labelled_by_its_signature_variant_and_its_sites_bind_to_it(self) -> None:
        # An override inside an anonymous object is a compiler-resolved declaration without a qualified name.
        self.write_sources()
        local_source = ("fun local() {\n    val store = object : Store {\n        override fun save() = Unit\n    }\n"
                        "    store.save()\n}\n")
        (self.directory / "src/test/LocalTest.kt").write_text(local_source)
        local_start = local_source.index("override fun save")
        call_start = local_source.index("store.save()") + len("store.")
        plan = self.plan()
        plan[2]["stdout"] = (f'["null {RESULT}",{COMPLETENESS},["exact:v5:D|qualified|demo.DiskStore.save|src/main/Disk.kt|20",'
                             f'"exact:v5:L|LOCAL_FUNCTION|save|src/test/LocalTest.kt|{local_start}"]]')
        sites = (f"src/test/LocalTest.kt|candidate:v5:l|CODE|src/test/LocalTest.kt|{local_start}|declaration/demo.local|{call_start}")
        plan[3]["stdout"] = f'["null {RESULT}",{COMPLETENESS},"{sites}"]'
        del plan[4:]
        result, calls = self.run_recipe(plan, "uses", "--dispatch", "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["exact:v5:S", "exact:v5:D", "exact:v5:L"],
                         json.loads(calls[3]["request"])["request"]["source"]["symbol_refs"])
        document = json.loads(result.stdout)
        label = "local function save at src/test/LocalTest.kt:3"
        self.assertEqual({"target": label, "role": "override", "file": "src/test/LocalTest.kt"}, document["targets"][2])
        self.assertEqual([{"file": "src/test/LocalTest.kt", "line": 5, "context": "CODE", "target": label,
                           "target_role": "override", "caller": "demo.local"}], document["uses"])
        self.assertEqual({"state": "COMPLETE", "gaps": []}, document["completeness"])

    def test_include_patterns_name_qualified_declarations_so_a_local_override_is_not_included(self) -> None:
        self.write_sources()
        (self.directory / "src/test/LocalTest.kt").write_text("val store = object : Store {\n    override fun save() = Unit\n}\n")
        plan = self.plan()
        plan[2]["stdout"] = (f'["null {RESULT}",{COMPLETENESS},["exact:v5:D|qualified|demo.DiskStore.save|src/main/Disk.kt|20",'
                             '"exact:v5:L|LOCAL_FUNCTION|save|src/test/LocalTest.kt|33"]]')
        result, calls = self.run_recipe(plan, "uses", "--dispatch", "--ref", "exact:v5:S", "--impl-include", "*.DiskStore.*")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([{"target": "local function save at src/test/LocalTest.kt:2", "file": "src/test/LocalTest.kt",
                           "reason": "NOT_INCLUDED"}], json.loads(result.stdout)["excluded_overrides"])
        self.assertEqual(["exact:v5:S", "exact:v5:D"], json.loads(calls[3]["request"])["request"]["source"]["symbol_refs"])

    def test_a_declaration_without_a_signature_is_still_refused(self) -> None:
        plan = self.plan()[:3]
        plan[2]["stdout"] = f'["null {RESULT}",{COMPLETENESS},["exact:v5:M|unavailable|save|src/main/M.kt|5"]]'
        result, _ = self.run_recipe(plan, "uses", "--dispatch", "--ref", "exact:v5:S")
        self.assertEqual(64, result.returncode)
        self.assertEqual({"type": "RECIPE_REJECTED", "failure": "SIGNATURE_UNAVAILABLE"}, json.loads(result.stdout))

    def test_a_site_bound_to_no_listed_target_is_refused(self) -> None:
        self.write_sources()
        plan = self.plan()
        plan[3]["stdout"] = f'["null {RESULT}",{COMPLETENESS},"src/main/Use.kt|candidate:v5:i|CODE|src/main/Other.kt|10|declaration/demo.x|"]'
        del plan[4:]
        result, _ = self.run_recipe(plan, "uses", "--dispatch", "--ref", "exact:v5:S")
        self.assertEqual(64, result.returncode)
        self.assertEqual("TARGET_UNRECOGNIZED", json.loads(result.stdout)["failure"])

    def subject_of_kind(self, kind: str) -> subprocess.CompletedProcess:
        """dispatch-sites on a subject of KIND, with no relation read planned: one would fail the fake as unexpected."""
        plan = self.plan()[:1]
        plan[0]["stdout"] = f'["null {RESULT}",{COMPLETENESS},["{kind}|exact:v5:S|qualified|demo.Store|src/main/Store.kt|10"]]'
        result, calls = self.run_recipe(plan, "uses", "--dispatch", "--ref", "exact:v5:S")
        self.assertEqual(1, len(calls))
        return result

    def test_a_subject_that_cannot_be_overridden_is_refused_before_any_relation_read(self) -> None:
        for kind in ("CLASSLIKE", "CONSTRUCTOR", "ENUM_ENTRY", "TYPE_ALIAS"):
            with self.subTest(kind=kind):
                result = self.subject_of_kind(kind)
                self.assertEqual(64, result.returncode)
                self.assertEqual({"type": "RECIPE_REJECTED", "failure": "SUBJECT_NOT_OVERRIDABLE", "kind": kind,
                                  "recovery": "Select a function or a property. For a class, interface, object or "
                                              "type alias, select each member whose calls you need."},
                                 json.loads(result.stdout))

    def test_a_subject_kind_the_recipe_does_not_know_is_refused(self) -> None:
        result = self.subject_of_kind("receiver")
        self.assertEqual(64, result.returncode)
        self.assertEqual({"type": "RECIPE_REJECTED", "failure": "SUBJECT_KIND_UNRECOGNIZED"}, json.loads(result.stdout))

    def test_a_property_subject_is_read_like_a_function(self) -> None:
        self.write_sources()
        plan = self.plan()
        plan[0]["stdout"] = plan[0]["stdout"].replace("FUNCTION|", "PROPERTY|")
        result, _ = self.run_recipe(plan, "uses", "--dispatch", "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("demo.Store.save", json.loads(result.stdout)["subject"])

    def site_plan(self, owner: str) -> list[dict]:
        plan = self.plan()
        plan[3]["stdout"] = f'["null {RESULT}",{COMPLETENESS},"src/main/Use.kt|candidate:v5:i|CODE|src/main/Store.kt|10|{owner}|"]'
        del plan[5:]
        return plan

    def test_a_use_owned_by_a_local_declaration_names_its_enclosing_declaration_and_the_local(self) -> None:
        # A val in a function body has no qualified name: the site names the function that contains it, and the val.
        self.write_sources()
        result, _ = self.run_recipe(self.site_plan("local/demo.Holder.run/LOCAL_PROPERTY/held"), "uses", "--dispatch",
                                    "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([{"file": "src/main/Use.kt", "line": 2, "context": "CODE", "target": "demo.Store.save",
                           "target_role": "subject", "caller": "demo.Holder.run", "local_owner": "local property held"}],
                         json.loads(result.stdout)["uses"])
        for owner, label in (("local/demo.Holder.run/LOCAL_FUNCTION/use", "local function use"),
                             ("local/demo.Holder.run/ANONYMOUS_OBJECT/<anonymous-object>", "anonymous object")):
            result, _ = self.run_recipe(self.site_plan(owner), "uses", "--dispatch", "--ref", "exact:v5:S")
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(label, json.loads(result.stdout)["uses"][0]["local_owner"])

    def test_a_use_whose_owner_kast_could_not_prove_keeps_kasts_cause(self) -> None:
        self.write_sources()
        result, _ = self.run_recipe(self.site_plan("unavailable/ENCLOSING_DECLARATION_UNAVAILABLE"), "uses", "--dispatch",
                                    "--ref", "exact:v5:S")
        self.assertEqual(0, result.returncode, result.stderr)
        site = json.loads(result.stdout)["uses"][0]
        self.assertEqual("", site["caller"])
        self.assertEqual("ENCLOSING_DECLARATION_UNAVAILABLE", site["owner_unavailable"])

    def test_an_owner_type_or_local_variant_the_recipe_does_not_know_is_refused(self) -> None:
        self.write_sources()
        for owner, reason in (("unrecognized/shared-owned", "OWNER_UNRECOGNIZED"),
                              ("declaration/", "OWNER_UNRECOGNIZED"),
                              ("local//LOCAL_PROPERTY/held", "OWNER_UNRECOGNIZED"),
                              ("local/demo.Holder.run/LOCAL_CLASS/Held", "SIGNATURE_UNRECOGNIZED")):
            # The owner is read before the site's line, so no source read follows.
            result, _ = self.run_recipe(self.site_plan(owner)[:4], "uses", "--dispatch", "--ref", "exact:v5:S")
            self.assertEqual(64, result.returncode, owner)
            self.assertEqual(reason, json.loads(result.stdout)["failure"], owner)

    def test_unrepresentable_values_and_repeated_policies_are_refused_before_kast(self) -> None:
        result, _ = self.run_recipe([], "uses", "--dispatch", "--ref", "exact:v5:S", "--impl-exclude", 'a"b')
        self.assertEqual(2, result.returncode)
        self.assertEqual("VALUE_NOT_REPRESENTABLE", json.loads(result.stdout)["failure"])
        result, _ = self.run_recipe([], "uses", "--dispatch", "--ref", "exact:v5:S", "--site-sources=production",
                                    "--site-sources=test")
        self.assertEqual((2, "FLAG_REPEATED"), (result.returncode, json.loads(result.stdout)["failure"]))
        for value, reason in (("--impl-sources=production-only", "SOURCES_INVALID"),
                              ("--site-generated=excluded", "GENERATED_INVALID")):
            with self.subTest(value=value):
                result, _ = self.run_recipe([], "uses", "--dispatch", "--ref", "exact:v5:S", value)
                refusal = json.loads(result.stdout)
                self.assertEqual((2, reason, value), (result.returncode, refusal["failure"],
                                                      f"{refusal['flag']}={refusal['value']}"))
        result, _ = self.run_recipe([], "uses", "--dispatch", "--ref", "exact:v5:S", "--impl-sources=")
        self.assertEqual((2, "FLAG_VALUE_MISSING"), (result.returncode, json.loads(result.stdout)["failure"]))

    def test_the_retired_scope_flags_of_dispatch_are_usage_errors(self) -> None:
        for flag in ("--impl-production-only", "--impl-tests-only", "--impl-exclude-generated",
                     "--site-production-only", "--site-tests-only", "--site-exclude-generated"):
            with self.subTest(flag=flag):
                result, calls = self.run_recipe([], "uses", "--dispatch", "--ref", "exact:v5:S", flag)
                refusal = json.loads(result.stdout)
                self.assertEqual((2, "FLAG_UNKNOWN", "uses --dispatch", flag, []), (
                    result.returncode, refusal["failure"], refusal["command"], refusal["flag"], calls))


class DeclarationSelectorTest(KastRecipeCase):
    def setUp(self) -> None:
        super().setUp()
        # Each line has five UTF-16 units and six bytes. The two declarations are lines 10 to 15 and lines 42 to 50.
        (self.directory / "A File.kt").write_text("// é\n" * 60)
        self.discovery = {
            "prefix": ["query", "--name", "submit", "--in", "A File.kt"],
            "stdout": f'["null {RESULT}",{COMPLETENESS},["exact:v5:A@45@74","exact:v5:B@205@249"]]',
        }

    def test_line_selects_second_ref_and_preserves_relation_scope(self) -> None:
        (self.directory / "src").mkdir(parents=True)
        sites = sites_reply("exact:v5:B", "--omit-line-text", "--list-callable-references", "--relation-in", "src", "--jq")
        result, _ = self.run_recipe([self.discovery, sites], "uses", "--relation-in", "src",
                                    "--file", "A File.kt", "--line", "44", "--name", "submit")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([], json.loads(result.stdout)["uses"])

    def test_a_line_in_a_file_shorter_than_the_declaration_comes_from_kast(self) -> None:
        (self.directory / "A File.kt").write_text("// é\n")
        lines = [{"prefix": ["source", "read", "--ref", "exact:v5:A"], "stdout": "[10,15]"},
                 {"prefix": ["source", "read", "--ref", "exact:v5:B"], "stdout": "[42,50]"}]
        arguments = ("uses", "--file", "A File.kt", "--line", "44", "--name", "submit")
        sites = sites_reply("exact:v5:B", "--omit-line-text", "--list-callable-references")
        result, _ = self.run_recipe([self.discovery, *lines, sites], *arguments)
        self.assertEqual(0, result.returncode, result.stdout)
        # Kast withholds the text and the lines of a declaration over its byte limit.
        withheld = {**lines[0], "stdout": "[null,null]", "status": 11}
        result, _ = self.run_recipe([self.discovery, withheld], *arguments)
        self.assertEqual((64, "LINE_UNAVAILABLE"), (result.returncode, json.loads(result.stdout)["failure"]))

    def test_a_ref_with_a_digest_segment_is_selected_unchanged(self) -> None:
        # Kast 0.0.5209 issues `exact:v3:PAYLOAD:DIGEST`; the selector once refused the second colon.
        ref = "exact:v3:eyJyb290Ijoi-_x:3fb545b5e546"
        self.discovery["stdout"] = f'["null {RESULT}",{COMPLETENESS},["{ref}@45@74"]]'
        sites = sites_reply(ref, "--omit-line-text", "--list-callable-references")
        result, _ = self.run_recipe([self.discovery, sites], "uses", "--file", "A File.kt", "--name", "submit")
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertEqual([], json.loads(result.stdout)["uses"])

    def test_multiple_matches_or_missing_line_returns_every_choice(self) -> None:
        candidates = [
            {"location": "A File.kt:10", "signature": {"value_parameters": []}, "ref": "exact:v5:A"},
            {"location": "A File.kt:42", "signature": {"value_parameters": ["kotlin/Int"]}, "ref": "exact:v5:B"},
        ]
        details = [{"prefix": ["query", "--ref", c["ref"]], "stdout": json.dumps(c)} for c in candidates]
        both = self.locals_discovery("exact:v5:A@45@74", "exact:v5:B@205@249")
        for flags, reason, searches in [([], "AMBIGUOUS_DECLARATION", [self.discovery]),
                                        (["--line", "41"], "NO_DECLARATION_AT_LINE", [self.discovery, both])]:
            result, _ = self.run_recipe([*searches, *details],
                                        "collect", "--name", "submit", "--file", "A File.kt", *flags)
            self.assertEqual(64, result.returncode)
            self.assertEqual({"type": "RECIPE_REJECTED", "failure": reason, "candidates": candidates},
                             json.loads(result.stdout))

    def test_each_candidate_is_named_like_a_relation_row(self) -> None:
        def signature(owner: str, parameters: list[str]) -> dict:
            return {"type": "FUNCTION", "qualified_identity": f"demo.{owner}.submit",
                    "receiver": {"type": "absent"}, "context_receivers": [], "value_parameters": parameters,
                    "type_parameter_count": 0}
        candidates = [
            {"location": "A File.kt:10", "signature": signature("Queue", []), "ref": "exact:v5:A"},
            {"location": "A File.kt:42", "signature": signature("Store", ["kotlin/Int", "demo/Order"]),
             "ref": "exact:v5:B"},
        ]
        details = [{"prefix": ["query", "--ref", c["ref"]], "stdout": json.dumps(c)} for c in candidates]
        result, _ = self.run_recipe([self.discovery, *details],
                                    "collect", "--name", "submit", "--file", "A File.kt", text=True)
        self.assertEqual((64, "Refused: AMBIGUOUS_DECLARATION.\n"
                              "Candidates:\n"
                              "  - demo.Queue.submit() at A File.kt:10, ref exact:v5:A\n"
                              "  - demo.Store.submit(Int, Order) at A File.kt:42, ref exact:v5:B\n"),
                         (result.returncode, result.stdout))

    def test_offset_copies_the_single_ref_and_empty_selection_stops(self) -> None:
        discovery = {"prefix": ["query", "--file", "A File.kt", "--offset", "0"],
                     "stdout": f'["null {RESULT}",{COMPLETENESS},["exact:v5:A@0@4"]]'}
        sites = sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references")
        result, _ = self.run_recipe([discovery, sites], "uses", "--file", "A File.kt", "--offset", "0")
        self.assertEqual(0, result.returncode)
        selected = {"prefix": ["query", "--ref", "exact:v5:A", "--fields", "name,signature,location"],
                    "stdout": f'["null {RESULT}",{COMPLETENESS},[{{"name":"submit"}}]]'}
        result, _ = self.run_recipe([discovery, selected], "collect", "--file", "A File.kt", "--offset", "0")
        self.assertEqual("submit", json.loads(result.stdout)["items"][0]["name"])
        discovery["stdout"] = f'["null {RESULT}",{COMPLETENESS},[]]'
        result, _ = self.run_recipe([discovery], "uses", "--file", "A File.kt", "--offset", "0")
        self.assertEqual(64, result.returncode)
        self.assertEqual("NO_DECLARATION", json.loads(result.stdout)["failure"])

    def locals_discovery(self, *placed: str) -> dict:
        refs = ",".join(f'"{ref}"' for ref in placed)
        return {"prefix": ["query", "--name", "submit", "--in", "A File.kt", "--locals"],
                "stdout": f'["null {RESULT}",{COMPLETENESS},[{refs}]]'}

    def test_a_local_declaration_is_searched_only_without_another_match(self) -> None:
        local = "exact:v5:L@100@130"  # lines 21 to 26
        sites = sites_reply("exact:v5:L", "--omit-line-text", "--list-callable-references")
        empty = {**self.discovery, "stdout": f'["null {RESULT}",{COMPLETENESS},[]]'}
        for first, found, flags in [
            (empty, [local], []),
            (empty, [local], ["--line", "22"]),
            (self.discovery, ["exact:v5:A@45@74", local, "exact:v5:B@205@249"], ["--line", "22"]),
        ]:
            with self.subTest(flags=flags):
                result, calls = self.run_recipe([first, self.locals_discovery(*found), sites],
                                                "uses", "--name", "submit", "--file", "A File.kt", *flags)
                self.assertEqual(0, result.returncode, result.stdout)
                self.assertEqual(3, len(calls))
        sites = sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references")
        result, calls = self.run_recipe([self.discovery, sites],
                                        "uses", "--name", "submit", "--file", "A File.kt", "--line", "11")
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertFalse(any("--locals" in call["argv"] for call in calls))

    def test_two_local_declarations_are_ambiguous_and_an_incomplete_search_selects_neither(self) -> None:
        empty = {**self.discovery, "stdout": f'["null {RESULT}",{COMPLETENESS},[]]'}
        found = self.locals_discovery("exact:v5:A@45@74", "exact:v5:B@205@249")
        candidates = [{"location": f"A File.kt:{line}", "signature": {}, "ref": f"exact:v5:{ref}"}
                      for ref, line in [("A", 10), ("B", 42)]]
        details = [{"prefix": ["query", "--ref", c["ref"]], "stdout": json.dumps(c)} for c in candidates]
        arguments = ("uses", "--name", "submit", "--file", "A File.kt")
        result, _ = self.run_recipe([empty, found, *details], *arguments)
        self.assertEqual((64, {"type": "RECIPE_REJECTED", "failure": "AMBIGUOUS_DECLARATION", "candidates": candidates}),
                         (result.returncode, json.loads(result.stdout)))
        partial = {**found, "stdout": with_gaps(found["stdout"], "NOT_EXHAUSTIVE")}
        result, _ = self.run_recipe([empty, partial], *arguments)
        self.assertEqual((64, "SELECTION_INCOMPLETE"), (result.returncode, json.loads(result.stdout)["failure"]))

    def test_empty_name_selection_stops_with_a_source_set_recovery(self) -> None:
        self.discovery["stdout"] = f'["null {RESULT}",{COMPLETENESS},[]]'
        result, calls = self.run_recipe([self.discovery, self.locals_discovery()],
                                        "uses", "--name", "submit", "--file", "A File.kt")
        self.assertEqual(64, result.returncode)
        rejection = json.loads(result.stdout)
        self.assertEqual(("RECIPE_REJECTED", "NO_DECLARATION"), (rejection["type"], rejection["failure"]))
        self.assertIn("--source-set SET", rejection["recovery"])
        self.assertIn("--relation-source-set SET", rejection["recovery"])
        self.assertEqual([False, True], ["--locals" in call["argv"] for call in calls])

    def test_a_compiler_generated_name_stops_with_the_owning_class_recovery(self) -> None:
        self.discovery["stdout"] = ('{"type":"REJECTED_DOCUMENT","document":{"status":"REJECTED","rejection":'
                                    '{"type":"EXECUTION_REJECTED","reason":"DISCOVERY_NAME_COMPILER_GENERATED"},'
                                    '"next_action":"CORRECT_REQUEST"}}')
        self.discovery["status"] = 2
        result, calls = self.run_recipe([self.discovery], "uses", "--name", "submit", "--file", "A File.kt")
        self.assertEqual(64, result.returncode, result.stdout)
        rejection = json.loads(result.stdout)
        self.assertEqual(("RECIPE_REJECTED", "COMPILER_GENERATED"), (rejection["type"], rejection["failure"]))
        self.assertIn("data class", rejection["explanation"])
        self.assertIn("no source declaration", rejection["explanation"])
        self.assertIn("--kind class", rejection["recovery"])
        advertised = RECIPE.read_text(encoding="utf-8")
        for command in re.findall(r"(?:: |then )([a-z][a-z-]*) --(?:name|ref)\b", rejection["recovery"]):
            self.assertTrue(f"  kast {command} " in advertised or f"  kast recipe {command} " in advertised,
                            f"recovery names an unsupported command: {command}")
        self.assertEqual(1, len(calls))

    def test_incomplete_selection_cannot_authorize_a_relation(self) -> None:
        self.discovery["stdout"] = with_gaps(self.discovery["stdout"], "NOT_EXHAUSTIVE")
        result, _ = self.run_recipe([self.discovery], "uses", "--name", "submit", "--file", "A File.kt")
        self.assertEqual(64, result.returncode)
        self.assertEqual("SELECTION_INCOMPLETE", json.loads(result.stdout)["failure"])


FIND_FIELDS = ["--fields", "name,signature,location", "--retain"]
VALUE_ROW = "exact:v5:A|demo.value|a.kt|0|15|4|FUNCTION"


class FindTest(KastRecipeCase):
    def declarations(self, *rows: str) -> dict:
        items = ",".join(f'"{row}"' for row in rows)
        return {"prefix": ["query", "--name", "value", *FIND_FIELDS], "stdout": f'["null {RESULT}",{COMPLETENESS},[{items}]]'}

    def while_query_blocked(
        self,
        plan: list[dict],
        *args: str,
        preview: bool = False,
        terminal: tuple[TextIO, TextIO] | None = None,
        status: int = 0,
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
        self.assertEqual(status, process.returncode, stderr)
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
        # Text matches without a declaration leave the answer partial, so it exits 10.
        self.assertEqual(10, piped.returncode, piped.stderr)
        self.assertEqual("", piped.stderr)
        master, slave = os.openpty()
        with os.fdopen(master, "r", encoding="utf-8") as reader, os.fdopen(slave, "w") as terminal:
            first, answer = self.while_query_blocked(
                [self.declarations()], "value", terminal=(reader, terminal), status=10
            )
        self.assertEqual("value: text matches only (compiler pending) — a.kt:1\n", first)
        self.assertEqual(piped.stdout.splitlines(keepends=True)[0], answer)

    def test_preview_gives_scoped_text_locations_before_the_compiler_answers(self) -> None:
        (self.directory / "other.kt").write_text("val value = 0")
        (self.directory / "src").mkdir()
        (self.directory / "src/a.kt").write_text("// value private text\n// value\n")
        first, answer = self.while_query_blocked(
            [self.declarations()], "value", "--preview", "--relation-in", "src",
            "--max-uses", "1", "--json",
            preview=True, status=10,
        )
        self.assertEqual("value: text matches only (compiler pending) — src/a.kt:1\n", first)
        document = json.loads(answer)
        self.assertEqual({"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE"]}, document["completeness"])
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

    def test_incomplete_selection_previews_its_proven_declaration(self) -> None:
        incomplete = self.declarations(VALUE_ROW)
        incomplete["stdout"] = with_gaps(incomplete["stdout"], "NOT_EXHAUSTIVE")
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        result, _ = self.run_recipe([incomplete, self.uses_at("")], "find", "value", "--preview")
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual("SELECTION_INCOMPLETE", json.loads(result.stdout)["rejected"])
        self.assertEqual("value: text matches only (compiler pending) — a.kt:1\n"
                         "value: compiler found a declaration at a.kt:1 (uses pending)\n", result.stderr)

    def test_preview_limits_locations_and_leaves_the_final_answer_unchanged(self) -> None:
        (self.directory / "hits.kt").write_text("// value in a comment\n" * 5)
        (self.directory / "unsafe\x1b.kt").write_text("// value\n")
        plain, _ = self.run_recipe([self.declarations()], "find", "value", "--max-uses", "all")
        self.assertEqual(10, plain.returncode, plain.stderr)
        self.assertEqual("", plain.stderr)
        first, answer = self.while_query_blocked(
            [self.declarations()], "value", "--preview", "--max-uses", "all", "--json",
            preview=True, status=10,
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
        broken = self.directory / "rg"
        broken.write_text("#!/bin/sh\nexit 2\n")
        broken.chmod(0o700)
        with patch.dict(os.environ, PATH=f"{self.directory}{os.pathsep}{os.environ['PATH']}"):
            failed, _ = self.run_recipe([self.declarations()], "find", "value", "--preview")
        self.assertEqual(64, failed.returncode)
        self.assertEqual("TEXT_SEARCH_FAILED", json.loads(failed.stdout)["failure"])
        self.assertEqual("", failed.stderr)
        self.assertEqual([], list(self.directory.glob("kast-find*")))

    def test_prints_the_first_answer_while_the_second_query_is_pending(self) -> None:
        other = {
            "prefix": ["query", "--name", "other", *FIND_FIELDS],
            "stdout": f'["null {RESULT}",{COMPLETENESS},[]]',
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
        row = f"exact:v5:A|demo.value|a.kt|0|{end}|{offset}|FUNCTION"
        result, _ = self.run_recipe([self.declarations(row), self.uses_at("")],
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
                row = f"exact:v5:A|demo.value|a.kt|{start}|{start + 15}|{start + 4}|FUNCTION"
                result, _ = self.run_recipe([self.declarations(row), self.uses_at("")],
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
                row = f"exact:v5:A|demo.value|a.kt|{start}|{start + len(body)}|{start + 4}|FUNCTION"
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
        self.assertIn("start_inclusive", projection)
        self.assertIn("end_inclusive", projection)
        for output in ("", "not a range", "[4,null]", "[3,2]", "[0,5]", "[2,4,6]"):
            with self.subTest(output=output):
                invalid = {**bounds, "stdout": output}
                result, _ = self.run_recipe([self.declarations(VALUE_ROW), invalid], "find", "value")
                self.assertEqual((64, "LINE_UNAVAILABLE"), (result.returncode, json.loads(result.stdout)["failure"]))
        failure = {**bounds, "stdout": '{"type":"lost"}', "status": 4}
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), failure], "find", "value")
        self.assertEqual((4, failure["stdout"]), (result.returncode, result.stdout.strip()))

    def test_a_partial_use_list_keeps_its_confirmed_uses_and_leaves_the_declaration_incomplete(self) -> None:
        source = "fun value() = 1\nval x = value()\n"
        (self.directory / "b.kt").write_text(source)
        row = f"exact:v5:A|demo.value|b.kt|0|15|4|FUNCTION"
        uses = self.uses_at(source, "value()\n")
        uses["report"]["completeness"] = json.loads(with_gaps(COMPLETENESS, "PARTIAL_REPLY"))
        uses["status"] = 10
        result, _ = self.run_recipe([self.declarations(row), uses], "find", "value", "--accepted-completeness=partial")
        # A partial answer exits 10, as every agent command does.
        self.assertEqual(10, result.returncode, result.stderr)
        answer = json.loads(result.stdout)
        partial = {"state": "PARTIAL", "gaps": ["PARTIAL_REPLY"]}
        self.assertEqual(partial, answer["completeness"])
        self.assertEqual([partial], [declaration["completeness"] for declaration in answer["declarations"]])
        self.assertNotIn("rejected", answer["declarations"][0])
        self.assertEqual(1, answer["declarations"][0]["uses_total"])

    def test_a_single_file_scope_keeps_the_path_for_each_text_match(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n// value\n")
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), self.uses_at("")],
                                    "find", "value", "--relation-in", "a.kt", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"a.kt": ["2: // value"]}, json.loads(result.stdout)["text_only"])

    def test_a_declaration_and_a_string_on_the_same_line_leave_the_text_match(self) -> None:
        (self.directory / "a.kt").write_text('fun value() = "value"\n')
        row = "exact:v5:A|demo.value|a.kt|0|21|4|FUNCTION"
        result, _ = self.run_recipe([self.declarations(row), self.uses_at("")], "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"a.kt": ['1: fun value() = "value"']}, json.loads(result.stdout)["text_only"])

    def test_a_missing_identifier_does_not_hide_an_unresolved_word(self) -> None:
        (self.directory / "a.kt").write_text('val x = "value"\n')
        row = "exact:v5:A|demo.value|a.kt|0|15||PROPERTY"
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
        self.assertEqual(source.index("Widget {"), location["name_offset"])
        self.assertEqual(source.index("\n}") + 2, location["range"]["end_exclusive"])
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
            self.assertIn(".location.name_offset", argv[argv.index("--jq") + 1])
        document = json.loads(result.stdout)
        self.assertEqual({"state": "COMPLETE", "gaps": []}, document["completeness"])
        self.assertEqual(1, len(document["declarations"]))
        self.assertEqual("Widget.java:1-7", document["declarations"][0]["at"])
        self.assertEqual({"Widget.java": ["1: /** Widget */", '6: String label = "Widget";',
                                          "8: class Outer { class Widget { Widget() {} } }"]},
                         document["text_only"])

    def test_an_incomplete_constructor_query_keeps_the_class_and_the_unaccounted_word(self) -> None:
        source = "class Widget {\n    Widget() {}\n}\n"
        (self.directory / "Widget.java").write_text(source)
        row = f"exact:v5:A|demo.Widget|Widget.java|0|{len(source.rstrip())}|6|CLASSLIKE"
        declaration = {"prefix": ["query", "--name", "Widget", *FIND_FIELDS],
                       "stdout": f'["null {RESULT}",{COMPLETENESS},["{row}"]]'}
        for status, reply, reason in (
            (10, f'["null {RESULT}",{PARTIAL_COMPLETENESS},[]]', "CONSTRUCTOR_SELECTION_INCOMPLETE"),
            (124, f'["null {RESULT}",{PARTIAL_COMPLETENESS},[]]', "CONSTRUCTOR_SELECTION_INCOMPLETE"),
            (10, '{"document":{"rejection":{"type":"COMPLETION_UNPROVEN"}}}', "COMPLETION_UNPROVEN"),
            (2, '{"type":"REJECTED_DOCUMENT","document":{"status":"REJECTED","rejection":{"type":"EXECUTION_REJECTED",'
             '"reason":"DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS"}}}',
             "EXECUTION_REJECTED/DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS"),
            (2, '{"type":"REJECTED_DOCUMENT","document":{"status":"REJECTED","rejection":{"type":"SOURCE_REJECTED",'
             '"kind":"CONSTRUCTOR","reason":"UNSUPPORTED_DECLARATION_KIND"}}}',
             "SOURCE_REJECTED/UNSUPPORTED_DECLARATION_KIND"),
        ):
            with self.subTest(status=status, reason=reason):
                inventory = {"prefix": ["query", "--all", "--in", "Widget.java", "--kind", "constructor"],
                             "stdout": reply, "status": status}
                result, _ = self.run_recipe([declaration, inventory, self.uses_at("")],
                                            "find", "Widget", "--fields", "lines")
                # A rejected constructor inventory leaves the answer partial: it exits 10 and names the gap.
                self.assertEqual(10, result.returncode, result.stderr)
                answer = json.loads(result.stdout)
                self.assertEqual({"state": "PARTIAL", "gaps": ["PARTIAL_REPLY"]}, answer["completeness"])
                self.assertEqual(reason, answer["rejected"])
                self.assertEqual("demo.Widget", answer["declarations"][0]["declaration"])
                self.assertEqual({"Widget.java": ["2: Widget() {}"]}, answer["text_only"])

        other = '{"type":"REJECTED_DOCUMENT","document":{"status":"REJECTED","rejection":{"type":"unknown-failure"}}}'
        inventory = {"prefix": ["query", "--all", "--in", "Widget.java", "--kind", "constructor"],
                     "stdout": other, "status": 10}
        result, _ = self.run_recipe([declaration, inventory], "find", "Widget")
        self.assertEqual((10, other), (result.returncode, result.stdout.strip()))

    def test_locals_are_searched_only_on_request_and_the_answer_says_which(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        uses = sites_reply("exact:v5:A", "--accounted", "--omit-line-text", accounted=[])
        declared = VALUE_ROW
        result, _ = self.run_recipe([self.declarations(declared), uses], "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("EXCLUDE", json.loads(result.stdout)["locals"])
        with_locals = {"prefix": ["query", "--name", "value", "--locals", *FIND_FIELDS],
                       "stdout": f'["null {RESULT}",{COMPLETENESS},["{declared}"]]'}
        result, _ = self.run_recipe([with_locals, uses], "find", "value", "--locals")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("INCLUDE", json.loads(result.stdout)["locals"])

    def test_listed_lines_keep_quotes_backslashes_and_tabs_and_drop_control_characters(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text('\tval x = value() + "a\\b"\t\x01\nval s = "value\\"\tok\x01\n')
        # Kast drops the control character from a site's text; the text search drops it from its own lines.
        uses = sites_reply("exact:v5:A", "--accounted", sites=[site("b.kt", 1, 'val x = value() + "a\\b"\t', 9)],
                           accounted=[at("b.kt", 1, 9)])
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                    "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual({"b.kt": ['1: val x = value() + "a\\b"\t']}, document["declarations"][0]["uses"])
        self.assertEqual({"b.kt": ['2: val s = "value\\"\tok']}, document["text_only"])

    def uses_at(self, source: str, *markers: str) -> dict:
        """References of exact:v5:A in b.kt, one at the name inside the single occurrence of each marker."""
        sites = []
        for marker in markers:
            self.assertEqual(1, source.count(marker), marker)
            before = source[:source.index(marker) + marker.index("value")]
            line = before.count("\n") + 1
            text = source.splitlines()[line - 1].lstrip(" \t")
            # Kast reports columns in UTF-16 units.
            column = len(before[before.rfind("\n") + 1:].encode("utf-16-le")) // 2
            sites.append(site("b.kt", line, text, column))
        return sites_reply("exact:v5:A", "--accounted", sites=sites,
                           accounted=[at(entry["file"], entry["line"], entry["column"]) for entry in sites])

    def text_only(self, source: str, *markers: str) -> dict:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text(source)
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), self.uses_at(source, *markers)],
                                    "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)["text_only"]

    def find_lines(self, sites: list[dict], *arguments: str) -> dict:
        """The first declaration of find for uses of exact:v5:A that Kast reports as SITES, in that order."""
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        lines = "".join(f"val v{number} = value()\n" for number in range(1, 13))
        (self.directory / "b.kt").write_text(lines)
        (self.directory / "c.kt").write_text(lines)
        uses = sites_reply("exact:v5:A", "--accounted", sites=sites,
                           accounted=[at(entry["file"], entry["line"], entry["column"]) for entry in sites])
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                    "find", "value", "--fields", "lines", *arguments)
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)["declarations"][0]

    @staticmethod
    def use_on(file: str, line: int) -> dict:
        """The use of value() on LINE of FILE."""
        return site(file, line, f"val v{line} = value()", 9 if line < 10 else 10)

    # Kast orders a report by file, line and column.
    SORTED = [("b.kt", 2), ("b.kt", 7), ("b.kt", 11), ("c.kt", 1), ("c.kt", 3)]

    def test_each_file_lists_its_lines_in_report_order(self) -> None:
        expected = {"b.kt": ["2: val v2 = value()", "7: val v7 = value()", "11: val v11 = value()"],
                    "c.kt": ["1: val v1 = value()", "3: val v3 = value()"]}
        declaration = self.find_lines([self.use_on(file, line) for file, line in self.SORTED])
        self.assertEqual(expected, declaration["uses"])
        self.assertEqual(list(expected), list(declaration["uses"]))

    def test_max_sites_keeps_the_first_entries_of_the_listed_order(self) -> None:
        declaration = self.find_lines([self.use_on(file, line) for file, line in self.SORTED], "--max-uses", "2")
        self.assertEqual({"b.kt": ["2: val v2 = value()", "7: val v7 = value()"]}, declaration["uses"])
        self.assertEqual(5, declaration["uses_total"])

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
        uses = sites_reply("exact:v5:A", "--accounted", sites=[site("b.kt", 1, "val x = value()", 8)],
                           accounted=[at("b.kt", 1, 8)])
        # The declaration spans offsets 13 to 32: "fun value() =" on line 2 through "1" on line 3.
        plan = [self.declarations("exact:v5:A|demo.value|a.kt|13|32|17|FUNCTION"), uses]
        result, calls = self.run_recipe(plan, "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        # Without lines no line text is read, so the report leaves it out.
        self.assertIn("--omit-line-text", calls[-1]["argv"])
        # The default answer is short: each declaration's span and the files that use it, with counts, and the
        # files of unresolved text matches, with counts.
        self.assertEqual(
            {"name": "value", "completeness": {"state": "COMPLETE", "gaps": []}, "locals": "EXCLUDE",
             "declarations": [{"declaration": "demo.value", "at": "a.kt:2-3",
                               "completeness": {"state": "COMPLETE", "gaps": []}, "uses_total": 1,
                               "uses": {"b.kt": 1}}],
             "text_only_total": 2,
             "text_only": {"b.kt": 2}},
            json.loads(result.stdout),
        )
        result, calls = self.run_recipe(plan, "find", "value", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("--omit-line-text", calls[-1]["argv"])
        document = json.loads(result.stdout)
        self.assertEqual({"b.kt": ["1: val x = value()"]}, document["declarations"][0]["uses"])
        self.assertEqual({"b.kt": ["2: // value is documented here", '3: val s = "value"']}, document["text_only"])

    def test_several_names_print_one_line_each_and_a_refusal_leaves_the_others(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        empty = {"prefix": ["query", "--name", "other", *FIND_FIELDS], "stdout": f'["null {RESULT}",{COMPLETENESS},[]]'}
        uses = sites_reply("exact:v5:A", "--accounted", "--omit-line-text", accounted=[])
        # The names run concurrently, so their calls may interleave; the answers still print in the order given.
        plan = [{**entry, "unordered": True} for entry in [self.declarations(VALUE_ROW), uses, empty]]
        result, _ = self.run_recipe(plan, "find", "value", "a.b", "other")
        self.assertEqual(2, result.returncode, result.stderr)
        lines = [json.loads(line) for line in result.stdout.splitlines()]
        self.assertEqual(["value", "a.b", "other"], [line["name"] for line in lines])
        self.assertEqual("NAME_INVALID", lines[1]["failure"])
        self.assertEqual(({"state": "COMPLETE", "gaps": []}, []), (lines[2]["completeness"], lines[2]["declarations"]))

    def test_a_name_with_spaces_is_one_name(self) -> None:
        # Kotlin writes such a name in backticks. Kast places the declaration at the name and a use at the backtick.
        # Both have an owner, so only the comment stays a text match.
        (self.directory / "a.kt").write_text(
            "fun `does a thing`() = 1\nval used = `does a thing`()\n// does a thing twice\n"
        )
        row = "exact:v5:A|demo.does a thing|a.kt|0|24|5|FUNCTION"
        found = {"prefix": ["query", "--name", "does a thing", *FIND_FIELDS],
                 "stdout": f'["null {RESULT}",{COMPLETENESS},["{row}"]]'}
        uses = sites_reply("exact:v5:A", "--accounted", "--omit-line-text",
                           sites=[site("a.kt", 2, "val used = `does a thing`()", 11)],
                           accounted=[at("a.kt", 2, 11)])
        result, _ = self.run_recipe([found, uses], "find", "does a thing")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        answer = json.loads(result.stdout)
        self.assertEqual("does a thing", answer["name"])
        self.assertEqual(["demo.does a thing"], [listed["declaration"] for listed in answer["declarations"]])
        self.assertEqual({"a.kt": 1}, answer["text_only"])

    def test_a_name_in_backticks_is_copied_from_source(self) -> None:
        # Backticks reach Kast, so a name that can read as a signature or a pattern stays a name. The text search and
        # the answer use the name between them.
        for name in ("does a thing", "run(Int)", "(edge) keeps the *", "-1 is rejected"):
            (self.directory / "a.kt").write_text(f"fun `{name}`() = 1\nval used = `{name}`()\n// {name}, twice\n")
            row = f"exact:v5:A|demo.{name}|a.kt|0|{len(name) + 12}|5|FUNCTION"
            found = {"prefix": ["query", "--name", f"`{name}`", *FIND_FIELDS],
                     "stdout": f'["null {RESULT}",{COMPLETENESS},["{row}"]]'}
            uses = sites_reply("exact:v5:A", "--accounted", "--omit-line-text",
                               sites=[site("a.kt", 2, f"val used = `{name}`()", 11)],
                               accounted=[at("a.kt", 2, 11)])
            result, _ = self.run_recipe([found, uses], "find", f"`{name}`")
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)
            answer = json.loads(result.stdout)
            self.assertEqual(name, answer["name"])
            self.assertEqual({"a.kt": 1}, answer["text_only"])

    def test_find_cannot_carry_a_quote_or_a_bar_in_a_name(self) -> None:
        for name in ('`a "quoted" word`', "`a | b`"):
            result, _ = self.run_recipe([], "find", name)
            self.assertEqual((64, "NAME_NOT_REPRESENTABLE"),
                             (result.returncode, json.loads(result.stdout)["failure"]))

    def test_a_name_that_starts_like_a_call_is_one_name(self) -> None:
        # Only a name that ends at the closing parenthesis can be a signature.
        empty = {"prefix": ["query", "--name", "run(Int) gives one", *FIND_FIELDS],
                 "stdout": f'["null {RESULT}",{COMPLETENESS},[]]'}
        result, _ = self.run_recipe([empty], "find", "run(Int) gives one")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual("run(Int) gives one", json.loads(result.stdout)["name"])

    def test_names_with_spaces_stay_apart_from_the_other_names(self) -> None:
        # The names run concurrently; each one reaches Kast whole and the answers keep the order given.
        (self.directory / "b.kt").write_text("// other\n")
        plan = [{"prefix": ["query", "--name", name, *FIND_FIELDS], "unordered": True,
                 "stdout": f'["null {RESULT}",{COMPLETENESS},[]]'} for name in ("does a thing", "value", "été")]
        result, _ = self.run_recipe(plan, "find", "does a thing", "value", "été", "--max-uses", "3")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(["does a thing", "value", "été"],
                         [json.loads(line)["name"] for line in result.stdout.splitlines()])

    def test_a_non_ascii_declaration_counts_utf16_units_to_its_last_line(self) -> None:
        # "é" is two UTF-8 bytes and one UTF-16 unit, so byte arithmetic would misplace the end.
        (self.directory / "a.kt").write_text('fun value() =\n    "é"\n')
        uses = sites_reply("exact:v5:A", "--accounted", "--omit-line-text", accounted=[])
        result, _ = self.run_recipe([self.declarations("exact:v5:A|demo.value|a.kt|0|21|4|FUNCTION"), uses],
                                    "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("a.kt:1-2", json.loads(result.stdout)["declarations"][0]["at"])

    def test_requested_fields_add_ref_completeness_counts_and_lines(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text("import demo.value\nval x = value()\n// value here\n")
        uses = sites_reply("exact:v5:A", "--accounted", sites=[site("b.kt", 2, "val x = value()", 8)],
                           counts=(0, 1, 0, 0), accounted=[at("b.kt", 1, 12), at("b.kt", 2, 8)])
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                    "find", "value", "--fields", "ref,completeness,counts,lines")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        declaration = document["declarations"][0]
        self.assertEqual({"b.kt": ["2: val x = value()"]}, declaration["uses"])
        self.assertEqual("exact:v5:A", declaration["ref"])
        self.assertEqual("COMPLETE", declaration["completeness"]["state"])
        self.assertEqual((0, 1, 0), (declaration["documentation_links"], declaration["import_lines"],
                                     declaration["callable_references"]))
        self.assertEqual({"b.kt": ["3: // value here"]}, document["text_only"])

    def test_max_sites_caps_each_list_and_counts_every_entry(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text("value()\nvalue()\nvalue()\n")
        (self.directory / "c.kt").write_text("// value\n// value\n")
        uses = sites_reply("exact:v5:A", "--accounted", sites=[site("b.kt", line, "value()", 0) for line in (1, 2, 3)],
                           accounted=[at("b.kt", line, 0) for line in (1, 2, 3)])
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                    "find", "value", "--max-uses", "1", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual((3, {"b.kt": ["1: value()"]}), (document["declarations"][0]["uses_total"],
                                                         document["declarations"][0]["uses"]))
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
        listed = [site("b.kt", 1, "value()", 0), site(test_file, 1, "value()", 0), site(test_file, 2, "value()", 0)]
        uses = sites_reply("exact:v5:A", "--accounted", sites=listed,
                           accounted=[at(entry["file"], entry["line"], 0) for entry in listed])
        plan = [self.declarations(VALUE_ROW), uses]
        result, _ = self.run_recipe(plan, "find", "value", "--max-uses", "2", "--fields", "lines")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        # Even with lines, the test file is one entry under the cap; each of its lines still counts.
        self.assertEqual((3, {test_file: 2, "b.kt": ["1: value()"]}),
                         (document["declarations"][0]["uses_total"], document["declarations"][0]["uses"]))
        self.assertEqual((2, {test_file: 1, "test/c.kt": ["1: // value"]}),
                         (document["text_only_total"], document["text_only"]))
        # The tests field lists test lines as well.
        result, _ = self.run_recipe(plan, "find", "value", "--fields", "tests")
        self.assertEqual(0, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual({test_file: ["1: value()", "2: value()"], "b.kt": ["1: value()"]},
                         document["declarations"][0]["uses"])
        self.assertEqual([test_file, "test/c.kt"], sorted(document["text_only"]))

    def test_relation_scope_reaches_kast_and_the_text_search(self) -> None:
        (self.directory / "src").mkdir()
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "src" / "b.kt").write_text("val x = value\n")
        (self.directory / "c.kt").write_text("val y = value\n")
        uses = sites_reply("exact:v5:A", "--accounted", "--omit-line-text", "--relation-in", "src", accounted=[])
        result, calls = self.run_recipe([self.declarations(VALUE_ROW), uses],
                                        "find", "value", "--relation-in", "src")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"src/b.kt": 1}, json.loads(result.stdout)["text_only"])

    def test_too_many_declarations_lists_the_first_candidates_by_file_without_relation_calls(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\nval value = 2\n")
        (self.directory / "b.kt").write_text("fun value() = 3\n")
        rows = [VALUE_ROW, "exact:v5:B|demo.Other.value|a.kt|16|29|20|PROPERTY"]
        rows += [f"exact:v5:C{index}|demo.C{index}.value|b.kt|0|15|4|FUNCTION" for index in range(25)]
        result, calls = self.run_recipe([self.declarations(*rows)], "find", "value", "--max-declarations", "1")
        self.assertEqual(64, result.returncode)
        rejection = json.loads(result.stdout)
        self.assertEqual(("TOO_MANY_DECLARATIONS", "value", 27),
                         (rejection["failure"], rejection["name"], rejection["total"]))
        # Twenty candidates show; the total counts all 27.
        self.assertEqual(["1: demo.value", "2: demo.Other.value"], rejection["candidates"]["a.kt"])
        self.assertEqual(18, len(rejection["candidates"]["b.kt"]))
        self.assertEqual(1, len(calls))

    def test_an_absent_name_is_complete_and_empty_when_the_search_is_exhaustive(self) -> None:
        # The declaration search is exhaustive and the word occurs nowhere it covers, so the name is proven absent.
        (self.directory / "a.kt").write_text("fun other() = 1\n")
        result, calls = self.run_recipe([self.declarations()], "find", "value")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"name": "value", "completeness": {"state": "COMPLETE", "gaps": []}, "locals": "EXCLUDE",
                          "declarations": [], "text_only_total": 0, "text_only": {}}, json.loads(result.stdout))
        self.assertEqual(1, len(calls))
        text, _ = self.run_recipe([self.declarations()], "find", "value", text=True)
        self.assertEqual((0, "value: complete. No declaration has this name.\n"), (text.returncode, text.stdout))
        # A text search that covers the declaration scope proves the same absence inside it.
        scoped = {**self.declarations(), "prefix": ["query", "--name", "value", "--in", "src/main", *FIND_FIELDS]}
        (self.directory / "src/main").mkdir(parents=True)
        result, _ = self.run_recipe([scoped], "find", "value", "--in", "src/main", "--relation-in", "./src/")
        self.assertEqual((0, "COMPLETE"), (result.returncode, json.loads(result.stdout)["completeness"]["state"]))

    def test_an_absent_name_names_its_gap_when_the_search_is_not_exhaustive(self) -> None:
        (self.directory / "src").mkdir()
        (self.directory / "src/a.kt").write_text("fun other() = 1\n")
        partial = {"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE"]}
        # A text search narrower than the declaration scope cannot rule out a local or a parameter outside it.
        result, _ = self.run_recipe([self.declarations()], "find", "value", "--relation-in", "src")
        self.assertEqual((10, partial, 0), (result.returncode, json.loads(result.stdout)["completeness"],
                                            json.loads(result.stdout)["text_only_total"]))
        # A declaration search that Kast did not prove exhaustive names its own gap.
        incomplete = self.declarations()
        incomplete["stdout"] = with_gaps(incomplete["stdout"], "NOT_EXHAUSTIVE")
        result, _ = self.run_recipe([incomplete], "find", "value")
        self.assertEqual((10, partial, "SELECTION_INCOMPLETE"),
                         (result.returncode, json.loads(result.stdout)["completeness"], json.loads(result.stdout)["rejected"]))
        text, _ = self.run_recipe([incomplete], "find", "value", text=True)
        # Another declaration can have the name, so the answer does not say that none has it.
        self.assertEqual("value: not complete: not exhaustive (SELECTION_INCOMPLETE). Locals not searched.\n", text.stdout)

    def test_locals_do_not_prove_an_absent_name_that_occurs_in_text(self) -> None:
        # --locals lists local functions, properties and objects, not parameters, so a word match can still be one.
        (self.directory / "a.kt").write_text("fun other(value: Int) = 1 // value\n")
        with_locals = {**self.declarations(), "prefix": ["query", "--name", "value", "--locals", *FIND_FIELDS]}
        result, _ = self.run_recipe([with_locals], "find", "value", "--locals")
        self.assertEqual(10, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual(({"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE"]}, "INCLUDE", 1),
                         (document["completeness"], document["locals"], document["text_only_total"]))

    def test_no_declaration_with_text_matches_is_not_complete(self) -> None:
        (self.directory / "A.java").write_text("class A { int value; }\n")
        result, _ = self.run_recipe([self.declarations()], "find", "value")
        self.assertEqual(10, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual({"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE"]}, document["completeness"])
        self.assertEqual({"A.java": ["1: class A { int value; }"]}, document["text_only"])

    def test_text_matches_in_an_included_build_name_that_build(self) -> None:
        (self.directory / "settings.gradle.kts").write_text(
            'pluginManagement {\n    includeBuild("build-logic")\n}\nincludeBuild("./tools/")\n')
        (self.directory / "build-logic/src").mkdir(parents=True)
        (self.directory / "build-logic/src/A.kt").write_text("class A { val value = 1 }\n")
        result, _ = self.run_recipe([self.declarations()], "find", "value")
        self.assertEqual(10, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual(("PARTIAL", ["build-logic"]), (document["completeness"]["state"], document["included_builds"]))
        result, _ = self.run_recipe([self.declarations()], "find", "value", text=True)
        self.assertIn("Kast does not import the included build build-logic. Read its matches in source, and state that"
                      " Kast did not resolve them.", result.stdout.splitlines())

    def test_build_source_is_a_build_that_the_workspace_does_not_import(self) -> None:
        (self.directory / "buildSrc/src").mkdir(parents=True)
        (self.directory / "buildSrc/src/A.kt").write_text("fun value() = 1\n")
        result, _ = self.run_recipe([self.declarations()], "find", "value")
        self.assertEqual((10, ["buildSrc"]), (result.returncode, json.loads(result.stdout)["included_builds"]))

    def test_a_submodule_that_can_declare_the_name_keeps_the_proven_declarations(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "lib").mkdir()
        absent = SOURCE_NOT_IMPORTED.replace('"Shop.groovy","start":8,"end":13', '"lib","start":0,"end":1')
        refused = {**self.declarations(), "stdout": absent, "status": 10}
        proven = self.declarations(VALUE_ROW)
        proven["prefix"] = [*proven["prefix"][:-1], "--accepted-completeness=partial", "--retain"]
        proven["stdout"] = with_gaps(proven["stdout"], "NOT_EXHAUSTIVE", "PARTIAL_REPLY").replace(
            '"gaps":', '"not_imported":["lib"],"gaps":', 1)
        result, calls = self.run_recipe([refused, {**proven, "status": 10}, self.uses_at("")], "find", "value")
        self.assertEqual(10, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual(("PARTIAL", ["lib"]), (document["completeness"]["state"], document["not_imported"]))
        self.assertEqual(["a.kt:1"], [declaration["at"] for declaration in document["declarations"]])
        self.assertEqual([False, True], ["--accepted-completeness=partial" in call["argv"] for call in calls[:2]])

    def test_source_without_compiler_facts_keeps_the_proven_uses_and_names_its_file(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text("val x = value()\n")
        (self.directory / "Shop.groovy").write_text("def x = value()\n")
        refused = {"prefix": ["--internal-entrypoint=query", "report", "sites", "--ref", "exact:v5:A"],
                   "stdout": SOURCE_NOT_IMPORTED, "status": 10}
        partial = sites_reply("exact:v5:A", "--accounted", "--omit-line-text", "--accepted-completeness=partial",
                              sites=[site("b.kt", 1, "val x = value()", 8)], accounted=[at("b.kt", 1, 8)],
                              completeness=with_gaps(COMPLETENESS, "OMISSIONS", "PARTIAL_REPLY"))
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), refused, {**partial, "status": 10}], "find", "value")
        self.assertEqual(10, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual("PARTIAL", document["completeness"]["state"])
        self.assertEqual({"b.kt": 1}, document["declarations"][0]["uses"])
        self.assertEqual({"Shop.groovy": 1}, document["text_only"])

    def test_uses_of_a_library_that_kast_cannot_read_name_the_module_and_the_library(self) -> None:
        (self.directory / "b.kt").write_text("val x = value()\n")
        unreadable = '"unreadable_libraries":[{"module":"shop.main","library":"pay.jar"}]'
        summary = with_gaps(COMPLETENESS, "OMISSIONS", "PARTIAL_REPLY").replace('"gaps":', f'{unreadable},"gaps":')
        partial = sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references",
                              "--accepted-completeness=partial",
                              sites=[site("b.kt", 1, "val x = value()", 8)], completeness=summary)
        command = ("uses", "--ref", "exact:v5:A", "--accepted-completeness=partial")
        result, _ = self.run_recipe([{**partial, "status": 10}], *command)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual([{"module": "shop.main", "library": "pay.jar"}],
                         json.loads(result.stdout)["completeness"]["unreadable_libraries"])
        result, _ = self.run_recipe([{**partial, "status": 10}], *command, text=True)
        self.assertIn("Kast cannot read a library, so more rows can exist: pay.jar of module shop.main", result.stdout)

    def test_the_name_of_an_unreadable_library_can_hold_brackets_and_quotes(self) -> None:
        # A dependency with a version range that Gradle cannot resolve has such a name.
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        unreadable = [{"module": "shop.main", "library": "Gradle: demo:pay:[1.0,2.0]"},
                      {"module": "shop.test", "library": 'pay"],"x":[\\'}]
        summary = json.dumps({"unreadable_libraries": unreadable}, separators=(",", ":"))[1:-1]
        listing = self.declarations()
        listing["stdout"] = with_gaps(listing["stdout"], "OMISSIONS").replace('"gaps":', f'{summary},"gaps":')
        result, _ = self.run_recipe([listing], "find", "value")
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual(unreadable, json.loads(result.stdout)["unreadable_libraries"])

    def test_a_boundary_rejection_prints_whole_with_its_recovery_and_status(self) -> None:
        # Before #1778's fix the guard missed the lowercase boundary status, and find read the rejection as an
        # empty declaration list. The document names no query rejection, so it prints whole with its status.
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        boundary = json.loads((FIXTURES / "answers.json").read_text())["boundaryRejected"]
        plan = [fixture("boundaryRejected", "query", "--name", "value", *FIND_FIELDS, status=4)]
        result, _ = self.run_recipe(plan, "find", "value")
        self.assertEqual(4, result.returncode, result.stderr)
        self.assertEqual(boundary, json.loads(result.stdout))
        self.assertEqual("INVALID_GRADLE_HOME", json.loads(result.stdout)["document"]["failure"])
        self.assertIn("GRADLE_USER_HOME", json.loads(result.stdout)["document"]["recovery"])

    def test_a_rejected_or_incomplete_search_names_its_reason_and_lists_the_text(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text("val x = value()\n")
        incomplete = self.declarations(VALUE_ROW)
        incomplete["stdout"] = with_gaps(incomplete["stdout"], "NOT_EXHAUSTIVE")
        kast_rejection = (
            '{"type":"REJECTED_DOCUMENT","document":{"status":"REJECTED","rejection":{"type":"COMPLETION_UNPROVEN",'
            '"detail":{"original_coverage":{"limitations":["DISCOVERY_INCOMPLETE","SCOPE_PARTIAL"]}}}}}'
        )
        rejected = {"prefix": ["query", "--name", "value"], "stdout": kast_rejection, "status": 1}
        result, _ = self.run_recipe([rejected], "find", "value")
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual(
            {"name": "value", "completeness": {"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE", "PARTIAL_REPLY"]},
             "rejected": "COMPLETION_UNPROVEN:DISCOVERY_INCOMPLETE+SCOPE_PARTIAL",
             "locals": "EXCLUDE", "declarations": [], "text_only_total": 2,
             "text_only": {"a.kt": ["1: fun value() = 1"], "b.kt": ["1: val x = value()"]}},
            json.loads(result.stdout),
        )
        # The declarations of an incomplete search are proven, so find reads the uses of each one.
        result, _ = self.run_recipe([incomplete, self.uses_at("val x = value()\n", "value()")], "find", "value")
        self.assertEqual(10, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual(({"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE"]}, "SELECTION_INCOMPLETE", ["demo.value"], 0),
                         (document["completeness"], document["rejected"],
                          [found["declaration"] for found in document["declarations"]], document["text_only_total"]))
        # A rejected use list marks its declaration and leaves the text lines of that use unresolved.
        uses = {"prefix": ["--internal-entrypoint=query", "report", "sites", "--ref", "exact:v5:A"], "stdout": kast_rejection, "status": 1}
        result, _ = self.run_recipe([self.declarations(VALUE_ROW), uses], "find", "value")
        self.assertEqual(10, result.returncode, result.stderr)
        document = json.loads(result.stdout)
        rejected_list = {"state": "PARTIAL", "gaps": ["PARTIAL_REPLY"]}
        self.assertEqual((rejected_list, [{"declaration": "demo.value", "at": "a.kt:1", "completeness": rejected_list,
                                           "rejected": "COMPLETION_UNPROVEN:DISCOVERY_INCOMPLETE+SCOPE_PARTIAL"}]),
                         (document["completeness"], document["declarations"]))
        self.assertEqual({"b.kt": 1}, document["text_only"])
        # A document that names no rejection prints whole with its status.
        unknown = {"prefix": ["query", "--name", "value"], "stdout": '{"type":"other"}', "status": 3}
        result, _ = self.run_recipe([unknown], "find", "value")
        self.assertEqual((3, '{"type":"other"}'), (result.returncode, result.stdout.strip()))

    def test_unrecognized_reference_failures_keep_the_child_status_and_output(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        partial = '{"type":"PARTIAL","document":{"status":"PARTIAL"}}'
        for status, output in ((3, '{"type":"other"}'), (4, ""), (10, partial)):
            with self.subTest(status=status):
                failed = {"prefix": ["--internal-entrypoint=query", "report", "sites", "--ref", "exact:v5:A"], "stdout": output, "status": status}
                result, _ = self.run_recipe([self.declarations(VALUE_ROW), failed], "find", "value")
                self.assertEqual((status, output), (result.returncode, result.stdout.rstrip("\n")), result.stderr)

    def test_reference_failure_survives_a_successful_second_name(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        failed = {"prefix": ["--internal-entrypoint=query", "report", "sites", "--ref", "exact:v5:A"], "stdout": '{"type":"unavailable"}', "status": 4}
        other = {"prefix": ["query", "--name", "other", *FIND_FIELDS], "stdout": f'["null {RESULT}",{COMPLETENESS},[]]'}
        plan = [{**step, "unordered": True} for step in [self.declarations(VALUE_ROW), failed, other]]
        result, _ = self.run_recipe(plan, "find", "value", "other")
        self.assertEqual(4, result.returncode, result.stderr)
        failure, success = result.stdout.splitlines()
        self.assertEqual(failed["stdout"], failure)
        self.assertEqual("other", json.loads(success)["name"])
        self.assertEqual("COMPLETE", json.loads(success)["completeness"]["state"])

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
        self.assertEqual((2, "FIELD_UNKNOWN"), (result.returncode, json.loads(result.stdout)["failure"]))

    def test_invalid_input_is_refused(self) -> None:
        for arguments, reason in ((("a.b",), "NAME_INVALID"),
                                  (("a.does a thing",), "NAME_INVALID"),
                                  (("run(Int, String)",), "NAME_INVALID"),
                                  (("value*",), "NAME_INVALID"),
                                  (("`does a thing",), "NAME_INVALID"),
                                  (("``",), "NAME_INVALID"),
                                  (("` `",), "NAME_INVALID"),
                                  (("`a`.`b`",), "NAME_INVALID"),
                                  (("`a.b`",), "NAME_INVALID"),
                                  (("(edge) is empty",), "NAME_INVALID"),
                                  (("a|b",), "NAME_INVALID"),
                                  ((" does a thing",), "NAME_INVALID"),
                                  (("does a\tthing",), "NAME_INVALID"),
                                  (("",), "NAME_INVALID"),
                                  (("value", "--max-declarations", "0"), "MAX_DECLARATIONS_INVALID"),
                                  (("value", "--max-uses", "none"), "MAX_USES_INVALID"),
                                  (("value", "--kind", "interface"), "KIND_INVALID"),
                                  (("value", "--fields", "ref,text"), "FIELD_UNKNOWN")):
            result, _ = self.run_recipe([], "find", *arguments)
            self.assertEqual((2, reason), (result.returncode, json.loads(result.stdout)["failure"]))


class FindWorkspaceTest(KastRecipeCase):
    """find answers from the workspace root, as Kast does, and refuses a scope that names nothing there."""

    def setUp(self) -> None:
        super().setUp()
        (self.directory / "settings.gradle.kts").write_text("")
        self.nested = self.directory / "core/src"
        self.nested.mkdir(parents=True)
        (self.nested / "a.kt").write_text("fun value() = 1\nval x = value()\n")
        (self.directory / "other.kt").write_text("// value\n")
        self.row = "exact:v5:A|demo.value|core/src/a.kt|0|15|4|FUNCTION"

    def discovery(self, *scope: str, rows: tuple[str, ...] = ()) -> dict:
        items = ",".join(f'"{row}"' for row in rows)
        return {"prefix": ["query", "--name", "value", *scope, *FIND_FIELDS],
                "stdout": f'["null {RESULT}",{COMPLETENESS},[{items}]]'}

    def answer(self, directory: Path) -> tuple[int, dict]:
        uses = sites_reply("exact:v5:A", "--accounted", "--omit-line-text",
                           sites=[site("core/src/a.kt", 2, "val x = value()", 8)],
                           accounted=[at("core/src/a.kt", 2, 8)])
        result, _ = self.run_recipe([self.discovery(rows=(self.row,)), uses], "find", "value", directory=directory)
        return result.returncode, json.loads(result.stdout)

    def test_a_subdirectory_gives_the_answer_of_the_workspace_root(self) -> None:
        expected = self.answer(self.directory)
        self.assertEqual({"other.kt": 1}, expected[1]["text_only"])
        self.assertEqual(expected, self.answer(self.nested))
        # Groovy settings mark a root too, and the nearest root owns the directory.
        (self.directory / "settings.gradle.kts").rename(self.directory / "settings.gradle")
        self.assertEqual(expected, self.answer(self.nested))

    def test_an_included_build_is_named_from_a_subdirectory(self) -> None:
        (self.directory / "settings.gradle.kts").write_text('includeBuild("build-logic")\n')
        (self.directory / "build-logic").mkdir()
        (self.directory / "build-logic/b.kt").write_text("// value\n")
        result, _ = self.run_recipe([self.discovery()], "find", "value", directory=self.nested)
        self.assertEqual(["build-logic"], json.loads(result.stdout)["included_builds"])

    def test_a_nested_checkout_does_not_take_the_settings_of_its_parent(self) -> None:
        (self.nested / ".git").write_text("gitdir: elsewhere\n")
        result, _ = self.run_recipe([self.discovery()], "find", "value", directory=self.nested)
        self.assertEqual(["a.kt"], list(json.loads(result.stdout)["text_only"]))

    def test_a_scope_path_starts_at_the_workspace_root_and_takes_a_common_spelling(self) -> None:
        for spelling in ("core/src", "core/src/", "./core/src"):
            with self.subTest(spelling=spelling):
                uses = sites_reply("exact:v5:A", "--accounted", "--omit-line-text", "--relation-in", "core/src",
                                   accounted=[at("core/src/a.kt", 2, 8)])
                plan = [self.discovery("--in", "core/src", rows=(self.row,)), uses]
                result, _ = self.run_recipe(plan, "find", "value", "--in", spelling, "--relation-in", spelling,
                                            directory=self.nested)
                self.assertEqual((0, {}), (result.returncode, json.loads(result.stdout)["text_only"]), result.stderr)

    def test_an_invalid_scope_path_is_an_input_error_and_runs_no_query(self) -> None:
        cases = {"SCOPE_PATH_ABSENT": ("nosuch", "src"),
                 "SCOPE_PATH_NOT_RELATIVE": (str(self.nested), "../core", "core/../core", "core//src", "core/./src")}
        for failure, paths in cases.items():
            for path in paths:
                for flag in ("--in", "--relation-in"):
                    with self.subTest(flag=flag, path=path):
                        result, _ = self.run_recipe([], "find", "value", flag, path, directory=self.nested)
                        document = json.loads(result.stdout)
                        self.assertEqual((2, failure, flag, path), (result.returncode, document["failure"],
                                                                    document["flag"], document["path"]))
        text, _ = self.run_recipe([], "find", "value", "--in", "nosuch", text=True)
        self.assertEqual("Refused: SCOPE_PATH_ABSENT, --in nosuch.\nPass a path that exists, relative to the workspace "
                         "root: the directory that holds settings.gradle.kts or settings.gradle.\n", text.stdout)

    def test_a_scope_outside_the_source_roots_is_an_input_error(self) -> None:
        def rejected(reason: str) -> dict:
            return {"prefix": ["query", "--name", "value", "--in", "core"], "status": 10,
                    "stdout": '{"type":"REJECTED_DOCUMENT","document":{"status":"REJECTED",'
                              f'"rejection":{{"type":"EXECUTION_REJECTED","reason":"{reason}"}}}}}}'}
        result, _ = self.run_recipe([rejected("DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS")], "find", "value", "--in", "core")
        document = json.loads(result.stdout)
        self.assertEqual((2, "SCOPE_PATH_OUTSIDE_SOURCE_ROOTS", "core"),
                         (result.returncode, document["failure"], document["path"]))
        # Any other rejection is not the caller's scope error, so the answer stays partial with its text matches.
        result, _ = self.run_recipe([rejected("DISCOVERY_SOURCE_ROOT_NOT_IMPORTED")], "find", "value", "--in", "core")
        self.assertEqual((10, "EXECUTION_REJECTED"), (result.returncode, json.loads(result.stdout)["rejected"]))

    def test_a_local_declaration_is_named_by_its_kind_and_name(self) -> None:
        labels = {"LOCAL_FUNCTION": "local function value", "LOCAL_PROPERTY": "local property value",
                  "ANONYMOUS_OBJECT": "anonymous object", "FUTURE_LOCAL": "local declaration value"}
        items = [{"type": "EXACT_SYMBOL", "ref": f"exact:v5:{index}", "kind": "FUNCTION", "name": "value",
                  "signature": {"type": kind},
                  "location": {"file": "core/src/a.kt", "range": {"start_inclusive": 0, "end_exclusive": 15},
                               "name_offset": 4}}
                 for index, kind in enumerate(labels)]
        reply = {"type": "COMPLETE", "document": {
            "status": "COMPLETE", "coverage": {"exhaustive": True}, "items": items,
            "row_window": {"type": "FINAL", "start": 0, "end": 4, "total": 4},
            "evidence_window": {"type": "FINAL", "start": 0, "end": 4, "total": 4},
            "original_evidence_summary": {"failure_count": 0, "omission_count": 0, "evidence_count": 4},
            "invocation": {"stop": {"type": "COMPLETED"}}, "question": {"proof_model": {"id": "COMPILER_RESOLVED_STATIC_V1"}}}}
        discovery = {"prefix": ["query", "--name", "value", "--locals", *FIND_FIELDS], "report": reply}
        uses = [sites_reply(item["ref"], "--accounted", "--omit-line-text", accounted=[]) for item in items]
        result, _ = self.run_recipe([discovery, *uses], "find", "value", "--locals")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(list(labels.values()),
                         [listed["declaration"] for listed in json.loads(result.stdout)["declarations"]])


AFFECTED = ROOT / "kotlin/apps/control/src/test/resources/affected"


def partial(*gaps: str, reasons: list[str] | None = None) -> dict:
    """A partial completeness object with GAPS, and REASONS when given, as every agent command prints it."""
    return {"state": "PARTIAL", "gaps": list(gaps), **({"reasons": reasons} if reasons else {})}


def affected_report(**changes) -> dict:
    """The report that the Kotlin tests expect `report affected` to encode, with the given fields replaced."""
    return {**json.loads((AFFECTED / "one-change.expected.json").read_text()), **changes}


class AffectedTest(KastRecipeCase):
    """The recipe passes the scope to `report affected` and prints its report or rejection unchanged."""

    maxDiff = None

    def test_the_report_of_kast_query_affected_passes_unchanged(self) -> None:
        (self.directory / "src").mkdir(parents=True)
        report = affected_report()
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main", "--relation-in", "src", "--json"],
                 "stdout": json.dumps(report)}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", "--relation-in", "src")
        self.assertEqual((0, report), (result.returncode, json.loads(result.stdout)), result.stderr)

    def test_a_kast_refusal_exits_64_and_any_other_rejection_keeps_its_status(self) -> None:
        refusal = json.dumps(json.loads((AFFECTED / "refusal.expected.json").read_text()), separators=(",", ":"))
        rejected = '{"type":"REJECTED_DOCUMENT","document":{"status":"REJECTED"}}'
        unproven = json.dumps(affected_report(completeness=partial("NOT_EXHAUSTIVE", reasons=["UNTRACKED_SOURCES"])))
        for stdout, status, expected in ((refusal, 2, 64), (rejected, 10, 10), (unproven, 10, 10)):
            with self.subTest(stdout=stdout):
                plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": stdout, "status": status}]
                result, _ = self.run_recipe(plan, "affected", "--base", "main")
                self.assertEqual((expected, json.loads(stdout)), (result.returncode, json.loads(result.stdout)))

    def test_a_missing_base_and_flags_outside_the_relation_scope_are_refused(self) -> None:
        result, _ = self.run_recipe([], "affected")
        refusal = json.loads(result.stdout)
        self.assertEqual((2, "ARGUMENT_MISSING", "--base REVISION"),
                         (result.returncode, refusal["failure"], refusal["argument"]))
        for flag in ("--in", "--accounted", "--list-callable-references"):
            with self.subTest(flag=flag):
                result, _ = self.run_recipe([], "affected", "--base", "main", flag, "src")
                self.assertEqual((2, "FLAG_UNKNOWN"),
                                 (result.returncode, json.loads(result.stdout)["failure"]))
        for flag in ("--accepted-completeness=qualified", "--accepted-completeness=PARTIAL"):
            with self.subTest(flag=flag):
                result, _ = self.run_recipe([], "affected", "--base", "main", flag)
                self.assertEqual((2, "ACCEPTED_COMPLETENESS_INVALID"),
                                 (result.returncode, json.loads(result.stdout)["failure"]))

    def test_an_accepted_partial_answer_reaches_kast_query_affected_and_keeps_status_10(self) -> None:
        answer = json.dumps(affected_report(completeness=partial("PARTIAL_REPLY", reasons=["USES_INCOMPLETE:a:a.kt"])))
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main", "--accepted-completeness=partial", "--json"],
                 "stdout": answer, "status": 10}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", "--accepted-completeness=partial")
        self.assertEqual((10, json.loads(answer)), (result.returncode, json.loads(result.stdout)), result.stderr)
        result, _ = self.run_recipe(plan, "affected", "--base", "main", "--accepted-completeness=partial", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertNotIn("is complete", result.stdout)

    def test_the_text_reply_names_the_scripts_outside_every_source_root(self) -> None:
        report = affected_report(changed=[], scripts_outside_source_roots=["build.gradle.kts"])
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": json.dumps(report)}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("Kotlin scripts outside every source root, whose declarations no source file can use: "
                      "build.gradle.kts.\n", result.stdout)

    def test_the_text_reply_names_the_declaration_an_inherited_member_is_overridden_by(self) -> None:
        inherited = json.loads((AFFECTED / "override.expected.json").read_text())
        report = affected_report(changed=[*affected_report()["changed"], inherited])
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": json.dumps(report)}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn(
            "- `demo.Store.save`, function at src/main/Store.kt, which `save` overrides: a call bound to it can run the "
            "change. Used 0 times inside the diff. Uses the diff does not edit:\n  - src/main/Use.kt:1 (production)\n",
            result.stdout,
        )

    def test_the_text_reply_counts_the_uses_inside_the_diff_apart_for_production_and_test_files(self) -> None:
        report = json.loads((AFFECTED / "rename.expected.json").read_text())
        counts = {"uses_in_diff": 3, "production_in_diff": 1, "tests_in_diff": 2}
        report = {**report, **{rows: [{**row, **counts} for row in report[rows]] for rows in ("changed", "removed")}}
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": json.dumps(report)}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(2, result.stdout.count(", used 3 times inside the diff (1 production, 2 test)."), result.stdout)

    def test_the_text_reply_says_why_no_result_holds_the_changed_declarations(self) -> None:
        rejection = {"type": "RECIPE_REJECTED", "failure": "PAGES_NOT_RETAINED"}
        kept = "Kast kept no result of the changed declarations: "
        for changed_set, line in (
                ({"type": "UNPROVEN"}, kept + "one can be missing.\n"),
                ({"type": "OVER_LIMIT", "limit": 1000}, kept + "they are more than 1000.\n"),
                ({"type": "REJECTED", "rejection": rejection}, kept + "PAGES_NOT_RETAINED.\n"),
                ({"type": "EMPTY"}, None)):
            with self.subTest(changed_set=changed_set):
                report = affected_report(changed_set=changed_set)
                self.assertTrue(agent_output_validator("affected").is_valid(report))
                plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": json.dumps(report)}]
                result, _ = self.run_recipe(plan, "affected", "--base", "main", text=True)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertNotIn("Result: ", result.stdout)
                if line is None:
                    self.assertNotIn(kept, result.stdout)
                else:
                    self.assertIn(line, result.stdout)

    def test_the_text_reply_names_why_each_list_is_unproven_and_where_lines_are_unmapped(self) -> None:
        row = {**affected_report()["changed"][0], "completeness": partial("OMISSIONS", reasons=["INCOMPLETE/OMISSIONS"])}
        rejected = {**row, "name": "b", "summary": None,
                    "completeness": partial("PARTIAL_REPLY", reasons=[
                        "COMPLETION_UNPROVEN/INCOMPLETE_EXECUTION/PROVIDER_INCOMPLETE"]),
                    "rejection": {"type": "REJECTED_DOCUMENT", "document": {"status": "REJECTED"}}}
        report = affected_report(completeness=partial("OMISSIONS", "PARTIAL_REPLY"), changed=[row, rejected], unmapped_lines=3,
                                 unmapped_ranges=["src/main/a.kt:5-6", "src/main/b.kt:2-2"])
        # `report affected` exits 10 for a report it cannot prove complete; the text still renders the report.
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": json.dumps(report), "status": 10}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        for line in (
                "Summary: 2 changed declarations, 2 with uses outside the diff, 2 not proven; 0 removed declarations, "
                "0 with broken uses, 0 not proven.\n",
                "used 0 times inside the diff. Uses the diff does not edit: This list may be incomplete: "
                "INCOMPLETE/OMISSIONS.\n",
                "- `b`, function at src/main/a.kt lines 1-3, used 0 times inside the diff. Its uses could not be listed: "
                "COMPLETION_UNPROVEN/INCOMPLETE_EXECUTION/PROVIDER_INCOMPLETE.\n",
                "Changed lines inside no declaration: 3, at src/main/a.kt:5-6, src/main/b.kt:2-2.\n"):
            with self.subTest(line=line):
                self.assertIn(line, result.stdout)

    def test_the_text_reply_groups_the_reasons_of_a_report_by_kind(self) -> None:
        """A reason that the line of a declaration carries is counted; every other reason keeps its detail."""
        renamed = json.loads((AFFECTED / "rename.expected.json").read_text())
        gone = {**renamed["removed"][0], "production": []}
        still, limit = "REMOVED_STILL_DECLARED", "REMOVED_CHECK_LIMIT"
        use = {**affected_report()["changed"][0], "completeness": partial("OMISSIONS", reasons=["INCOMPLETE/OMISSIONS"])}
        removed = [
            {**gone, "name": "one", "completeness": partial("NOT_EXHAUSTIVE", reasons=[f"{still}:one", f"{limit}:one"])},
            {**gone, "name": "two", "completeness": partial("NOT_EXHAUSTIVE", reasons=[f"{still}:two"])},
            # Two removed declarations can share a name; the report then gives their reason once.
            {**gone, "name": "two", "base_line": 9, "completeness": partial("NOT_EXHAUSTIVE", reasons=[f"{still}:two"])},
        ]
        report = affected_report(changed=[use], removed=removed, completeness=partial("NOT_EXHAUSTIVE", "OMISSIONS", reasons=[
            "REMOVED_CENSUS_UNVERIFIED:src/main/a.kt", f"{still}:one", "UNTRACKED_SOURCES", f"{limit}:one",
            f"USES_INCOMPLETE:{use['name']}:{use['file']}:INCOMPLETE/OMISSIONS", f"{still}:two",
            "REMOVED_CENSUS_UNVERIFIED:src/main/b.kt", "USES_INCOMPLETE:other:src/main/c.kt"]))
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": json.dumps(report), "status": 10}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertIn(
            " Not every list is proven complete, for these reasons:\n"
            "- REMOVED_CENSUS_UNVERIFIED: src/main/a.kt, src/main/b.kt.\n"
            "- REMOVED_STILL_DECLARED: 3 declarations below.\n"
            "- UNTRACKED_SOURCES.\n"
            "- REMOVED_CHECK_LIMIT: 1 declaration below.\n"
            "- USES_INCOMPLETE: other:src/main/c.kt; 1 declaration below.\n"
            "Summary: ",
            result.stdout,
        )
        self.assertIn(f"Other uses may be left: {still}:one, {limit}:one.\n", result.stdout)

    def test_the_text_reply_names_each_changed_submodule(self) -> None:
        report = affected_report(changed_submodules=["libs/money", "specs"],
                                 completeness=partial("NOT_EXHAUSTIVE", reasons=["CHANGED_SUBMODULES"]))
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": json.dumps(report), "status": 10}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertIn("\nChanged submodules, whose changes are not read: libs/money, specs.\n", result.stdout)

    def test_the_text_reply_lists_the_broken_uses_of_each_removed_declaration(self) -> None:
        report = json.loads((AFFECTED / "rename.expected.json").read_text())
        unproven = {**report["removed"][0], "name": "gone", "production": [],
                    "completeness": partial("NOT_EXHAUSTIVE", reasons=["REMOVED_STILL_DECLARED:gone"])}
        report["removed"].append(unproven)
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": json.dumps(report)}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn(
            "\nDeclarations this diff removes, and each use outside the diff that no longer compiles:\n"
            "- `old`, function at src/main/a.kt base line 1, used 0 times inside the diff. Broken uses:\n"
            "  - src/main/Use.kt:1 (production)\n"
            "- `gone`, function at src/main/a.kt base line 1, used 0 times inside the diff. No broken use outside "
            "the diff was found. Other uses may be left: REMOVED_STILL_DECLARED:gone.\n",
            result.stdout,
        )


IMPACT = ROOT / "kotlin/apps/control/src/test/resources/impact"


def impact_report(name: str) -> str:
    """A report that the Kotlin tests expect `report impact` to encode, as Kast prints it."""
    return json.dumps(json.loads((IMPACT / f"{name}.expected.json").read_text()), separators=(",", ":"))


class ImpactTest(KastRecipeCase):
    """The recipe passes the seed, flow and scope to `report impact` and prints its report unchanged."""

    COMMAND = ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A", "--seed", "1", "--flow", "kotlin-forward-v1"]

    def test_a_partial_report_passes_unchanged_and_keeps_its_semantic_status(self) -> None:
        report = impact_report("partial")
        plan = [{"prefix": [*self.COMMAND, "--json"], "stdout": report, "status": 10}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A")
        self.assertEqual((10, json.loads(report)), (result.returncode, json.loads(result.stdout)), result.stderr)

    def test_an_accepted_partial_answer_reaches_kast_query_impact_and_keeps_status_10(self) -> None:
        report = impact_report("unproven")
        plan = [{"prefix": [*self.COMMAND, "--accepted-completeness=partial", "--json"], "stdout": report,
                 "status": 10}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--accepted-completeness=partial")
        self.assertEqual((10, json.loads(report)), (result.returncode, json.loads(result.stdout)), result.stderr)
        self.assertEqual({"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE", "PARTIAL_REPLY"]},
                         json.loads(result.stdout)["completeness"])
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--accepted-completeness=partial",
                                    text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual("Impact not complete: not exhaustive, partial reply; the paths stop at:", result.stdout.splitlines()[0])

    def test_an_accepted_completeness_outside_complete_and_partial_runs_no_impact_query(self) -> None:
        for flag in ("--accepted-completeness=qualified", "--accepted-completeness=PARTIAL"):
            with self.subTest(flag=flag):
                result, _ = self.run_recipe([], "impact", "--ref", "exact:v5:A", flag)
                self.assertEqual((2, "ACCEPTED_COMPLETENESS_INVALID"),
                                 (result.returncode, json.loads(result.stdout)["failure"]))

    def test_a_view_flag_leaves_the_json_report_unchanged(self) -> None:
        report = impact_report("partial")
        for view in (["--path", "1"], ["--findings"]):
            with self.subTest(view=view):
                plan = [{"prefix": [*self.COMMAND, "--json"], "stdout": report, "status": 10}]
                result, calls = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", *view)
                self.assertEqual((10, json.loads(report)), (result.returncode, json.loads(result.stdout)), result.stderr)
                self.assertEqual([*self.COMMAND, "--json"], calls[0]["argv"])

    def test_a_kast_refusal_exits_64_and_any_other_rejection_keeps_its_status(self) -> None:
        rejected = '{"type":"REJECTED_DOCUMENT","document":{"status":"REJECTED"}}'
        for stdout, status, expected in ((impact_report("unseeded"), 2, 64), (rejected, 10, 10),
                                         (impact_report("traced"), 0, 0)):
            with self.subTest(stdout=stdout):
                plan = [{"prefix": self.COMMAND, "stdout": stdout, "status": status}]
                result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A")
                self.assertEqual((expected, json.loads(stdout)), (result.returncode, json.loads(result.stdout)))

    def test_invalid_inputs_are_refused_without_a_query(self) -> None:
        for arguments, reason in ((("--seed", "0"), "SEED_INDEX_INVALID"), (("--seed", "01"), "SEED_INDEX_INVALID"),
                                  (("--flow", "KOTLIN_FORWARD_V1"), "FLOW_INVALID"), (("--path", "0"), "PATH_INDEX_INVALID"),
                                  (("--path", "x"), "PATH_INDEX_INVALID"),
                                  (("--path", "1", "--findings"), "IMPACT_VIEW_CONFLICT")):
            with self.subTest(arguments=arguments):
                result, _ = self.run_recipe([], "impact", "--ref", "exact:v5:A", *arguments)
                self.assertEqual((2, reason), (result.returncode, json.loads(result.stdout)["failure"]))

    def test_a_missing_seed_reports_why_kast_issued_none_for_each_invoking_row(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A", "--seed", "2"],
                 "stdout": impact_report("unseeded"), "status": 2}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--seed", "2", text=True)
        self.assertEqual(64, result.returncode)
        self.assertEqual("Refused: PRODUCER_SEED_UNAVAILABLE.", result.stdout.splitlines()[0])
        self.assertIn("Callers rows invoke it without a seed: CONVENTION_CALL 1, JAVA_CALL_SITE 2.",
                      result.stdout.splitlines()[1])
        self.assertIn("Only 1 callers rows carry a seed; choose --seed 1 to 1.", result.stdout.splitlines()[1])


class TextReplyTest(KastRecipeCase):
    """Without --json, each JSON line a command builds is printed as text. The expected text is written out here."""

    maxDiff = None

    def test_find_prints_each_declaration_its_uses_and_the_unresolved_text(self) -> None:
        (self.directory / "a.kt").write_text("package demo\nfun value() =\n    1\n")
        (self.directory / "b.kt").write_text('val x = value()\n// value is documented here\nval s = "value"\n')
        declarations = {"prefix": ["query", "--name", "value", *FIND_FIELDS],
                        "stdout": f'["null {RESULT}",{COMPLETENESS},["exact:v5:A|demo.value|a.kt|13|32|17|FUNCTION"]]'}
        uses = sites_reply("exact:v5:A", "--accounted", sites=[site("b.kt", 1, "val x = value()", 8)],
                           accounted=[at("b.kt", 1, 8)])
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
        empty = {"prefix": ["query", "--name", "other", *FIND_FIELDS], "stdout": f'["null {RESULT}",{COMPLETENESS},[]]'}
        result, _ = self.run_recipe([empty], "find", "a.b", "other", text=True)
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertEqual(
            "Refused a.b: NAME_INVALID.\n"
            "Pass each NAME as one declaration name, without a package, an owner or parameters. Put a name that has spaces "
            "in single quotes. Keep its backticks when it ends with a parenthesis, starts with a symbol or has an "
            "asterisk.\n"
            "other: not complete: not exhaustive. No declaration has this name. Locals not searched.\n"
            "Text matches, 1:\n"
            "  - b.kt:\n"
            "      1: // other\n",
            result.stdout,
        )

    def test_a_capped_list_says_how_many_entries_it_leaves_out(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        (self.directory / "b.kt").write_text("value\nvalue\nvalue\n")
        declarations = {"prefix": ["query", "--name", "value", *FIND_FIELDS],
                        "stdout": f'["null {RESULT}",{COMPLETENESS},["{VALUE_ROW}"]]'}
        uses = sites_reply("exact:v5:A", "--accounted", accounted=[])
        result, _ = self.run_recipe([declarations, uses], "find", "value", "--fields", "lines", "--max-uses", "1",
                                    text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "value: complete. Locals not searched.\n"
            "- demo.value at a.kt line 1, no uses.\n"
            "Text matches that no declaration or use accounts for, 3:\n"
            "  - b.kt:\n"
            "      1: value\n"
            "  (2 more not shown; pass --max-uses all to list them.)\n",
            result.stdout,
        )

    def test_collect_and_call_sites_state_completeness_first(self) -> None:
        plan = [{"prefix": ["query", "--ref", "exact:v5:A", "--relation", "callers", "--retain"],
                 "stdout": f'["null {RESULT}",{COMPLETENESS},[{{"name":"first","signature":null,"ref":"exact:v5:F","file":"a.kt"}}]]'}]
        result, _ = self.run_recipe(plan, "collect", "--ref", "exact:v5:A", "--relation", "callers", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Completeness: complete; 4 stored-lambda calls left out, 2 rows.\n"
            f"Result: {RESULT}\n"
            "- first in a.kt, ref exact:v5:F\n",
            result.stdout,
        )
        plan = [sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references", sites=[site("a.kt", 2, "call()")], counts=(1, 0, 0, 0),
                            completeness=PARTIAL_COMPLETENESS)]
        result, _ = self.run_recipe(plan, "uses", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Uses: not complete: not exhaustive, 1 failure, partial reply, 1 use:\n"
            "- a.kt: 2\n"
            "Left out: 1 documentation link, 0 imports, 0 labels.\n",
            result.stdout,
        )

    def test_refusals_and_kast_rejections_keep_their_reason_and_status(self) -> None:
        result, _ = self.run_recipe([], "collect", "--ref", "exact:v5:A", "--retain", text=True)
        self.assertEqual((2, "Refused: FLAG_OWNED_BY_RECIPE, kast recipe collect --retain.\n"
                              "To select fields, add --json and filter the document that the command prints.\n"),
                         (result.returncode, result.stdout))
        rejection = '{"type":"REJECTED","document":{"rejection":{"type":"REFERENCE_REJECTED"},"next_action":"REACQUIRE"}}'
        result, _ = self.run_recipe([{"prefix": ["query"], "stdout": rejection, "status": 2}], "collect", "--name", "x",
                                    text=True)
        self.assertEqual(2, result.returncode)
        self.assertEqual(
            "type: REJECTED\n"
            "document:\n"
            "  rejection:\n"
            "    type: REFERENCE_REJECTED\n"
            "  next_action: REACQUIRE\n",
            result.stdout,
        )

    def test_dispatch_sites_name_each_target_and_site(self) -> None:
        dispatch = DispatchSitesTest(methodName="test_supers_become_targets_and_the_workspace_domain_has_no_scope")
        dispatch.directory, dispatch.fake, dispatch.log = self.directory, self.fake, self.log
        dispatch.write_sources()
        result, _ = self.run_recipe(dispatch.plan(), "uses", "--dispatch", "--ref", "exact:v5:S", "--impl-exclude",
                                    "*.Fake*", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Dispatch uses of demo.Store.save: complete.\n"
            "Targets:\n"
            "  - demo.Store.save (subject) in src/main/Store.kt\n"
            "  - demo.DiskStore.save (override) in src/main/Disk.kt\n"
            "Excluded overrides:\n"
            "  - demo.FakeStore.save in src/test/Fake.kt: EXCLUDED\n"
            "Uses, 2:\n"
            "  - src/main/Use.kt:2 binds demo.Store.save (subject) from demo.viaInterface\n"
            "  - src/test/UseTest.kt:1 binds demo.DiskStore.save (override) from demo.testViaDisk\n"
            "Left out: 0 documentation links, 1 import, 0 labels.\n",
            result.stdout,
        )

    def test_dispatch_sites_name_a_local_owner_and_an_unproven_owner(self) -> None:
        dispatch = DispatchSitesTest(methodName="test_supers_become_targets_and_the_workspace_domain_has_no_scope")
        dispatch.directory, dispatch.fake, dispatch.log = self.directory, self.fake, self.log
        dispatch.write_sources()
        for owner, expected in (
                ("local/demo.Holder.run/LOCAL_PROPERTY/held", "from demo.Holder.run (local property held)"),
                ("unavailable/UNRESOLVED_DECLARATION", "from an owner Kast could not prove (UNRESOLVED_DECLARATION)")):
            result, _ = self.run_recipe(dispatch.site_plan(owner), "uses", "--dispatch", "--ref", "exact:v5:S", text=True)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertIn("  - src/main/Use.kt:2 binds demo.Store.save (subject) " + expected + "\n", result.stdout)

    def test_affected_lists_each_use_the_diff_leaves_and_asks_for_each_to_be_checked(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "affected", "--base", "main"], "stdout": json.dumps(affected_report())}]
        result, _ = self.run_recipe(plan, "affected", "--base", "main", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "For each declaration this diff changes (base main), the code that uses it and that the diff does not "
            "edit.\n"
            "Summary: 1 changed declaration, 1 with uses outside the diff, 0 not proven; 0 removed declarations, "
            "0 with broken uses, 0 not proven.\n"
            "\n"
            "- `a`, function at src/main/a.kt lines 1-3, used 0 times inside the diff. Uses the diff does not edit:\n"
            "  - src/main/Use.kt:1 (production)\n"
            "  - src/test/UseTest.kt:2 (test)\n"
            "\n"
            "The changed declarations as one result, for --from, --intersect, --minus or --without:\n"
            "Result: RESULT\n"
            "\n"
            "Check every use listed above against the diff. Report each use that the diff breaks as its own finding, "
            "at that use's file and line.\n",
            result.stdout,
        )

    def test_a_partial_impact_names_where_its_paths_stop(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("partial"),
                 "status": 10}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual(
            "Impact not complete: not exhaustive, partial reply; the paths stop at:\n"
            "  - EXECUTION_STOP: 1\n"
            "  - UNRESOLVED_FLOW:EXTERNAL_CALL: 2\n"
            "  - UNRESOLVED_FLOW:UNSUPPORTED_PROPERTY: 1\n"
            f"{LIVE_BASIS}"
            "Path 1: /workspace/File.kt:2:1 `encrypt(secret)` -LOCAL_BINDING-> /workspace/File.kt:3:5 `res`"
            " -LOCAL_READ-> /workspace/File.kt:4:16 `res`,"
            " stops at UNRESOLVED_FLOW:EXTERNAL_CALL in /workspace/File.kt:4:5 `assertThat(res)`\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_a_rejected_impact_completion_keeps_its_status_and_names_an_unplaced_site(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("unproven"),
                 "status": 10}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual(
            "Impact not complete: not exhaustive, partial reply; the paths stop at:\n"
            "  - EXECUTION_STOP: 1\n"
            f"{LIVE_BASIS}"
            "Path 1: /workspace/File.kt@10 (no line: AUTHORITY_MOVED), stops at EXECUTION_STOP\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_a_traced_impact_counts_its_value_paths(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("traced")}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(f"Impact complete: 0 value paths.\n{LIVE_BASIS}Result: {RESULT}\n", result.stdout)

    def test_each_value_path_prints_its_sites_edges_and_stop(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("traced-paths")}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Impact complete: 2 value paths.\n"
            f"{LIVE_BASIS}"
            "Path 1: /workspace/File.kt:2:1 `encrypt(secret)` -LOCAL_BINDING-> /workspace/File.kt:3:5 `res`"
            " -LOCAL_READ-> /workspace/File.kt:4:16 `res`,"
            " stops at UNRESOLVED_FLOW:EXTERNAL_CALL in /workspace/File.kt:4:5 `assertThat(res)`\n"
            "Path 2: /workspace/File.kt@10 (no line: AUTHORITY_MOVED), stops at EXECUTION_STOP\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_a_cut_excerpt_and_a_site_without_a_line_keep_what_the_host_gave(self) -> None:
        report = json.loads(impact_report("traced-paths"))
        first = report["value_paths"][0]
        first["from"]["placement"]["excerpt"].update(text="encrypt(", extent="CUT")
        first["steps"][0]["to"]["placement"] = {"type": "UNPLACED", "cause": "WORK_LIMIT_REACHED"}
        report["value_paths"] = [first]
        report["paths"] = 1
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": json.dumps(report)}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Impact complete: 1 value path.\n"
            f"{LIVE_BASIS}"
            "Path 1: /workspace/File.kt:2:1 `encrypt(`... -LOCAL_BINDING-> /workspace/File.kt@30"
            " (no line: WORK_LIMIT_REACHED) -LOCAL_READ-> /workspace/File.kt:4:16 `res`,"
            " stops at UNRESOLVED_FLOW:EXTERNAL_CALL in /workspace/File.kt:4:5 `assertThat(res)`\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_paths_past_the_bound_are_counted(self) -> None:
        report = json.loads(impact_report("traced-paths"))
        report["value_paths"] = report["value_paths"][1:]
        report["value_paths_left"] = 33
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": json.dumps(report)}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Impact complete: 2 value paths.\n"
            f"{LIVE_BASIS}"
            "Path 1: /workspace/File.kt@10 (no line: AUTHORITY_MOVED), stops at EXECUTION_STOP\n"
            "33 more value paths are not shown.\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_the_recipe_computes_no_line_from_a_readable_file(self) -> None:
        # Offsets 0-9 are line 1 of this file. The Host's placement of the report stays the only line.
        (self.directory / "File.kt").write_text("val a = 1\nval b = produce()\nuse(b) + other(b)\n")
        report = impact_report("traced-paths").replace("/workspace/File.kt", "File.kt")
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": report}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A")
        self.assertEqual((0, json.loads(report)), (result.returncode, json.loads(result.stdout)), result.stderr)

    def test_path_prints_one_value_path_in_full(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("traced-paths")}]
        result, calls = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--path", "1", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("--path", calls[0]["argv"])
        self.assertEqual(
            "Impact complete: 2 value paths.\n"
            f"{LIVE_BASIS}"
            "Path 1 of 2:\n"
            "  from /workspace/File.kt:2:1 `encrypt(secret)`\n"
            "  -LOCAL_BINDING-> /workspace/File.kt:3:5 `res`\n"
            "  -LOCAL_READ-> /workspace/File.kt:4:16 `res`\n"
            "  stops at UNRESOLVED_FLOW:EXTERNAL_CALL in /workspace/File.kt:4:5 `assertThat(res)`\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_path_of_a_partial_impact_still_says_it_is_not_complete(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("partial"),
                 "status": 10}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--path", "1", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual(
            "Impact not complete: not exhaustive, partial reply; the paths stop at:\n"
            "  - EXECUTION_STOP: 1\n"
            "  - UNRESOLVED_FLOW:EXTERNAL_CALL: 2\n"
            "  - UNRESOLVED_FLOW:UNSUPPORTED_PROPERTY: 1\n"
            f"{LIVE_BASIS}"
            "Path 1 of 1:\n"
            "  from /workspace/File.kt:2:1 `encrypt(secret)`\n"
            "  -LOCAL_BINDING-> /workspace/File.kt:3:5 `res`\n"
            "  -LOCAL_READ-> /workspace/File.kt:4:16 `res`\n"
            "  stops at UNRESOLVED_FLOW:EXTERNAL_CALL in /workspace/File.kt:4:5 `assertThat(res)`\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_a_site_on_another_basis_prints_its_own_basis(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("partial-peer"),
                 "status": 10}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual(
            "Impact not complete: not exhaustive, partial reply; the paths stop at:\n"
            "  - UNRESOLVED_FLOW:EXTERNAL_CALL: 1\n"
            f"{LIVE_BASIS}"
            "Path 1: /workspace/File.kt:2:1 `encrypt(secret)`,"
            " stops at UNRESOLVED_FLOW:EXTERNAL_CALL in /peer/Peer.kt:5:1 `f(res)`"
            " [basis: /workspace, Host 00000000-0000-0000-0000-0000000000aa, epoch 7]\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_findings_prints_where_the_paths_stop_without_the_paths(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("partial"),
                 "status": 10}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--findings", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual(
            "Impact not complete: not exhaustive, partial reply; the paths stop at:\n"
            "  - EXECUTION_STOP: 1\n"
            "  - UNRESOLVED_FLOW:EXTERNAL_CALL: 2\n"
            "  - UNRESOLVED_FLOW:UNSUPPORTED_PROPERTY: 1\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_findings_of_a_complete_impact_name_none(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("traced-paths")}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--findings", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Impact complete: 2 value paths.\n"
            "No stop findings: the investigation is complete.\n"
            f"Result: {RESULT}\n",
            result.stdout,
        )

    def test_a_path_past_the_printed_paths_is_refused(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("traced-paths")}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--path", "3", text=True)
        self.assertEqual(64, result.returncode, result.stderr)
        self.assertEqual("Refused: PATH_NOT_SHOWN.", result.stdout.splitlines()[0])
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", "--path", "3")
        self.assertEqual((64, "PATH_NOT_SHOWN", 3, 2), (result.returncode, *(json.loads(result.stdout)[key] for key in ("failure", "path", "shown"))))

    def test_an_incomplete_seed_listing_is_stated_before_the_paths(self) -> None:
        plan = [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("traced-unproven-listing")}]
        result, _ = self.run_recipe(plan, "impact", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        self.assertEqual(LIVE_BASIS.rstrip("\n"), lines[1])
        self.assertTrue(lines[2].startswith("Seed listing: not complete: not exhaustive, partial reply (CALLBACK_GRAPH_UNPROVEN). Kast did not"),
                        lines)


class ImpactScopeTest(KastRecipeCase):
    """Kast applies the relation scope and declared effect sets to the callers query only; the recipe passes them unchanged."""

    def plan(self) -> list[dict]:
        return [{"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A"], "stdout": impact_report("traced")}]

    def test_the_relation_scope_and_named_declared_effect_sets_reach_kast_unchanged(self) -> None:
        (self.directory / "src/main").mkdir(parents=True)
        result, calls = self.run_recipe(
            self.plan(), "impact", "--ref", "exact:v5:A", "--relation-sources=production", "--seed", "1",
            "--relation-in", "src/main", "--declared-effects=acme-steps,acme-mocking")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A", "--seed", "1", "--flow", "kotlin-forward-v1",
             "--relation-sources=production", "--relation-in", "src/main", "--declared-effects=acme-steps,acme-mocking", "--json"],
            calls[0]["argv"])

    def test_a_declared_effect_set_selection_reaches_kast_as_given(self) -> None:
        for selection in (["--declared-effects"], ["--declared-effects=acme-steps"], []):
            result, calls = self.run_recipe(self.plan(), "impact", "--ref", "exact:v5:A", *selection)
            self.assertEqual(0, result.returncode, (selection, result.stderr))
            self.assertEqual(selection, [word for word in calls[0]["argv"] if word.startswith("--declared-effects")])

    def test_the_flow_reaches_kast_in_the_cli_spelling(self) -> None:
        _, calls = self.run_recipe(self.plan(), "impact", "--ref", "exact:v5:A", "--flow", "kotlin-java-forward-v2")
        run = calls[0]["argv"]
        self.assertEqual("kotlin-java-forward-v2", run[run.index("--flow") + 1])

    def test_a_malformed_selection_or_flag_runs_no_query(self) -> None:
        for argument, reason in (("--declared-effects=a,,b", "DECLARED_EFFECT_SET_IDS_INVALID"),
                                 ("--declared-effects=a b", "DECLARED_EFFECT_SET_IDS_INVALID"),
                                 ("--declared-effects=", "FLAG_VALUE_MISSING"),
                                 ("--relation-in", "FLAG_VALUE_MISSING"), ("--tests-only", "FLAG_UNKNOWN")):
            with self.subTest(argument=argument):
                result, _ = self.run_recipe([], "impact", "--ref", "exact:v5:A", argument)
                self.assertEqual((2, reason), (result.returncode, json.loads(result.stdout)["failure"]))


CALLERS = ROOT / "kotlin/apps/control/src/test/resources/callers"


def callers_report(name: str) -> str:
    """A report that the Kotlin tests expect `report callers` to encode, as Kast prints it."""
    return json.dumps(json.loads((CALLERS / f"{name}.expected.json").read_text()), separators=(",", ":"))


class CallersTest(KastRecipeCase):
    """The recipe passes the declaration, scope and declared effect sets to `report callers` and prints its report unchanged."""

    COMMAND = ["--internal-entrypoint=query", "report", "callers", "--ref", "exact:v5:A"]

    def test_the_scope_and_declared_effect_sets_reach_kast_and_a_complete_report_passes_unchanged(self) -> None:
        report = callers_report("complete")
        plan = [{"prefix": [*self.COMMAND, "--relation-sources=production", "--declared-effects=acme-steps", "--json"],
                 "stdout": report}]
        result, _ = self.run_recipe(plan, "callers", "--ref", "exact:v5:A", "--relation-sources=production",
                                    "--declared-effects=acme-steps")
        self.assertEqual((0, json.loads(report)), (result.returncode, json.loads(result.stdout)), result.stderr)

    def test_an_incomplete_report_keeps_status_10_and_a_kast_refusal_exits_64(self) -> None:
        refusal = '{"type":"RECIPE_REJECTED","failure":"RESULT_NOT_RETAINED"}'
        for stdout, status, expected in ((callers_report("unproven"), 10, 10), (refusal, 6, 64)):
            with self.subTest(status=status):
                plan = [{"prefix": self.COMMAND, "stdout": stdout, "status": status}]
                result, _ = self.run_recipe(plan, "callers", "--ref", "exact:v5:A")
                self.assertEqual((expected, json.loads(stdout)), (result.returncode, json.loads(result.stdout)))

    def test_an_accepted_partial_answer_reaches_kast_query_callers(self) -> None:
        report = callers_report("unproven")
        plan = [{"prefix": [*self.COMMAND, "--accepted-completeness=partial", "--json"], "stdout": report,
                 "status": 10}]
        result, _ = self.run_recipe(plan, "callers", "--ref", "exact:v5:A", "--accepted-completeness=partial")
        self.assertEqual((10, json.loads(report)), (result.returncode, json.loads(result.stdout)), result.stderr)

    def test_flags_outside_the_relation_scope_or_malformed_set_ids_run_no_query(self) -> None:
        for arguments, reason in ((["--in", "src"], "FLAG_UNKNOWN"),
                                  (["--relation", "callees"], "FLAG_UNKNOWN"),
                                  (["--declared-effects=a,,b"], "DECLARED_EFFECT_SET_IDS_INVALID"),
                                  (["--accepted-completeness=qualified"], "ACCEPTED_COMPLETENESS_INVALID")):
            with self.subTest(arguments=arguments):
                result, _ = self.run_recipe([], "callers", "--ref", "exact:v5:A", *arguments)
                self.assertEqual((2, reason), (result.returncode, json.loads(result.stdout)["failure"]))

    def test_a_complete_report_names_each_caller_and_why_each_site_calls(self) -> None:
        plan = [{"prefix": self.COMMAND, "stdout": callers_report("complete")}]
        result, _ = self.run_recipe(plan, "callers", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        self.assertEqual("Callers: complete, 1 caller.", lines[0])
        self.assertIn("- demo.Steps.run (exact:v5:run)", lines)
        self.assertTrue(any(line.startswith("  - Steps.kt:1 ") for line in lines), lines)
        self.assertTrue(any(line.startswith("  - Steps.kt:2 ") and "steps.step" in line for line in lines), lines)
        self.assertIn("Callable references with no caller row, 1. The compiler passes each as a function object, so"
                      " the function that encloses it does not call the declaration there:", lines)
        self.assertIn("  - Steps.kt:3 function value", lines)
        self.assertEqual(f"Result: {RESULT}", lines[-1])

    def test_callable_references_past_the_listing_limit_are_counted(self) -> None:
        report = json.loads(callers_report("complete"))
        report["unlisted_callable_references"] = 2
        plan = [{"prefix": self.COMMAND, "stdout": json.dumps(report)}]
        result, _ = self.run_recipe(plan, "callers", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        self.assertTrue(any(line.startswith("Callable references with no caller row, 3.") for line in lines), lines)
        self.assertIn("2 more callable references are counted, not listed.", lines)

    def test_an_unproven_report_lists_each_use_without_a_proven_caller_and_the_instruction(self) -> None:
        plan = [{"prefix": self.COMMAND, "stdout": callers_report("unproven"), "status": 10}]
        result, _ = self.run_recipe(plan, "callers", "--ref", "exact:v5:A", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        self.assertEqual("Callers: not complete: not exhaustive, partial reply (CALLBACK_GRAPH_UNPROVEN), 1 proven caller.", lines[0])
        self.assertIn("  - Steps.kt:2 unproven (UNAVAILABLE: UNSUPPORTED_CALLBACK_SUPPLY)", lines)
        self.assertIn("Source uses in the same scope with no proven caller, 1 use (2 more are listed above)."
                      " Each names where the call text is, not who runs it:", lines)
        self.assertIn("  - Steps.kt:3", lines)
        self.assertFalse(any("counted, not listed" in line for line in lines), lines)
        self.assertIn(json.loads(callers_report("unproven"))["instruction"], lines)

    def test_an_incomplete_report_names_the_file_and_range_of_each_located_omission(self) -> None:
        report = callers_report("qualified-omission")
        plan = [{"prefix": self.COMMAND, "stdout": report, "status": 10}]
        result, _ = self.run_recipe(plan, "callers", "--ref", "exact:v5:A")
        self.assertEqual((10, json.loads(report)), (result.returncode, json.loads(result.stdout)), result.stderr)
        result, _ = self.run_recipe(plan, "callers", "--ref", "exact:v5:A", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        index = lines.index("Located omissions, where callers can be missing:")
        self.assertEqual("  - Steps.kt@120-128 UNRESOLVED_TARGET", lines[index + 1])

    def test_located_omissions_past_the_bound_are_counted(self) -> None:
        report = json.loads(callers_report("qualified-omission"))
        report["omission_samples"]["remaining"] = 3
        plan = [{"prefix": self.COMMAND, "stdout": json.dumps(report), "status": 10}]
        result, _ = self.run_recipe(plan, "callers", "--ref", "exact:v5:A", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertIn("3 more located omissions are not listed.", result.stdout.splitlines())


class RelationVerbTest(KastRecipeCase):
    """callees and implementations are one relation query each; uses and check name existing commands."""

    def relation_plan(self, relation: str, *scope: str) -> list[dict]:
        return [{"prefix": ["query", "--ref", "exact:v5:A", "--relation", relation, *scope,
                            "--fields", "name,signature,location", "--retain"],
                 "stdout": f'["null {RESULT}",{COMPLETENESS},[{{"name":"first"}}]]'}]

    def test_callees_and_implementations_query_their_relation_with_the_scope(self) -> None:
        (self.directory / "src").mkdir(parents=True)
        for verb, extra, relation in (("callees", [], "callees"), ("implementations", [], "implementations"),
                                      ("implementations", ["--supers"], "supers")):
            with self.subTest(verb=verb, extra=extra):
                plan = self.relation_plan(relation, "--relation-in", "src")
                result, _ = self.run_recipe(plan, verb, "--ref", "exact:v5:A", *extra, "--relation-in", "src")
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual(["first"], [row["name"] for row in json.loads(result.stdout)["items"]])

    def test_the_line_of_a_constructor_selects_that_constructor(self) -> None:
        # The offset counts UTF-16 units of text with LF line ends and no byte order mark.
        java = "\ufeffclass Box {\r\n    // \U0001f600\r\n    public Box(int size) {}\r\n    Box copy() { return new Box(1); }\r\n}\r\n"
        kotlin = "class Slot(size: Int) {\n    constructor() : this(1)\n}\n"
        (self.directory / "Box.java").write_bytes(java.encode())
        (self.directory / "Slot.kt").write_text(kotlin)
        for file, name, line, offset in (("Box.java", "Box", 3, 33), ("Slot.kt", "Slot", 2, 28),
                                         ("Slot.kt", "`Slot`", 2, 28)):
            with self.subTest(file=file):
                plan = [{"prefix": ["query", "--file", file, "--offset", str(offset)],
                         "stdout": f'["null {RESULT}",{COMPLETENESS},["exact:v5:A@0@4"]]'},
                        *self.relation_plan("callees")]
                result, _ = self.run_recipe(plan, "callees", "--name", name, "--file", file, "--line", str(line))
                self.assertEqual(0, result.returncode, result.stderr + result.stdout)
        # A line that only calls a constructor still selects the class by its name.
        plan = [{"prefix": ["query", "--name", "Box", "--in", "Box.java"], "stdout": "{}", "status": 9}]
        result, _ = self.run_recipe(plan, "callees", "--name", "Box", "--file", "Box.java", "--line", "4")
        self.assertEqual(9, result.returncode)

    def test_a_partial_answer_names_a_submodule_apart_from_a_file_that_kast_did_not_read(self) -> None:
        (self.directory / "b.kt").write_text("val x = value()\n")
        (self.directory / "lib").mkdir()
        for unread, words in (
            ('"lib"', "Git did not check out lib (run git submodule update --init --recursive)"),
            ('"Shop.groovy","lib"', "Kast has no compiler facts for source that can hold more rows: Shop.groovy; "
                                    "Git did not check out lib (run git submodule update --init --recursive)"),
        ):
            summary = with_gaps(COMPLETENESS, "OMISSIONS").replace('"gaps":', f'"not_imported":[{unread}],"gaps":')
            partial = sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references",
                                  "--accepted-completeness=partial",
                                  sites=[site("b.kt", 1, "val x = value()", 8)], completeness=summary)
            command = ("uses", "--ref", "exact:v5:A", "--accepted-completeness=partial")
            result, _ = self.run_recipe([{**partial, "status": 10}], *command, text=True)
            self.assertIn(f"; {words}, 1 ", result.stdout.splitlines()[0])

    def test_callees_take_no_accepted_completeness(self) -> None:
        # The declaration itself holds each call, so other source cannot leave this relation open.
        result, _ = self.run_recipe([], "callees", "--ref", "exact:v5:A", "--accepted-completeness=partial")
        self.assertEqual((2, "FLAG_UNKNOWN"), (result.returncode, json.loads(result.stdout)["failure"]))

    def test_implementations_that_other_source_can_add_to_name_that_source(self) -> None:
        plan = [{"prefix": ["query", "--ref", "exact:v5:A", "--relation", "implementations"],
                 "stdout": SOURCE_NOT_IMPORTED, "status": 10}]
        result, _ = self.run_recipe(plan, "implementations", "--ref", "exact:v5:A", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual("Not complete: 1 row is proven, and more can exist in:\n"
                         "- Shop.groovy: Kast has no compiler facts for this source.\n"
                         "Add --accepted-completeness=partial to read the proven rows.\n", result.stdout)
        (self.directory / "it's lib").mkdir()
        absent = SOURCE_NOT_IMPORTED.replace('"Shop.groovy","start":8,"end":13', '"it\'s lib","start":0,"end":1')
        result, _ = self.run_recipe([{**plan[0], "stdout": absent}], "implementations", "--ref", "exact:v5:A", text=True)
        self.assertEqual("Not complete: 1 row is proven, and more can exist in:\n"
                         "- it's lib: Git did not check out this submodule. Run git submodule update --init --recursive.\n"
                         "Add --accepted-completeness=partial to read the proven rows.\n", result.stdout)
        plan = [{**plan[0], "stdout": UNREADABLE_LIBRARY}]
        result, _ = self.run_recipe(plan, "implementations", "--ref", "exact:v5:A", text=True)
        self.assertEqual("Not complete: 1 row is proven, and more can exist in:\n"
                         "- module shop.main: Kast cannot read its library pay.jar.\n"
                         "Add --accepted-completeness=partial to read the proven rows.\n", result.stdout)
        accepted = self.relation_plan("implementations", "--accepted-completeness=partial")
        result, _ = self.run_recipe(accepted, "implementations", "--ref", "exact:v5:A", "--accepted-completeness=partial")
        self.assertEqual(["first"], [row["name"] for row in json.loads(result.stdout)["items"]])

    def test_relation_rows_name_each_declaration_at_its_line(self) -> None:
        # UTF-16 offsets: "é" is one unit in two bytes, so line 3 starts at offset 12, which is byte 13.
        (self.directory / "A.kt").write_text("é = 1\nfun f\nclass B\n", encoding="utf-8")
        rows = [
            {"name": "B", "signature": {"type": "class-like", "qualified_identity": "demo.B"},
             "ref": "exact:v5:B", "file": "A.kt", "start": 12},
            {"name": "<anonymous-object>", "signature": {"type": "ANONYMOUS_OBJECT", "address": {"kind": "x"}},
             "ref": "exact:v5:O", "file": "A.kt", "start": 6},
            {"name": "f", "signature": {"type": "FUNCTION", "qualified_identity": "demo.f",
                                        "value_parameters": ["kotlin/collections/List<kotlin/String>", "kotlin/Int"]},
             "ref": "exact:v5:F", "file": "A.kt", "start": 7},
            {"name": "lib", "signature": {"type": "class-like", "qualified_identity": "lib.Lib"},
             "ref": "exact:v5:L", "file": "/absent/lib.kt", "start": 0},
        ]
        plan = [{"prefix": ["query", "--ref", "exact:v5:A", "--relation", "implementations",
                            "--fields", "name,signature,location", "--retain"],
                 "stdout": f'["null {RESULT}",{COMPLETENESS},{json.dumps(rows, separators=(",", ":"))}]'}]
        result, _ = self.run_recipe(plan, "implementations", "--ref", "exact:v5:A")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([3, 2, 2, None], [row.get("line") for row in json.loads(result.stdout)["items"]])
        plan_text = [dict(plan[0])]
        result, _ = self.run_recipe(plan_text, "implementations", "--ref", "exact:v5:A", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        self.assertIn("- demo.B at A.kt:3, ref exact:v5:B", lines)
        self.assertIn("- anonymous object at A.kt:2, ref exact:v5:O", lines)
        self.assertIn("- demo.f(List<String>, Int) at A.kt:2, ref exact:v5:F", lines)
        self.assertTrue(any(line.startswith("- lib ") and "/absent/lib.kt" in line for line in lines), lines)

    def test_relation_verbs_refuse_declared_effects_and_flags_outside_the_relation_scope(self) -> None:
        for verb in ("callees", "implementations"):
            for flag in ("--declared-effects", "--in", "--relation"):
                with self.subTest(verb=verb, flag=flag):
                    result, _ = self.run_recipe([], verb, "--ref", "exact:v5:A", flag)
                    self.assertEqual((2, "FLAG_UNKNOWN"),
                                     (result.returncode, json.loads(result.stdout)["failure"]))

    def test_uses_names_call_sites_and_dispatch_sites(self) -> None:
        (self.directory / "src").mkdir(parents=True)
        # The same report as the call-sites case, so its recorded projection serves both.
        reply = sites_reply("exact:v5:A", "--omit-line-text", "--list-callable-references", "--relation-in", "src", "--jq",
                            sites=[site("a.kt", 2, "call()", 0), site("b.kt", 1, "class B : A", 10, "TYPE")],
                            counts=(1, 2, 3, 4))
        result, _ = self.run_recipe([reply], "uses", "--ref", "exact:v5:A", "--relation-in", "src")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["a.kt", "b.kt"], [listed["file"] for listed in json.loads(result.stdout)["uses"]])
        # A class subject has no dispatch sites, so dispatch-sites refuses it after its own declaration read.
        dispatch = [{"prefix": ["query", "--ref", "exact:v5:S", "--fields", "name,signature,location", "--retain"],
                     "stdout": f'["null {RESULT}",{COMPLETENESS},["CLASSLIKE|exact:v5:S|qualified|demo.Store|src/main/Store.kt|10"]]'}]
        result, _ = self.run_recipe(dispatch, "uses", "--dispatch", "--ref", "exact:v5:S")
        self.assertEqual((64, "SUBJECT_NOT_OVERRIDABLE"),
                         (result.returncode, json.loads(result.stdout)["failure"]), result.stdout)

    def test_check_runs_the_diagnostic_check_and_keeps_its_status(self) -> None:
        projected = {"completeness": {"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE", "PARTIAL_REPLY"]},
                     "diagnostics": [], "coverage": None}
        plan = [{"prefix": ["diagnostic", "check", "--path", "src/A.kt", "--max-diagnostics", "5", "--jq"],
                 "stdout": json.dumps(projected), "status": 10}]
        result, calls = self.run_recipe(plan, "check", "src/A.kt", "--max-diagnostics", "5")
        self.assertEqual((10, projected), (result.returncode, json.loads(result.stdout)))
        argv = calls[0]["argv"]
        self.assertEqual("--json", argv[-1])
        program = argv[argv.index("--jq") + 1]
        # Under a reference jq, the shipped program must give each projection. Without jq, as on a portable host,
        # PublicJqLibraryTest evaluates the same program on Kast's embedded engine.
        jq = shutil.which("jq")
        if jq is None:
            return
        coverage = {"requested_path": "src/A.kt", "files_discovered": 1, "files_analyzed": 1, "files_skipped": 0,
                    "exhaustive": True}
        finding = {"severity": "error", "code": "UNRESOLVED_REFERENCE", "message": "x",
                   "location": {"candidate_selector": "c", "file": "src/A.kt",
                                "range": {"start_inclusive": 0, "end_exclusive": 1}}}
        replies = (
            ({"type": "COMPLETE", "document": {"operation": "diagnostic.check", "status": "COMPLETE",
                                               "diagnostics": [finding], "analysis_kind": "IDE_FILE_DIAGNOSTICS",
                                               "coverage": coverage}},
             {"completeness": {"state": "COMPLETE", "gaps": []}, "diagnostics": [finding], "coverage": coverage}),
            ({"type": "PARTIAL", "document": {"operation": "diagnostic.check", "status": "PARTIAL", "diagnostics": [],
                                              "qualification": {"known_diagnostic_count": 0},
                                              "analysis_kind": "IDE_FILE_DIAGNOSTICS",
                                              "coverage": {**coverage, "exhaustive": False}}},
             {"completeness": {"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE", "PARTIAL_REPLY"]}, "diagnostics": [],
              "coverage": {**coverage, "exhaustive": False}, "qualification": {"known_diagnostic_count": 0}}),
            (NO_KOTLIN_FILE, NO_KOTLIN_FILE),
        )
        for reply, expected in replies:
            with self.subTest(reply=reply["type"]):
                evaluated = subprocess.run([jq, "-c", program], input=json.dumps(reply), capture_output=True,
                                           text=True, check=True)
                self.assertEqual(expected, json.loads(evaluated.stdout))

    def test_check_renders_its_completeness_and_each_finding_as_text(self) -> None:
        projected = {"completeness": {"state": "COMPLETE", "gaps": []},
                     "diagnostics": [{"severity": "error", "code": "UNRESOLVED_REFERENCE", "message": "Unresolved x",
                                      "location": {"candidate_selector": "c", "file": "src/A.kt",
                                                   "range": {"start_inclusive": 4, "end_exclusive": 5}}}],
                     "coverage": {"requested_path": "src/A.kt", "files_discovered": 1, "files_analyzed": 1,
                                  "files_skipped": 0, "exhaustive": True}}
        plan = [{"prefix": ["diagnostic", "check", "--path", "src/A.kt", "--jq"], "stdout": json.dumps(projected)}]
        result, _ = self.run_recipe(plan, "check", "src/A.kt", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("Diagnostics: complete, 1 finding:\n"
                         "- error UNRESOLVED_REFERENCE at src/A.kt, UTF-16 offset 4: Unresolved x\n"
                         "Kotlin files analyzed: 1 of 1. Java files are not checked.\n", result.stdout)

    def test_check_names_each_source_root_created_after_the_import_and_its_recovery(self) -> None:
        projected = {"completeness": {"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE", "PARTIAL_REPLY"]},
                     "diagnostics": [],
                     "coverage": {"requested_path": "core", "files_discovered": 1, "files_analyzed": 1,
                                  "files_skipped": 0, "exhaustive": False},
                     "qualification": {"known_diagnostic_count": 0, "limitations": [
                         {"file": "core/src/test/kotlin", "reason": "OUTSIDE_SOURCE_CONTENT"}]},
                     "live": {"root": "/repo"}}
        plan = [{"prefix": ["diagnostic", "check", "--path", "core", "--jq"], "stdout": json.dumps(projected),
                 "status": 10}]
        result, _ = self.run_recipe(plan, "check", "core", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual("Diagnostics: not complete: not exhaustive, partial reply, 0 findings.\n"
                         "Kotlin files analyzed: 1 of 1. Java files are not checked.\n"
                         "Not checked: core/src/test/kotlin (OUTSIDE_SOURCE_CONTENT).\n"
                         "The imported workspace does not contain that source. Run kast stop --workspace /repo, then "
                         "check again. The next Host start imports the workspace again.\n"
                         "An answer that is not complete does not show that the path is clean.\n", result.stdout)

    def test_check_places_each_finding_on_its_line_from_any_directory(self) -> None:
        root = self.directory / "checkout"
        (root / "src").mkdir(parents=True)
        # A BOM, a carriage return, a two-byte letter and a surrogate pair each separate bytes from UTF-16 offsets.
        (root / "src/A.kt").write_bytes("\ufeffval é = 1\r\nval s = \"\U0001f600\"\r\nval x = y\r\n".encode())
        offsets = {"src/A.kt": (0, 10, 23, 31, 900), "src/Absent.kt": (0,)}
        findings = [{"severity": "ERROR", "code": "UNRESOLVED_REFERENCE",
                     "message": 'see "file":"src/A.kt","range":{"start_inclusive":0',
                     "location": {"candidate_selector": "c", "file": file,
                                  "range": {"start_inclusive": start, "end_exclusive": start + 1}}}
                    for file, starts in offsets.items() for start in starts]
        projected = {"completeness": {"state": "COMPLETE", "gaps": []}, "diagnostics": findings,
                     "coverage": {"requested_path": "src", "files_discovered": 2, "files_analyzed": 2,
                                  "files_skipped": 0, "exhaustive": True},
                     "live": {"root": str(root), "epoch": 7, "content_view": "SAVED_PSI_COMMITTED"}}
        plan = [{"prefix": ["diagnostic", "check", "--path", "src", "--jq"],
                 "stdout": json.dumps(projected, separators=(",", ":"))}]
        # The scripted run starts outside the workspace root, so only the root in "live" finds the file.
        result, _ = self.run_recipe(plan, "check", "src")
        reported = json.loads(result.stdout)
        self.assertEqual([1, 2, 3, 3, None, None],
                         [finding["location"].pop("line", None) for finding in reported["diagnostics"]])
        self.assertEqual(projected, reported)
        text, _ = self.run_recipe(plan, "check", "src", text=True)
        self.assertEqual(["src/A.kt:1:", "src/A.kt:2:", "src/A.kt:3:", "src/A.kt:3:", "src/A.kt, UTF-16 offset 900:",
                          "src/Absent.kt, UTF-16 offset 0:"],
                         [line.split(" at ")[1].split(" see ")[0] for line in text.stdout.splitlines()
                          if line.startswith("- ")])

    def test_check_says_that_a_path_without_a_kotlin_file_is_not_checked(self) -> None:
        plan = [{"prefix": ["diagnostic", "check", "--path", "src/A.java", "--jq"],
                 "stdout": json.dumps(NO_KOTLIN_FILE), "status": 10}]
        text, _ = self.run_recipe(plan, "check", "src/A.java", text=True)
        self.assertEqual((10, "Diagnostics: refused (SCOPE_EMPTY). The path has no Kotlin source file.\n"
                              "kast check does not support Java. To check Java files, run the Gradle build.\n"),
                         (text.returncode, text.stdout))
        document, _ = self.run_recipe(plan, "check", "src/A.java")
        self.assertEqual((10, NO_KOTLIN_FILE), (document.returncode, json.loads(document.stdout)))

    def test_check_refuses_a_missing_path_or_an_invalid_limit_without_a_query(self) -> None:
        for arguments in ([], ["--path"], ["src/A.kt", "--max-diagnostics", "0"], ["src/A.kt", "--other"]):
            with self.subTest(arguments=arguments):
                result, _ = self.run_recipe([], "check", *arguments)
                self.assertNotEqual(0, result.returncode)



WALK_RESULT = "result:v1:7a1c0e52-3b9d-4f6a-8c2e-5d4b3a2f1e0d"
WALK_STEP = {"type": "WALK", "relation": "CALLERS", "extent": {"type": "THROUGH_DEPTH", "maximum_depth": 2},
             "strategy": {"type": "BREADTH_FIRST"}}


def walk_node(selector: str, name: str, qualified: str, start: int, end: int) -> dict:
    """One endpoint of a traversal record, in the shape of the production-serialized traversalFirst endpoints."""
    return {"selector": selector, "kind": "FUNCTION", "name": name, "qualified_identity": qualified, "file": "Steps.kt",
            "range": {"start_inclusive": start, "end_exclusive": end},
            "compiler_evidence": {"identity": "canonical-signature-sha256-v1|" + "0" * 64,
                                 "signature": {"type": "FUNCTION", "qualified_identity": qualified,
                                               "receiver": {"type": "ABSENT"}, "context_receivers": [],
                                               "value_parameters": [], "type_parameter_count": 0}}}


def walk_observation(checkpoint: int, coverage: dict, reached: int) -> dict:
    """One walk observation as installed Kast 0.0.5622 encodes it: each checkpoint of the walk is its own entry."""
    return {"subject": "exact:v5:T", "relation": "CALLERS", "extent": WALK_STEP["extent"], "expanded_frontier": 1,
            "progress": {"checkpoint_sequence": checkpoint, "total_reads": 2, "total_edges": 2,
                         "maximum_depth_reached": reached},
            "strategy": {"type": "BREADTH_FIRST"}, "partial_expansions": [], "coverage": coverage,
            "requested_domain": "WORKSPACE", "domain_fingerprint": "8" * 64, "inherited_omissions": [],
            "reference_occurrences": [], "scope_exclusions": [], "callback_observations": [],
            "callable_observations": []}


def walk_page(*, records: list[dict], rows: tuple[int, int, int], next_cursor: int | None,
              evidence: tuple[str, int, int, int] = ("FINAL", 0, 0, 0), observations: list[dict] = (),
              omissions: list[dict] = (), partial: dict | None = None, extent: dict | None = None) -> dict:
    """A WALK page derived from the production-serialized traversalFirst reply.

    ROWS is the row window (start, end, total) and EVIDENCE the evidence window (type, start, end, total). A partial
    page carries Kast's interpretation and qualification, as a read of a rejected walk's retained rows does.
    """
    reply = json.loads((FIXTURES / "answers.json").read_text())["traversalFirst"]
    document = reply["document"]
    document["question"]["steps"] = [{**WALK_STEP, "extent": extent or WALK_STEP["extent"]}]
    document["question"]["output"] = {"type": "TRAVERSAL_RECORDS"}
    document["question"]["proof_model"] = {"id": "COMPILER_RESOLVED_STATIC_V1"}
    document["items"] = records
    document["row_window"] = {"type": "MORE" if next_cursor is not None else "FINAL",
                              "start": rows[0], "end": rows[1], "total": rows[2]}
    if next_cursor is None:
        document.pop("next_cursor", None)
    else:
        document["next_cursor"] = next_cursor
    window, start, end, total = evidence
    document["evidence_window"] = {"type": window, "start": start, "end": end, "total": total}
    document["walk_observations"] = list(observations)
    document["omissions"] = list(omissions)
    document["original_evidence_summary"] = {"failure_count": 0, "omission_count": len(omissions) if partial else 0,
                                             "evidence_count": total}
    document["retention"] = {"kind": "RETAINED", "reference": WALK_RESULT}
    if partial is not None:
        reply["type"] = "PARTIAL"
        document["status"] = "PARTIAL"
        document["coverage"] = {"exhaustive": False}
        document["original_evidence_summary"]["omission_count"] = partial["omissions"]
        document["interpretation"] = {"type": "POLICY_REJECTED_EVIDENCE", "model": "COMPILER_RESOLVED_STATIC_V1",
                                      "cause": {"type": partial["cause"]},
                                      "original_coverage": {"type": "PARTIAL", "known_minimum": 1,
                                                           "limitations": partial["limitations"],
                                                           "progress": {"type": "TERMINAL_INCOMPLETE",
                                                                        "reason": "UPSTREAM_INCOMPLETE"}}}
        document["qualification"] = {"known_minimum": 1, "limitations": partial["limitations"],
                                     "progress": {"type": "TERMINAL_INCOMPLETE", "reason": "UPSTREAM_INCOMPLETE"}}
        document["terminal_reason"] = "upstream-incomplete"
    return reply


class WalkTest(KastRecipeCase):
    """kast walk runs one WALK, reads every record and evidence page, and keeps the walk's own completeness."""

    maxDiff = None
    TARGET = walk_node("exact:v5:T", "target", "demo.target", 125, 146)
    RUN = walk_node("exact:v5:run", "run", "demo.Steps.run", 0, 98)
    OUTER = walk_node("exact:v5:outer", "outer", "demo.outer", 200, 260)

    def setUp(self) -> None:
        super().setUp()
        # Each line is ten characters and a newline, so the line of offset N is N // 11 + 1.
        (self.directory / "Steps.kt").write_text(("x" * 10 + "\n") * 30)

    @staticmethod
    def record(depth: int, source: dict, target: dict, at: int, ref: str | None = None) -> dict:
        relation = {"meaning": "CALLERS", "source": source, "target": target,
                    "occurrence": {"candidate_selector": f"candidate:v5:{at}", "file": "Steps.kt",
                                   "range": {"start_inclusive": at, "end_exclusive": at + 6}},
                    "provenance": "K2_AUTHORED_SOURCE", "coverage": "EXACT_COMPILER_CONFIRMED",
                    "attribution": {"kind": "LEXICAL"}}
        return {"type": "TRAVERSAL_RECORD", "ref": ref or source["selector"],
                "record": {"depth": depth, "relation": relation}}

    @staticmethod
    def call(reply: dict, status: int = 0) -> dict:
        """One `kast query --request` call whose scripted reply the shipped projection reads under jq."""
        return {"prefix": ["query", "--request"], "report": reply, "status": status}

    @staticmethod
    def read(cursor: int, evidence: int | None = None) -> dict:
        request = {"type": "READ_RESULT", "result": WALK_RESULT, "cursor": cursor,
                   "output": {"type": "TRAVERSAL_RECORDS"},
                   "execution_budget": {"max_returned_bytes": int(BUDGET), "max_results": int(ROWS)}}
        if evidence is not None:
            request["evidence_cursor"] = evidence
        return {"request": request}

    def complete_plan(self) -> list[dict]:
        first = walk_page(records=[self.record(1, self.RUN, self.TARGET, 20)], rows=(0, 1, 2), next_cursor=1,
                          evidence=("MORE", 0, 1, 2), observations=[walk_observation(1, {"kind": "RESUMABLE",
                              "limitations": ["ONE_HOP_INCOMPLETE"], "relation_limitations": []}, 1)])
        second = walk_page(records=[self.record(2, self.OUTER, self.RUN, 230)], rows=(1, 2, 2), next_cursor=None,
                           evidence=("MORE", 0, 1, 2))
        early = walk_page(records=[], rows=(2, 2, 2), next_cursor=None, evidence=("MORE", 0, 1, 2),
                          observations=[walk_observation(1, {"kind": "RESUMABLE",
                              "limitations": ["ONE_HOP_INCOMPLETE"], "relation_limitations": []}, 1)])
        final = walk_page(records=[], rows=(2, 2, 2), next_cursor=None, evidence=("FINAL", 1, 2, 2),
                          observations=[walk_observation(2, {"kind": "COMPLETE"}, 2)])
        return [self.call(first), self.call(second), self.call(early), self.call(final)]

    def test_one_walk_reads_every_record_page_and_every_evidence_page(self) -> None:
        result, calls = self.run_recipe(self.complete_plan(), "walk", "--ref", "exact:v5:T", "--relation", "callers",
                                        "--depth", "2")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"request": {
            "type": "RUN", "source": {"type": "SYMBOL_REFS", "symbol_refs": ["exact:v5:T"]},
            # Without a relation scope the walk searches the workspace, as one hop of `kast callers` does.
            "steps": [{"type": "WALK", "relation": "CALLERS", "maximum_depth": 2,
                       "expansion_scope": {"type": "WORKSPACE"}}], "retention": "RETAIN",
            "terminal_step": {"type": "EMIT", "output": {"type": "TRAVERSAL_RECORDS"}},
            "execution_budget": {"max_returned_bytes": int(BUDGET), "max_results": int(ROWS)}}},
            json.loads(calls[0]["request"]))
        self.assertEqual([self.read(1), self.read(2, 0), self.read(2, 1)],
                         [json.loads(call["request"]) for call in calls[1:]])
        answer = json.loads(result.stdout)
        self.assertEqual({"subject": "exact:v5:T", "relation": "CALLERS", "depth": 2, "through_supers": False},
                         answer["walk"])
        self.assertEqual(("COMPLETE", [], 2), (answer["completeness"]["state"], answer["completeness"]["gaps"],
                                               answer["completeness"]["total"]))
        self.assertIsNone(answer["unproven"])
        self.assertEqual(WALK_RESULT, answer["result"])
        self.assertEqual([(1, "exact:v5:run", "Steps.kt", 1, "exact:v5:T", 2),
                          (2, "exact:v5:outer", "Steps.kt", 19, "exact:v5:run", 21)],
                         [(r["depth"], r["ref"], r["file"], r["line"], r["edge"]["from"], r["edge"]["site"]["line"])
                          for r in answer["records"]])
        self.assertEqual(["CALLERS", "CALLERS"], [r["edge"]["meaning"] for r in answer["records"]])
        self.assertEqual([("COVERAGE", 1, "RESUMABLE"), ("COVERAGE", 2, "COMPLETE")],
                         [(e["type"], e["checkpoint"], e["coverage"]["kind"]) for e in answer["evidence"]])

    def test_the_text_reply_names_each_record_by_depth_and_states_the_bound(self) -> None:
        result, _ = self.run_recipe(self.complete_plan(), "walk", "--ref", "exact:v5:T", "--relation", "callers",
                                    "--depth", "2", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(
            "Walk callers of demo.target through depth 2: complete; 2 records.\n"
            "--depth 2 bounds this answer: it covers declarations within 2 hops and reads none beyond them.\n"
            "Proof model: COMPILER_RESOLVED_STATIC_V1\n"
            "Walk coverage of demo.target: COMPLETE, deepest hop 2.\n"
            "- depth 1, Steps.kt:1, demo.Steps.run(): calls demo.target at Steps.kt:2, LEXICAL (compiler evidence),"
            " ref exact:v5:run\n"
            "- depth 2, Steps.kt:19, demo.outer(): calls demo.Steps.run at Steps.kt:21, LEXICAL (compiler evidence),"
            " ref exact:v5:outer\n"
            f"Result: {WALK_RESULT}\n",
            result.stdout,
        )

    def partial_plan(self) -> list[dict]:
        # A walk that ends on a relation limitation: Kast rejects it under the complete-only policy and retains its
        # rows. The read of those rows keeps the cause, and each relation limitation is an omission (#1589).
        rejection = {"type": "REJECTED_DOCUMENT", "document": {
            "operation": "query.run", "status": "REJECTED", "next_action": "REPORT_FAILURE",
            "rejection": {"type": "COMPLETION_UNPROVEN", "detail": {
                "model": "COMPILER_RESOLVED_STATIC_V1", "cause": {"type": "OMITTED_EVIDENCE"},
                "original_coverage": {"type": "PARTIAL"}, "stop": "COMPLETED",
                "evidence": {"type": "RETAINED", "result": WALK_RESULT,
                             "preview": [self.record(1, self.RUN, self.TARGET, 20)],
                             "question": {"output": {"type": "TRAVERSAL_RECORDS"}},
                             "next_query": self.read(0)["request"] | {"execution_budget": None},
                             "instruction": "Retained output is available. Report these rows as an incomplete answer."},
            }}}}
        omission = {"subject": "exact:v5:T", "relation": "CALLERS", "evidence": {
            "provider": "INTELLIJ_REFERENCES_V2", "reason": "UNRESOLVED_TARGET",
            "measurement": {"type": "OBSERVED_ON_PAGE", "items": 1},
            "samples": {"type": "COMPLETE", "locations": [
                {"file": "src/Caller.kt", "range": {"start_inclusive": 40, "end_exclusive": 48}}]},
            "cause": {"type": "UNATTRIBUTED"}, "remediation": "CHECK_DIAGNOSTICS"}}
        partial = {"cause": "OMITTED_EVIDENCE", "limitations": ["TRAVERSAL_INCOMPLETE"], "omissions": 1}
        coverage = {"kind": "TERMINAL_INCOMPLETE", "limitations": ["ONE_HOP_INCOMPLETE"],
                    "relation_limitations": ["UNRESOLVED_TARGET"]}
        rows = walk_page(records=[self.record(1, self.RUN, self.TARGET, 20)], rows=(0, 1, 1), next_cursor=None,
                         evidence=("FINAL", 0, 2, 2), partial=partial)
        evidence = walk_page(records=[], rows=(1, 1, 1), next_cursor=None, evidence=("FINAL", 0, 2, 2),
                             observations=[walk_observation(1, coverage, 1)], omissions=[omission], partial=partial)
        return [self.call(rejection, 10), self.call(rows, 10), self.call(evidence, 10)]

    def test_a_rejected_walk_keeps_its_retained_records_its_cause_and_each_omission(self) -> None:
        result, calls = self.run_recipe(self.partial_plan(), "walk", "--ref", "exact:v5:T", "--relation", "callers",
                                        "--depth", "2")
        self.assertEqual(10, result.returncode, result.stderr)
        self.assertEqual([self.read(0), self.read(1, 0)], [json.loads(call["request"]) for call in calls[1:]])
        answer = json.loads(result.stdout)
        self.assertEqual(("PARTIAL", ["NOT_EXHAUSTIVE", "OMISSIONS", "PARTIAL_REPLY"], 1),
                         (answer["completeness"]["state"], answer["completeness"]["gaps"],
                          answer["completeness"]["omissions"]))
        self.assertEqual({"cause": "OMITTED_EVIDENCE", "limitations": ["TRAVERSAL_INCOMPLETE"]}, answer["unproven"])
        self.assertEqual(["exact:v5:run"], [r["ref"] for r in answer["records"]])
        omission, = [e for e in answer["evidence"] if e["type"] == "OMISSION"]
        self.assertEqual(("exact:v5:T", "CALLERS", "UNRESOLVED_TARGET", "CHECK_DIAGNOSTICS"),
                         (omission["subject"], omission["relation"], omission["reason"], omission["remediation"]))
        self.assertEqual({"type": "COMPLETE", "locations": [
            {"file": "src/Caller.kt", "range": {"start_inclusive": 40, "end_exclusive": 48}}]}, omission["samples"])
        result, _ = self.run_recipe(self.partial_plan(), "walk", "--ref", "exact:v5:T", "--relation", "callers",
                                    "--depth", "2", text=True)
        self.assertEqual(10, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        self.assertEqual("Walk callers of demo.target through depth 2: not complete: not exhaustive, 1 omission,"
                         " partial reply; 1 record.", lines[0])
        self.assertIn("Kast did not prove the walk complete: OMITTED_EVIDENCE (TRAVERSAL_INCOMPLETE)."
                      " Report these records as an incomplete answer.", lines)
        self.assertIn("Walk coverage of demo.target: TERMINAL_INCOMPLETE (ONE_HOP_INCOMPLETE; relation limitations"
                      " UNRESOLVED_TARGET), deepest hop 1.", lines)
        index = lines.index("Omission: callers of demo.target, UNRESOLVED_TARGET from INTELLIJ_REFERENCES_V2;"
                            " remediation CHECK_DIAGNOSTICS.")
        self.assertEqual("  - src/Caller.kt@40-48", lines[index + 1])

    def test_a_rejection_without_retained_records_passes_through(self) -> None:
        rejection = {"type": "REJECTED_DOCUMENT", "document": {
            "operation": "query.run", "status": "REJECTED", "next_action": "REPORT_FAILURE",
            "rejection": {"type": "INVALID_REQUEST", "detail": {"reason": "relation-unsupported-for-subject"}}}}
        result, calls = self.run_recipe([self.call(rejection, 2)], "walk", "--ref", "exact:v5:T", "--relation",
                                        "overrides", "--depth", "1")
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertEqual("INVALID_REQUEST", json.loads(result.stdout)["document"]["rejection"]["type"])
        self.assertEqual(1, len(calls))

    def test_each_relation_scope_and_dispatch_reaches_the_walk_step(self) -> None:
        (self.directory / "src/main").mkdir(parents=True)
        page = walk_page(records=[], rows=(0, 0, 0), next_cursor=None,
                         extent={"type": "THROUGH_DEPTH", "maximum_depth": 3})
        evidence = walk_page(records=[], rows=(0, 0, 0), next_cursor=None,
                             extent={"type": "THROUGH_DEPTH", "maximum_depth": 3})
        for relation in ("callers", "callees", "references", "overrides", "supers"):
            with self.subTest(relation=relation):
                result, calls = self.run_recipe([self.call(page), self.call(evidence)], "walk", "--ref", "exact:v5:T",
                                                "--relation", relation, "--depth", "3")
                self.assertEqual(0, result.returncode, result.stderr)
                step, = json.loads(calls[0]["request"])["request"]["steps"]
                self.assertEqual({"type": "WALK", "relation": relation.upper(), "maximum_depth": 3,
                                  "expansion_scope": {"type": "WORKSPACE"}}, step)
        result, calls = self.run_recipe([self.call(page), self.call(evidence)], "walk", "--ref", "exact:v5:T",
                                        "--depth", "3", "--relation-in", "src/main", "--relation-source-set", "main",
                                        "--relation-sources=production", "--relation-generated=exclude",
                                        "--through-supers", "--relation", "callers")
        self.assertEqual(0, result.returncode, result.stderr)
        step, = json.loads(calls[0]["request"])["request"]["steps"]
        self.assertEqual({"type": "WALK", "relation": "CALLERS", "maximum_depth": 3, "dispatch": "THROUGH_SUPERS",
                          "expansion_scope": {"type": "SOURCE_DOMAIN", "source_policy": "PRODUCTION_ONLY",
                                             "generated_sources": "EXCLUDE", "directory": "src/main",
                                             "source_sets": ["main"]}}, step)
        self.assertTrue(json.loads(result.stdout)["walk"]["through_supers"])

    def test_an_answer_that_does_not_confirm_the_depth_bound_is_refused(self) -> None:
        for extent in ({"type": "EXHAUSTIVE"}, {"type": "THROUGH_DEPTH", "maximum_depth": 3}):
            with self.subTest(extent=extent):
                page = walk_page(records=[], rows=(0, 0, 0), next_cursor=None, extent=extent)
                result, _ = self.run_recipe([self.call(page)], "walk", "--ref", "exact:v5:T", "--relation", "callers",
                                            "--depth", "2")
                self.assertEqual((64, {"type": "RECIPE_REJECTED", "failure": "WALK_BOUND_UNCONFIRMED"}),
                                 (result.returncode, json.loads(result.stdout)))

    def test_a_malformed_walk_is_refused_before_any_kast_call(self) -> None:
        cases = [
            (["--depth", "2"], "WALK_RELATION_INVALID"),
            (["--relation", "implementations", "--depth", "2"], "WALK_RELATION_INVALID"),
            (["--relation", "callers"], "WALK_DEPTH_INVALID"),
            (["--relation", "callers", "--depth", "0"], "WALK_DEPTH_INVALID"),
            (["--relation", "callers", "--depth", "1001"], "WALK_DEPTH_INVALID"),
            (["--relation", "callers", "--depth", "two"], "WALK_DEPTH_INVALID"),
            (["--relation", "callees", "--depth", "2", "--through-supers"], "WALK_DISPATCH_REQUIRES_CALLERS"),
            (["--relation", "callers", "--depth", "2", "--declared-effects"], "FLAG_UNKNOWN"),
            (["--relation", "callers", "--depth", "2", "--relation-in", 'a"b'], "VALUE_NOT_REPRESENTABLE"),
        ]
        for arguments, reason in cases:
            with self.subTest(arguments=arguments):
                result, _ = self.run_recipe([], "walk", "--ref", "exact:v5:T", *arguments)
                self.assertEqual((2, reason), (result.returncode, json.loads(result.stdout)["failure"]))

    def test_a_declaration_selected_by_name_and_file_is_walked(self) -> None:
        discovery = {"prefix": ["query", "--name", "target", "--in", "Steps.kt"],
                     "stdout": f'["null {RESULT}",{COMPLETENESS},["exact:v5:T@0@4"]]'}
        result, calls = self.run_recipe([discovery, *self.complete_plan()], "walk", "--name", "target", "--file",
                                        "Steps.kt", "--relation", "callers", "--depth", "2")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["exact:v5:T"], json.loads(calls[1]["request"])["request"]["source"]["symbol_refs"])


class UsageTest(KastRecipeCase):
    """--help answers with the command's own usage and status 0. A usage error prints it on stderr with status 2."""

    COMMANDS = {
        "find": "  kast find NAME",
        "callers": "  kast callers DECLARATION",
        "uses": "  kast uses DECLARATION",
        "callees": "  kast callees DECLARATION",
        "implementations": "  kast implementations DECLARATION",
        "walk": "  kast walk DECLARATION",
        "affected": "  kast affected --base REVISION",
        "impact": "  kast impact DECLARATION",
        "check": "  kast check PATH",
        "collect": "  kast recipe collect QUERY_FLAGS",
    }

    def test_help_prints_only_the_usage_of_each_command_on_stdout_with_status_0(self) -> None:
        for command, header in self.COMMANDS.items():
            for flag in ("--help", "-h"):
                for text in (True, False):
                    with self.subTest(command=command, flag=flag, text=text):
                        result, _ = self.run_recipe([], command, flag, text=text)
                        self.assertEqual((0, ""), (result.returncode, result.stderr))
                        self.assertIn(header, result.stdout)
                        others = [other for name, other in self.COMMANDS.items() if name != command]
                        self.assertFalse([other for other in others if other + " " in result.stdout + " "])

    def test_help_names_the_flag_groups_that_the_usage_uses(self) -> None:
        result, _ = self.run_recipe([], "callers", "--help", text=True)
        self.assertIn("RELATION_SCOPE_FLAGS are ", result.stdout)
        self.assertNotIn("QUERY_FLAGS are ", result.stdout)

    def test_help_without_a_command_prints_every_command(self) -> None:
        result, _ = self.run_recipe([], "--help", text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        for header in self.COMMANDS.values():
            self.assertIn(header, result.stdout)

    def test_a_command_without_its_arguments_names_what_it_needs(self) -> None:
        cases = {"find": ("ARGUMENT_MISSING", "NAME"), "affected": ("ARGUMENT_MISSING", "--base REVISION"),
                 "check": ("ARGUMENT_MISSING", "PATH"), "collect": ("ARGUMENT_MISSING", "QUERY_FLAGS"),
                 **{command: ("SELECTOR_INVALID", None)
                    for command in ("callers", "callees", "implementations", "walk", "impact", "uses")}}
        for command, (failure, argument) in cases.items():
            with self.subTest(command=command):
                result, _ = self.run_recipe([], command)
                refusal = json.loads(result.stdout)
                self.assertEqual((2, "", failure, command, argument), (
                    result.returncode, result.stderr, refusal["failure"], refusal["command"], refusal.get("argument")))

    def test_a_command_line_without_a_command_prints_every_command_on_stderr_with_status_2(self) -> None:
        result, _ = self.run_recipe([], text=True)
        self.assertEqual((2, ""), (result.returncode, result.stdout))
        for header in self.COMMANDS.values():
            self.assertIn(header, result.stderr)

    def test_an_unknown_command_names_itself_and_the_commands_with_status_2(self) -> None:
        for text in (True, False):
            for arguments in (["unknown"], ["unknown", "--help"], ["unknown", "-h"]):
                with self.subTest(arguments=arguments, text=text):
                    result, _ = self.run_recipe([], *arguments, text=text)
                    self.assertEqual((2, ""), (result.returncode, result.stdout))
                    self.assertEqual('kast: "unknown" is not an agent command. Use one of: find callers uses callees '
                                     "implementations walk affected impact check collect. Run kast recipe --help for "
                                     "the usage of each command.\n", result.stderr)


class FlagRulesTest(KastRecipeCase):
    """Each agent command reads the same flag in the same way, from one table."""

    SELECTING = {"callers": [], "callees": [], "implementations": [], "uses": [], "impact": [],
                 "walk": ["--relation", "callers", "--depth", "1"]}
    ACCEPTING = {"find": ["value"], "callers": ["--ref", "exact:v5:A"], "uses": ["--ref", "exact:v5:A"],
                 "affected": ["--base", "main"], "impact": ["--ref", "exact:v5:A"]}

    def first_call(self, *arguments: str, directory: Path | None = None) -> list[str]:
        """The first Kast call of a command, which the scripted Kast then ends with its own status."""
        result, calls = self.run_recipe([{"prefix": [], "stdout": '{"type":"other"}', "status": 7}], *arguments,
                                        directory=directory)
        self.assertEqual(7, result.returncode, result.stderr)
        return calls[0]["argv"]

    def test_each_value_flag_takes_a_space_and_an_equals_sign(self) -> None:
        (self.directory / "src").mkdir()
        for command, needed in self.ACCEPTING.items():
            if command == "find":
                continue  # Its completeness flag reaches only the use lists, which a later case covers.
            for flag, value in (("--accepted-completeness", "partial"), ("--relation-sources", "test"),
                                ("--relation-generated", "exclude"), ("--relation-in", "src"),
                                ("--relation-source-set", "main")):
                with self.subTest(command=command, flag=flag):
                    spaced = self.first_call(command, *needed, flag, value)
                    self.assertEqual(spaced, self.first_call(command, *needed, f"{flag}={value}"))
                    self.assertIn(f"{flag} {value}", " ".join(spaced).replace("=", " "))

    def test_find_passes_a_spaced_accepted_completeness_to_each_use_list(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        for spelling in (["--accepted-completeness", "partial"], ["--accepted-completeness=partial"]):
            with self.subTest(spelling=spelling):
                plan = [{"prefix": ["query", "--name", "value"],
                         "stdout": f'["null {RESULT}",{COMPLETENESS},["exact:v5:A|demo.value|a.kt|0|15|4|FUNCTION"]]'},
                        {"prefix": ["--internal-entrypoint=query", "report", "sites"], "stdout": '{"type":"other"}',
                         "status": 7}]
                _, calls = self.run_recipe(plan, "find", "value", *spelling)
                self.assertIn("--accepted-completeness=partial", calls[1]["argv"])

    def test_each_command_refuses_an_unknown_flag_by_name_and_lists_the_accepted_flags(self) -> None:
        for command, needed in {**{name: ["--ref", "exact:v5:A"] for name in self.SELECTING}, "find": ["value"],
                                "affected": ["--base", "main"], "check": ["."]}.items():
            for spelling in ("--bogus", "--bogus=1", "-x"):
                with self.subTest(command=command, spelling=spelling):
                    result, _ = self.run_recipe([], command, *needed, spelling)
                    refusal = json.loads(result.stdout)
                    self.assertEqual((2, "FLAG_UNKNOWN", command, spelling.split("=")[0]), (
                        result.returncode, refusal["failure"], refusal["command"], refusal["flag"]))
                    help_text, _ = self.run_recipe([], command, "--help", text=True)
                    for flag in refusal["accepted"]:
                        self.assertIn(flag, help_text.stdout)

    def test_a_flag_without_its_value_a_switch_with_one_and_a_repeated_flag_are_refused_by_name(self) -> None:
        cases = ((["uses", "--ref"], "FLAG_VALUE_MISSING", "--ref"),
                 (["uses", "--name", "--file", "a.kt"], "FLAG_VALUE_MISSING", "--name"),
                 (["uses", "--ref", "exact:v5:A", "--relation-in="], "FLAG_VALUE_MISSING", "--relation-in"),
                 (["implementations", "--ref", "exact:v5:A", "--supers=yes"], "FLAG_VALUE_UNEXPECTED", "--supers"),
                 (["callers", "--ref", "exact:v5:A", "--ref=exact:v5:B"], "FLAG_REPEATED", "--ref"),
                 (["find", "value", "--kind", "class", "--kind", "function"], "FLAG_REPEATED", "--kind"),
                 (["callers", "--ref", "exact:v5:A", "--jq", "."], "FLAG_OWNED_BY_RECIPE", "--jq"))
        for arguments, failure, flag in cases:
            with self.subTest(arguments=arguments):
                result, _ = self.run_recipe([], *arguments)
                refusal = json.loads(result.stdout)
                self.assertEqual((2, failure, arguments[0], flag), (
                    result.returncode, refusal["failure"], refusal["command"], refusal["flag"]))

    def test_an_unexpected_positional_argument_is_refused(self) -> None:
        for arguments in (["callers", "submit"], ["check", "a", "b"], ["affected", "main"]):
            with self.subTest(arguments=arguments):
                result, _ = self.run_recipe([], *arguments)
                refusal = json.loads(result.stdout)
                self.assertEqual((2, "ARGUMENT_UNEXPECTED", arguments[-1]),
                                 (result.returncode, refusal["failure"], refusal["argument"]))

    def test_names_and_flags_come_in_any_order(self) -> None:
        self.assertEqual(self.first_call("find", "value", "--kind", "class"),
                         self.first_call("find", "--kind=class", "value"))
        self.assertEqual(self.first_call("callers", "--ref", "exact:v5:A", "--relation-sources=test"),
                         self.first_call("callers", "--relation-sources=test", "--ref", "exact:v5:A"))
        self.assertEqual(self.first_call("check", "src", "--max-diagnostics", "3"),
                         self.first_call("check", "--max-diagnostics=3", "src"))

    def test_every_declaration_command_takes_each_selection_and_refuses_any_other(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        for command, needed in self.SELECTING.items():
            for selection, query in ((["--name", "value", "--file", "a.kt"], ["--name", "value", "--in", "a.kt"]),
                                     (["--file=a.kt", "--name=value", "--line=1"], ["--name", "value", "--in", "a.kt"]),
                                     (["--offset", "4", "--file", "a.kt"], ["--file", "a.kt", "--offset", "4"])):
                with self.subTest(command=command, selection=selection):
                    self.assertEqual(["query", *query], self.first_call(command, *needed, *selection)[:5])
            for selection in ([], ["--name", "value"], ["--file", "a.kt"], ["--ref", "exact:v5:A", "--name", "value"],
                              ["--file", "a.kt", "--line", "1"],
                              ["--file", "a.kt", "--name", "value", "--offset", "4"]):
                with self.subTest(command=command, selection=selection):
                    result, _ = self.run_recipe([], command, *needed, *selection)
                    self.assertEqual((2, "SELECTOR_INVALID"),
                                     (result.returncode, json.loads(result.stdout)["failure"]))
            for position in (["--name", "value", "--line", "0"], ["--name", "value", "--line", "x"], ["--offset=-1"]):
                with self.subTest(command=command, position=position):
                    result, _ = self.run_recipe([], command, *needed, "--file", "a.kt", *position)
                    self.assertEqual((2, "POSITION_INVALID"),
                                     (result.returncode, json.loads(result.stdout)["failure"]))

    def test_impact_traces_a_declaration_selected_by_name_and_file(self) -> None:
        (self.directory / "a.kt").write_text("fun value() = 1\n")
        plan = [{"prefix": ["query", "--name", "value", "--in", "a.kt"],
                 "stdout": f'["null {RESULT}",{COMPLETENESS},["exact:v5:A@0@4"]]'},
                {"prefix": ["--internal-entrypoint=query", "report", "impact", "--ref", "exact:v5:A", "--seed", "2"],
                 "stdout": impact_report("traced")}]
        result, _ = self.run_recipe(plan, "impact", "--seed", "2", "--name", "value", "--file", "a.kt")
        self.assertEqual(0, result.returncode, result.stderr)

    def test_a_path_starts_at_the_workspace_root_in_every_command(self) -> None:
        (self.directory / "settings.gradle.kts").write_text("")
        below = self.directory / "core/src"
        below.mkdir(parents=True)
        (below / "a.kt").write_text("fun value() = 1\n")
        request = self.directory / "core/query.json"
        request.write_text("{}")
        cases = [[command, *needed, "--name", "value", "--file", "./core/src/a.kt"]
                 for command, needed in self.SELECTING.items()]
        cases += [["callers", "--ref", "exact:v5:A", "--relation-in", "core/src/"],
                  ["affected", "--base", "main", "--relation-in", "core"], ["check", "core/src"]]
        for arguments in cases:
            with self.subTest(arguments=arguments):
                self.assertEqual(self.first_call(*arguments), self.first_call(*arguments, directory=below))
                self.assertNotIn("./core/src/a.kt", self.first_call(*arguments))
        # A request file is no workspace path: a shell completes it from the current directory.
        self.assertIn(str(request), self.first_call("collect", "--request", "query.json", directory=request.parent))

    def test_a_path_that_names_nothing_in_the_workspace_is_refused_in_every_command(self) -> None:
        (self.directory / "settings.gradle.kts").write_text("")
        for command, needed in self.SELECTING.items():
            for path, failure in (("absent.kt", "SCOPE_PATH_ABSENT"), ("/etc/hosts", "SCOPE_PATH_NOT_RELATIVE"),
                                  ("../a.kt", "SCOPE_PATH_NOT_RELATIVE")):
                with self.subTest(command=command, path=path):
                    result, _ = self.run_recipe([], command, *needed, "--name", "value", "--file", path)
                    refusal = json.loads(result.stdout)
                    self.assertEqual((2, failure, "--file", path), (
                        result.returncode, refusal["failure"], refusal["flag"], refusal["path"]))

    def test_the_text_of_a_flag_refusal_names_the_flag_and_what_the_command_accepts(self) -> None:
        result, _ = self.run_recipe([], "callees", "--ref", "exact:v5:A", "--bogus", text=True)
        self.assertEqual((2, "Refused: FLAG_UNKNOWN, kast callees --bogus.\n"
                             "kast callees accepts --ref, --name, --file, --line, --offset, --relation-in, "
                             "--relation-source-set, --relation-sources, --relation-generated.\n"
                             "Pass only accepted flags. Run the command with --help to read what each one does.\n"),
                         (result.returncode, result.stdout))
        result, _ = self.run_recipe([], "find", "value", "--in", "absent", text=True)
        self.assertEqual("Refused: SCOPE_PATH_ABSENT, --in absent.", result.stdout.splitlines()[0])


class RetiredSpellingTest(KastRecipeCase):
    """Each spelling that #1778 retired is a usage error before any Kast call; no alias keeps it."""

    def test_each_retired_flag_is_refused_before_kast_runs(self) -> None:
        cases = (
            (("find", "value", "--max-sites", "1"), "FLAG_UNKNOWN"),
            (("find", "value", "--relation-production-only"), "FLAG_UNKNOWN"),
            (("uses", "--ref", "exact:v5:A", "--relation-production-only"), "FLAG_UNKNOWN"),
            (("uses", "--ref", "exact:v5:A", "--relation-exclude-generated"), "FLAG_UNKNOWN"),
            (("callers", "--ref", "exact:v5:A", "--relation-production-only"), "FLAG_UNKNOWN"),
            (("callees", "--ref", "exact:v5:A", "--relation-exclude-generated"), "FLAG_UNKNOWN"),
            (("implementations", "--ref", "exact:v5:A", "--up"), "FLAG_UNKNOWN"),
            (("affected", "--base", "main", "--relation-production-only"), "FLAG_UNKNOWN"),
            (("walk", "--ref", "exact:v5:T", "--relation", "callers", "--depth", "1", "--relation-production-only"),
             "FLAG_UNKNOWN"),
            (("walk", "--ref", "exact:v5:T", "--relation", "callers", "--depth", "1", "--relation-exclude-generated"),
             "FLAG_UNKNOWN"),
        )
        for arguments, reason in cases:
            with self.subTest(arguments=arguments):
                result, calls = self.run_recipe([], *arguments)
                self.assertEqual((2, reason, []), (result.returncode, json.loads(result.stdout)["failure"], calls))

    def test_impact_rejects_the_retired_relation_flags_as_usage_errors(self) -> None:
        for flag in ("--relation-production-only", "--relation-exclude-generated"):
            with self.subTest(flag=flag):
                result, calls = self.run_recipe([], "impact", "--ref", "exact:v5:A", flag)
                self.assertEqual((2, "FLAG_UNKNOWN", []),
                                 (result.returncode, json.loads(result.stdout)["failure"], calls))

    def test_a_walk_scope_value_outside_its_axis_is_a_usage_error(self) -> None:
        for flag, reason in (("--relation-sources=production-only", "SOURCES_INVALID"),
                             ("--relation-generated=excluded", "GENERATED_INVALID")):
            with self.subTest(flag=flag):
                result, calls = self.run_recipe([], "walk", "--ref", "exact:v5:T", "--relation", "callers",
                                                "--depth", "1", flag)
                self.assertEqual((2, reason, []),
                                 (result.returncode, json.loads(result.stdout)["failure"], calls))


class AgentSchemaTest(unittest.TestCase):
    """The published schema names every agent command, and the shapes that 1.0 removed do not meet it."""

    def test_every_agent_verb_has_an_output_definition(self) -> None:
        source = (ROOT / "control-go/internal/frontend/run.go").read_text()
        verbs = re.search(r"var recipeVerbs = \[\]string\{([^}]*)\}", source)
        self.assertIsNotNone(verbs)
        assert verbs is not None
        for verb in re.findall(r'"([a-z]+)"', verbs.group(1)):
            with self.subTest(verb=verb):
                self.assertIn(f"{verb}Output", AGENT_SCHEMA["$defs"])
                self.assertEqual(verb, AGENT_OUTPUTS[verb])

    def test_a_complete_boolean_a_reply_type_or_an_unnamed_gap_does_not_meet_the_schema(self) -> None:
        complete = {"state": "COMPLETE", "gaps": []}
        find = {"name": "a", "locals": "EXCLUDE", "declarations": [], "text_only_total": 0, "text_only": {}}
        callers = {"callers": [], "result": "r", "proof_model": {}, "callable_reference_sites": []}
        for command, document in (
                ("find", {**find, "complete": True}),
                ("find", {**find, "completeness": complete, "complete": True}),
                ("find", {**find, "completeness": complete,
                          "declarations": [{"declaration": "a", "at": "a.kt:1", "complete": True}]}),
                ("find", {**find, "completeness": {"state": "PARTIAL", "gaps": []}}),
                ("callers", {"type": "COMPLETE", **callers}),
                ("callers", {"type": "incomplete", "gap": {"type": "PARTIAL"}, **callers}),
                ("impact", {"type": "COMPLETE", "status": "COMPLETE", "paths": 0, "result": "r",
                            "seed_listing": {"type": "COMPLETE"}, "value_paths": [], "value_paths_left": 0}),
                ("affected", {"type": "affected", "base": "main", "complete": True, "incomplete": [],
                              "changed": [], "removed": []}),
                ("check", {"type": "COMPLETE", "document": {"diagnostics": []}, "completeness": complete})):
            with self.subTest(command=command, document=document):
                self.assertTrue(list(agent_output_validator(command).iter_errors(document)))
        self.assertEqual([], list(agent_output_validator("find").iter_errors({**find, "completeness": complete})))


if __name__ == "__main__":
    unittest.main()
