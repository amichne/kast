"""Each wrong or incomplete answer is refused, and the packed Gradle home keeps no private path."""

from __future__ import annotations

import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path

import mac_baseline
from answers import CompleteAnswer, Edit, Place, Refusal, Refused, ShapeError, judge, load_subject
from machine import pipe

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
    def test_each_subject_pins_a_commit(self) -> None:
        for path in (mac_baseline.HERE / "subjects").glob("*.json"):
            with self.subTest(path.name):
                self.assertRegex(load_subject(path).revision, r"\A[0-9a-f]{40}\Z")

    def test_an_edit_that_moves_later_lines_is_refused(self) -> None:
        self.assertEqual(Edit("a\n", "b\n", "c\n").apply("a\n"), "b\nc\n")
        for edit in (Edit("a\n", "b\nb\n", ""), Edit("z", "y", "")):
            with self.assertRaises(ShapeError):
                _ = edit.apply("a\n")


class GradleHome(unittest.TestCase):
    def test_packs_allowed_paths_only(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            source, target = Path(temporary, "source"), Path(temporary, "store/shared/gradle")
            allowed = ("wrapper/dists/g", "caches/modules-2/m.jar", "caches/9.9.4/transforms/t",
                       "caches/9.9.4/generated-gradle-jars/api.jar")
            private = ("gradle.properties", "init.d/i.gradle", "caches/9.9.4/cc-keystore/k", "caches/modules-2/modules-2.lock")
            for name in (*allowed, *private):
                (source / name).parent.mkdir(parents=True, exist_ok=True)
                _ = (source / name).write_text(name)
            pipe(mac_baseline.select_gradle(source, mac_baseline.CONTRACT_PARTS).write, mac_baseline.receive_gradle(target))
            self.assertEqual({path.relative_to(target).as_posix() for path in target.rglob("*") if path.is_file()}, set(allowed))
            for directory in (target, target.parent, target.parent.parent):
                self.assertEqual(directory.stat().st_mode & 0o777, 0o700)


class Report(unittest.TestCase):
    """The report passes only when every arm of every subject proved every check."""

    def evidence(self, directory: Path) -> None:
        answered = {"type": "COMPLETE", "digest": "d", "uses": 1}
        for subject in ("kast", "kotlinpoet"):
            for arm in mac_baseline.Arm:
                self.write(directory, f"answer-{subject}-{arm}", {
                    "kind": "answer", "subject": subject, "arm": arm, "answer": answered, "second answer": answered,
                    "checks": {check: True for check in mac_baseline.AnswerCheck}})
        self.write(directory, "reject", {"kind": "reject", "checks": {check: True for check in mac_baseline.RejectCheck}})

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
            for name, missing in (("answer-kast-model", mac_baseline.AnswerCheck.SIBLING), ("reject", mac_baseline.RejectCheck.ADMITTED)):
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
                    changed = json.loads((directory / "answer-kotlinpoet-model.json").read_text())
                    changed["second answer"] = second
                    self.write(directory, "answer-kotlinpoet-model", changed)
                    self.assertFalse(self.verdict(directory))


if __name__ == "__main__":
    _ = unittest.main()
