"""Mechanical test pickers do not get the failing test list."""

import json
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import agent_navigation as study
import agent_retrieval as retrieval
from agent_selection import SOURCE


class RetrievalTest(unittest.TestCase):
    def test_text_uses_the_screen_and_includes_helpers(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            for name, body in {"Direct.kt": "x.hit(y)", "Helper.kt": "fun hit(y: T) = 0",
                               "Other.kt": "hit (y); shoehit(y)"}.items():
                path = root / SOURCE / "test/kotlin" / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(body)
            self.assertEqual(retrieval.text_files(root, "hit"), {"Direct.kt", "Helper.kt"})

    def test_direct_filters_to_test_files_without_dropping_helpers_or_recounting_sites(self):
        result = {"completeness": {"state": "COMPLETE", "gaps": [], "failures": 0, "omissions": 0},
                  "uses": [{"file": str(SOURCE / tree / "kotlin" / name), "line": i + 1}
                           for i, (tree, name) in enumerate([("main", "Use.kt"), ("test", "One.kt"),
                                                           ("test", "One.kt"), ("test", "Helper.kt")])]}
        self.assertEqual(retrieval.direct(0, json.dumps(result)), frozenset({"One.kt", "Helper.kt"}))
        result["uses"] = []
        self.assertEqual(retrieval.direct(0, json.dumps(result)), frozenset())
        result["completeness"]["state"] = "PARTIAL"
        self.assertIs(retrieval.direct(0, json.dumps(result)), study.Unanswered.UNKNOWN)

    def test_unavailable_or_malformed_proof_does_not_become_a_negative(self):
        complete = {"state": "COMPLETE", "gaps": [], "failures": 0, "omissions": 0}
        for code, doc in [(124, ""), (10, '{"type":"REJECTED_DOCUMENT"}'), (0, "{}"),
                          (0, json.dumps({"completeness": complete, "uses": [{"file": "A.kt"}]})),
                          (0, json.dumps({"completeness": complete, "uses": None}))]:
            with self.subTest(code=code, doc=doc):
                self.assertIs(retrieval.direct(code, doc), study.Unanswered.UNKNOWN)

    def test_widening_reuses_first_response_and_requires_the_same_build(self):
        from subprocess import CompletedProcess
        from unittest.mock import patch
        import agent_selection as selection
        with TemporaryDirectory() as tmp:
            checkout = Path(tmp) / "kast-target"
            folder = Path(tmp) / "observed"
            packets = study.plan(selection.TARGETS)[:2]
            response = CompletedProcess([], 0, b'{"uses":[],"completeness":'
                                        b'{"state":"COMPLETE","gaps":[],"omissions":0,"failures":0}}', None)
            version = f"{selection.REVISION} 0.0.5696"
            with patch.object(retrieval, "build", return_value=version) as product, \
                    patch.object(retrieval, "run_inspection", return_value=response) as run, \
                    patch("sys.stderr"):
                retrieval.capture(checkout, folder, checkout, packets[:1])
                self.assertEqual(run.call_count, 1)
                self.assertIn("--relation-in", run.call_args.args[0].argv)
                retrieval.capture(checkout, folder, checkout, packets)
                self.assertEqual(run.call_count, 2)
                records = retrieval.replay(checkout, folder, packets)
                self.assertEqual(len(records.splitlines()), 2)
                self.assertTrue(all(line.endswith("\t0\t-\t-") for line in records.splitlines()))
                product.return_value = f"{selection.REVISION} 0.0.5697"
                with self.assertRaises(ValueError):
                    retrieval.capture(checkout, folder, checkout, packets)
                self.assertEqual(run.call_count, 2)
