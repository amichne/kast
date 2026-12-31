"""Each wrong or incomplete answer is refused, and the packed Gradle home keeps no private path."""

from __future__ import annotations

import contextlib
import io
import json
import tempfile
import unittest
import unittest.mock
from pathlib import Path

import mac_baseline
from answers import CompleteAnswer, Edit, Place, Refusal, Refused, ShapeError, judge, load_subject

KNOWN = Place("b/B.kt", 4)


def document(uses: list[tuple[str, int]], state: str = "COMPLETE", total: int | None = None, omissions: int = 0) -> str:
    return json.dumps({
        "completeness": {"state": state, "gaps": [], "failures": 0, "omissions": omissions,
                         "total": len(uses) + 1 if total is None else total},
        "uses": [{"file": file, "line": line, "context": "TYPE"} for file, line in uses],
        "import_lines": 1, "documentation_links": 0, "callable_references": 0, "labels": 0,
    })


class Judgement(unittest.TestCase):
    def refusal(self, raw: str) -> Refusal:
        answer = judge(raw, KNOWN)
        assert isinstance(answer, Refused)
        return answer.refusal

    def test_refuses_an_answer_that_is_not_complete(self) -> None:
        rows = [("a/A.kt", 1), ("b/B.kt", 4)]
        self.assertEqual(self.refusal(document(rows, state="PARTIAL")), Refusal.PARTIAL)
        self.assertEqual(self.refusal(document(rows, omissions=1)), Refusal.PARTIAL)
        self.assertEqual(self.refusal(document(rows, total=9)), Refusal.TOTAL_MISMATCH)
        self.assertEqual(self.refusal(document(rows[:1])), Refusal.KNOWN_USE_MISSING)
        self.assertEqual(self.refusal(""), Refusal.UNREADABLE)

    def test_equal_counts_with_another_place_differ(self) -> None:
        first = judge(document([("b/B.kt", 4), ("a/A.kt", 1)]), KNOWN)
        same = judge(document([("a/A.kt", 1), ("b/B.kt", 4)]), KNOWN)
        moved = judge(document([("a/A.kt", 1), ("b/B.kt", 9)]), Place("b/B.kt", 9))
        assert isinstance(first, CompleteAnswer) and isinstance(same, CompleteAnswer) and isinstance(moved, CompleteAnswer)
        self.assertEqual(first.digest, same.digest)
        self.assertNotEqual(first.digest, moved.digest)
        self.assertEqual(first.difference(moved), ([KNOWN], [Place("b/B.kt", 9)]))

    def test_a_repeated_use_that_disappears_is_a_difference(self) -> None:
        twice = judge(document([("b/B.kt", 4), ("b/B.kt", 4)]), KNOWN)
        once = judge(document([("b/B.kt", 4)]), KNOWN)
        assert isinstance(twice, CompleteAnswer) and isinstance(once, CompleteAnswer)
        self.assertEqual(twice.difference(once), ([KNOWN], []))


class Subjects(unittest.TestCase):
    def test_each_subject_pins_a_commit_and_its_baseline(self) -> None:
        for path in (mac_baseline.HERE / "subjects").glob("*.json"):
            with self.subTest(path.name):
                self.assertRegex(load_subject(path).revision, r"\A[0-9a-f]{40}\Z")
                self.assertRegex(load_subject(path).baseline, r"\Aghcr\.io/[a-z0-9/._-]+@sha256:[0-9a-f]{64}\Z")

    def test_an_edit_that_moves_later_lines_is_refused(self) -> None:
        self.assertEqual(Edit("a\n", "b\n", "c\n").apply("a\n"), "b\nc\n")
        for edit in (Edit("a\n", "b\nb\n", ""), Edit("z", "y", "")):
            with self.assertRaises(ShapeError):
                _ = edit.apply("a\n")


class Setting(unittest.TestCase):
    def test_a_product_directory_replaces_the_preview_catalog(self) -> None:
        """The catalog drops a build after some days or hours, and its files stay in the release."""
        required = {f"MAC_BASELINE_{name}": "/x" for name in ("HOME", "CHECKOUT", "EVIDENCE", "BUILD")}
        for more, selector in (
            ({}, ("--commit", "/x")),
            ({"MAC_BASELINE_PRODUCT": ""}, ("--commit", "/x")),
            ({"MAC_BASELINE_PRODUCT": "/product"}, ("--local-artifact", "/product")),
        ):
            with self.subTest(more=more), unittest.mock.patch.dict("os.environ", {**required, **more}, clear=True):
                self.assertEqual(mac_baseline.Settings.read().selector, selector)


