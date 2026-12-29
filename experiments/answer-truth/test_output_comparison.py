"""Keep evidence of partial results, sites and rule outcomes separate."""

import csv
import json
import unittest
from dataclasses import asdict
from pathlib import Path
from tempfile import TemporaryDirectory

from closure_fixture import Reply
from output_cases import CASES, SHAPES, Edit
from output_comparison import (
    TREES, Baseline, Outcome, compare, edited, grade, project_rows, read, rule_file, search,
)
from output_oracle import TARGETS, verify_calls
from output_workspaces import PROJECTS


class OutputTest(unittest.TestCase):
    def case(self, name):
        return next(case for case in CASES if case.id == name)

    def test_occurrences_and_lines_answer_different_questions(self):
        sites = ("Grid.kt:3", "Grid.kt:7", "Grid.kt:7")
        self.assertEqual(compare(sites, {"Grid.kt:3", "Other.kt:4"}), (2, 1, 1))
        case = self.case("grid-get")
        self.assertEqual(len(case.expected), 3)
        self.assertEqual(grade(case, Outcome("COMPLETE", case.expected[:-1])), "WRONG_COMPLETE")
        self.assertEqual(grade(case, Outcome("COMPLETE", case.expected[::-1])), "MATCH")
        self.assertEqual(grade(case, Outcome("PARTIAL", case.expected)), "NOT_COMPLETE")

    def test_exit_ten_is_not_a_proof_of_absence(self):
        case = self.case("forbid-stored")
        self.assertEqual(grade(case, Outcome("PROVEN_ABSENT", ())), "WRONG_COMPLETE")
        self.assertEqual(grade(case, Outcome("NOT_PROVEN", ())), "WRONG_ROWS")
        self.assertEqual(grade(case, Outcome("NOT_PROVEN", case.expected)), "MATCH")

    def test_omitted_lists_wrong_exit_and_gaps_fail_closed(self):
        case = self.case("grid-get")
        for exit_code, state, gaps, fields in [
            (0, "COMPLETE", [], {}),
            (0, "COMPLETE", ["PARTIAL_REPLY"], {"uses": [], "callable_reference_sites": []}),
            (0, "UNKNOWN", [], {"uses": [], "callable_reference_sites": []}),
            (10, "COMPLETE", [], {"uses": [], "callable_reference_sites": []}),
        ]:
            reply = Reply(exit_code, {"completeness": {"state": state, "gaps": gaps}, **fields})
            with self.subTest(reply=reply), self.assertRaises(ValueError):
                read(case, reply)

    def test_changed_frontier_or_reordered_flow_is_wrong(self):
        case = self.case("customer")
        path, = case.expected
        for wrong in (path.replace("EXTERNAL_CALL", "NESTED_EXECUTION"),
                      path.replace("FIELD_READ", "ARGUMENT")):
            self.assertEqual(grade(case, Outcome("PARTIAL", (wrong,))), "WRONG_ROWS")
        self.assertEqual(grade(case, Outcome("COMPLETE", case.expected)), "WRONG_COMPLETE")

    def test_temp_edit_restores_exact_bytes_on_failure(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "A.kt"
            path.write_bytes(b"one\r\ntwo\r\n")
            with self.assertRaisesRegex(RuntimeError, "probe"):
                with edited(root, Edit("A.kt", 2, "two", "changed")):
                    self.assertEqual(path.read_bytes(), b"one\r\nchanged\r\n")
                    raise RuntimeError("probe")
            with self.assertRaises(ValueError), edited(root, Edit("A.kt", 1, "two", "wrong")):
                self.fail("drifted edit was applied")
            self.assertEqual(path.read_bytes(), b"one\r\ntwo\r\n")

    def test_uses_must_have_compiler_coverage_even_for_empty(self):
        empty = {"completeness": {"state": "COMPLETE", "gaps": []}, "uses": [], "callable_reference_sites": []}
        with self.assertRaises(ValueError):
            read(self.case("unused"), Reply(0, empty))

    def test_partial_flow_page_is_not_the_last_page(self):
        unfinished = {"completeness": {"state": "PARTIAL", "gaps": ["PARTIAL_REPLY", "NOT_EXHAUSTIVE"]},
                      "seed_listing": {"completeness": {"state": "COMPLETE", "gaps": []}},
                      "value_paths": [], "frontiers": [], "value_paths_left": 1}
        with self.assertRaises(ValueError):
            read(self.case("blocks"), Reply(10, unfinished))

    def test_walk_rejects_a_replayed_site_and_an_unconnected_parent(self):
        case = self.case("grid-walk")
        request = {"relation": "CALLERS", "subject": "root", "depth": 3, "through_supers": False}
        edge = {"meaning": "CALLERS", "from": "root", "site": {"file": "Grid.kt", "line": 61, "start": 2087}}
        record = {"depth": 1, "ref": "caller", "file": "Grid.kt", "line": 47, "edge": edge}
        for records in ([record, record], [dict(record, depth=2)]):
            with self.assertRaisesRegex(ValueError, "DISCONNECTED_OR_REPLAYED"):
                project_rows(case, {"walk": request, "records": records})

    def test_partial_rule_cannot_turn_into_absence_or_lose_a_violation(self):
        case = self.case("forbid-order")
        report = {
            "rule": case.id, "constraint": asdict(rule_file(case.id, case.rule).constraint),
            "completeness": {"state": "PARTIAL", "gaps": ["PARTIAL_REPLY"]},
            "function_values": [], "unclassified": [], "violations": [{"file": SHAPES, "line": 28}],
        }
        violation = read(case, Reply(12, dict(report, result="VIOLATED")))
        self.assertEqual(violation, Outcome("PARTIAL_VIOLATED", (f"{SHAPES}:28",), ("PARTIAL_REPLY",)))
        self.assertEqual(grade(case, violation), "NOT_COMPLETE")
        report["violations"] = []
        self.assertEqual(read(case, Reply(10, dict(report, result="NOT_PROVEN"))).state, "PARTIAL_NOT_PROVEN")
        with self.assertRaisesRegex(ValueError, "UNPROVEN_ABSENCE"):
            read(case, Reply(0, dict(report, result="PROVEN_ABSENT")))

    def test_operator_baseline_adds_brackets_only_for_indexing(self):
        case = self.case("read-carry")
        lines = ["fun forget() {}", "val x = a[i]", "b.get(2)", "// get(3)", "val ref = B::get"]
        self.assertEqual(search(case, {"A.kt": lines}), {"A.kt:3", "A.kt:5"})
        self.assertEqual(search(case, {"A.kt": lines}, True), {"A.kt:2", "A.kt:3", "A.kt:5"})
        self.assertEqual(search(self.case("unused"), {"A.kt": lines}, True), set())

    def test_rule_shape_and_frozen_entry(self):
        rule = self.case("accepted")
        self.assertEqual(asdict(rule_file(rule.id, rule.rule)), {
            "type": "RULE_FILE", "format": 1, "id": "accepted",
            "constraint": {
                "type": "NO_DIRECT_CALLS",
                "target": {"declaration_key": "v1:function:legacy.refund:(legacy.Order)"},
                "scope": {"directory": "app", "source_policy": "PRODUCTION_ONLY", "generated_sources": "INCLUDE"},
            },
        })
        self.assertEqual(json.loads(json.dumps(asdict(Baseline(rule.id, rule.rule.key)))), {
            "type": "RULE_BASELINE", "format": 1, "rule": "accepted",
            "target": "v1:function:legacy.refund:(legacy.Order)",
            "entries": [{"declaration_key": "v1:function:app.refundOrder:()", "calls": 1}],
        })

    def test_project_and_oracle_coverage(self):
        self.assertEqual(len(set(c.id for c in CASES)), len(CASES))
        self.assertEqual(set(TREES), set(PROJECTS))
        self.assertEqual({c.project for c in CASES}, set(PROJECTS))
        self.assertEqual({c.id for c in CASES if c.project != "jvm" and c.command[0] in ("rule", "uses")},
                         set(TARGETS))
        with TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, "NO_COMPILED_METHODS"):
            verify_calls("json", Path(directory))

    def test_complete_declaration_in_partial_diff_keeps_both_facts(self):
        case = self.case("access")
        file = case.edit.file
        answer = {
            "completeness": {"state": "PARTIAL", "gaps": ["NOT_EXHAUSTIVE"],
                             "reasons": [f"REMOVED_CENSUS_UNVERIFIED:{file}"]},
            "base": "HEAD", "removed": [], "unmapped_lines": 0,
            "changed": [{
                "name": "createParameterizedFromMethod", "file": file, "first": 154, "last": 174,
                "production": [f"{file}:130", f"{file}:145"], "tests": [], "uses_in_diff": 0,
                "completeness": {"state": "COMPLETE", "gaps": []},
                "summary": {"failures": 0, "omissions": 0, "excluded_callback_calls": 0,
                            "proof_model": {"id": "COMPILER_RESOLVED_STATIC_V1"}},
            }],
        }
        result = read(case, Reply(10, answer))
        self.assertEqual(result.rows, case.expected)
        self.assertEqual(result.notes, ("changed=COMPLETE", "NOT_EXHAUSTIVE", f"REMOVED_CENSUS_UNVERIFIED:{file}"))
        self.assertEqual(grade(case, result), "NOT_COMPLETE")

    def test_kept_comparison_has_one_build_and_reproducible_verdicts(self):
        path = Path(__file__).with_name("output-comparison.tsv")
        with path.open(encoding="utf-8", newline="") as stream:
            rows = list(csv.DictReader(stream, delimiter="\t"))
        self.assertCountEqual([r["case"] for r in rows], [c.id for c in CASES])
        self.assertEqual(len({(r["main"], r["kast"]) for r in rows}), 1)
        for row in rows:
            case = self.case(row["case"])
            with self.subTest(case=case.id):
                self.assertEqual((row["project"], row["tree"], row["verb"]),
                                 (case.project, TREES[case.project], case.command[0]))
                sites = tuple(row["evidence"].split(" | ")) if row["evidence"] else ()
                self.assertEqual(grade(case, Outcome(row["state"], sites)), row["verdict"])
                if row["state"] == "PARTIAL":
                    self.assertIn("NOT_EXHAUSTIVE", row["qualifications"])
                if row["verb"] == "uses":
                    lines, _, _ = compare(case.expected, set())
                    self.assertEqual(int(row["expected_lines"]), lines)
                    self.assertLessEqual(int(row["with_brackets_missed"]), int(row["name_missed"]))
                    self.assertGreaterEqual(int(row["with_brackets_extra"]), int(row["name_extra"]))