class Queue(unittest.TestCase):
    def test_only_a_library_that_lies_in_the_checkout_counts_apart(self) -> None:
        """A baseline must supply each other library, so a repeated index of one is a defect."""
        checkout = Path("/work/checkout")
        cases = (
            (["jar:///work/checkout/.kotlin/a.klib!/"], "checkoutLibrary"),
            (["<project root>/.kotlin/a"], "checkoutLibrary"),
            (["jar:///store/gradle/a.jar!/"], "library"),
            (["jar:///work/checkout/a.klib!/", "file:///store/b"], "library"),
            (["jar:///work/checkout-sibling/a.klib!/"], "library"),
            ([], "library"),
        )
        for roots, kind in cases:
            with self.subTest(roots=roots), tempfile.TemporaryDirectory() as temporary:
                record = Path(temporary, "indexing-diagnostic/project/diagnostic-1.json")
                record.parent.mkdir(parents=True)
                scan = {"providerName": "Library a", "numberOfFilesForIndexing": 3, "roots": roots}
                _ = record.write_text(json.dumps({"projectIndexingActivityHistory": {"scanningStatistics": [scan]}}))
                counts = mac_baseline.queued(Path(temporary), checkout)
                self.assertEqual({key: value for key, value in counts.items() if value}, {"scans": 1, kind: 3})


    def test_a_workspace_reuses_a_baseline_only_when_it_scanned_and_queued_nothing_that_it_holds(self) -> None:
        clean = {"scans": 2, "library": 0, "checkoutLibrary": 263, "jdk": 0, "module": 9, "other": 1}
        self.assertTrue(mac_baseline.reused(clean))
        for change in ({"scans": 0}, {"library": 1}, {"jdk": 53}):
            with self.subTest(change=change):
                self.assertFalse(mac_baseline.reused({**clean, **change}))


class Report(unittest.TestCase):
    """The report passes only when every arm of every subject proved every check."""

    def evidence(self, directory: Path) -> None:
        answered = {"type": "COMPLETE", "digest": "d", "uses": 1}
        for subject in ("kast", "kotlinpoet"):
            for arm in mac_baseline.Arm:
                self.write(directory, f"answer-{subject}-{arm}", {
                    "kind": "answer", "subject": subject, "arm": arm, "answer": answered, "second answer": answered,
                    "checks": {check: True for check in arm.required}})

    def write(self, directory: Path, name: str, content: dict[str, object]) -> None:
        _ = (directory / f"{name}.json").write_text(json.dumps(content))

    def verdict(self, directory: Path) -> bool:
        with contextlib.redirect_stdout(io.StringIO()):
            return mac_baseline.report(directory)

    def test_a_check_that_never_ran_is_a_failure(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            self.evidence(directory)
            self.assertTrue(self.verdict(directory))
            for name, missing in (("answer-kast-cold", mac_baseline.AnswerCheck.SIBLING),
                                  ("answer-kotlinpoet-restored", mac_baseline.AnswerCheck.OTHER_HOME)):
                with self.subTest(name=name):
                    self.evidence(directory)
                    stopped = json.loads((directory / f"{name}.json").read_text())
                    del stopped["checks"][missing]
                    self.write(directory, name, stopped)
                    self.assertFalse(self.verdict(directory))

    def test_a_second_answer_that_differs_from_the_cold_one_is_a_failure(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            for second in ({"type": "PARTIAL", "detail": ""}, {"type": "COMPLETE", "digest": "other", "uses": 1}):
                with self.subTest(second=second):
                    self.evidence(directory)
                    changed = json.loads((directory / "answer-kotlinpoet-restored.json").read_text())
                    changed["second answer"] = second
                    self.write(directory, "answer-kotlinpoet-restored", changed)
                    self.assertFalse(self.verdict(directory))


if __name__ == "__main__":
    _ = unittest.main()
