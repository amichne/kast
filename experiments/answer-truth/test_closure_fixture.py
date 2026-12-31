"""Rules of the closure cases, with explicit values, the fixture sources and no Kast."""

from __future__ import annotations

import contextlib
import hashlib
import io
import json
import shutil
import tempfile
import unittest
from pathlib import Path

import closure_fixture as fixture

NAMES = {fixture.Line("a/A.kt", 3): "first", fixture.Line("a/A.kt", 7): "second"}


def case(kind: fixture.Kind, *rows: str) -> fixture.Case:
    return fixture.Case("one", "callers", kind, "jvm", ("callers", "f@first"), rows, {}, ())


class CasesTest(unittest.TestCase):
    def test_each_marker_of_a_case_exists_in_its_project(self) -> None:
        lines = {project: fixture.markers(fixture.FIXTURE / project) for project in fixture.COMPILE_TASKS}
        for one in fixture.load_cases():
            kept = dict.fromkeys(one.sets, "result:v1:kept")
            for command in (one.command, *one.sets.values()):
                self.assertTrue(fixture.arguments(command, lines[one.project], kept), one.id)
            for edit in one.edits:
                self.assertIn(edit.marker, lines[one.project], one.id)

    def test_each_expected_row_names_a_line_of_its_project(self) -> None:
        for project in fixture.COMPILE_TASKS:
            lines = fixture.markers(fixture.FIXTURE / project)
            for one in fixture.load_cases():
                # A declaration of `recipe collect` has no line, so its row is the name.
                if one.project != project or one.command[:2] == ("recipe", "collect"):
                    continue
                for row in one.rows:
                    marker = row.rpartition("@")[2].rpartition(":")[2]
                    self.assertIn(marker, lines, f"{one.id}: {row}")

    def test_a_command_without_a_completeness_is_refused(self) -> None:
        cases = json.loads(fixture.CASES.read_text(encoding="utf-8"))
        cases["cases"][0]["command"][0] = "query"
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory, "cases.json")
            path.write_text(json.dumps(cases), encoding="utf-8")
            with self.assertRaisesRegex(fixture.Claim, "^CASE_COMMAND: "):
                fixture.load_cases(path)

    def test_each_project_compiles_in_prepare(self) -> None:
        projects = {path.name for path in fixture.FIXTURE.iterdir() if path.is_dir()}
        self.assertEqual(projects, set(fixture.COMPILE_TASKS))

    def test_prepare_needs_an_existing_android_sdk(self) -> None:
        with tempfile.TemporaryDirectory() as sdk:
            self.assertEqual(fixture.android_sdk({"ANDROID_HOME": sdk}), Path(sdk).resolve())
            for environment in ({}, {"ANDROID_HOME": ""}, {"ANDROID_HOME": f"{sdk}/absent"}):
                with self.assertRaisesRegex(fixture.Claim, "^ANDROID_HOME: "):
                    fixture.android_sdk(environment)


class MarkersTest(unittest.TestCase):
    def test_a_repeated_marker_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            Path(directory, "A.kt").write_text("val a = 1 //#same\nval b = 2 //#same\n", encoding="utf-8")
            with self.assertRaisesRegex(fixture.Claim, "MARKER_REPEATED: same"):
                fixture.markers(Path(directory))


class ArgumentsTest(unittest.TestCase):
    def test_a_marker_selects_a_declaration_and_a_set_becomes_its_reference(self) -> None:
        lines = {"first": fixture.Line("a/A.kt", 3)}
        self.assertEqual(
            ["recipe", "collect", "--name", "f", "--file", "a/A.kt", "--line", "3", "--minus", "result:v1:x"],
            fixture.arguments(["recipe", "collect", "f@first", "--minus", "{kept}"], lines, {"kept": "result:v1:x"}),
        )


class RowsTest(unittest.TestCase):
    def test_a_caller_row_names_the_caller_and_each_call(self) -> None:
        uses = [{"file": "a/A.kt", "line": 3}, {"file": "a/A.kt", "line": 8}]
        answer = {
            "callers": [{"caller": "a.f", "uses": uses}],
            "callable_reference_sites": [{"file": "a/A.kt", "line": 7}],
        }
        self.assertEqual(("a.f@a/A.kt:8", "a.f@first", "reference:second"), fixture.rows(answer, NAMES))

    def test_a_walk_row_has_its_depth_and_an_affected_row_its_declaration(self) -> None:
        walk = {"records": [{"depth": 2, "file": "a/A.kt", "line": 3}]}
        changed = {"changed": [{"name": "f", "production": ["a/A.kt:3"], "tests": ["a/A.kt:7"]}]}
        self.assertEqual(("2:first",), fixture.rows(walk, NAMES))
        self.assertEqual(("f:first", "f:second"), fixture.rows(changed, NAMES))


class GradeTest(unittest.TestCase):
    def verdict(self, one: fixture.Case, answer: fixture.Answer | fixture.NoAnswer) -> fixture.Verdict:
        return fixture.grade(one, answer).verdict

    def test_a_complete_answer_with_other_rows_is_the_worst_result(self) -> None:
        positive = case(fixture.Kind.POSITIVE, "a", "b")
        self.assertEqual(fixture.Verdict.MATCH, self.verdict(positive, fixture.Answer(0, True, ("a", "b"))))
        self.assertEqual(fixture.Verdict.WRONG_COMPLETE, self.verdict(positive, fixture.Answer(0, True, ("a",))))
        self.assertEqual(fixture.Verdict.NOT_COMPLETE, self.verdict(positive, fixture.Answer(10, False, ("a", "b"))))

    def test_an_empty_case_needs_a_complete_empty_answer(self) -> None:
        empty = case(fixture.Kind.EMPTY)
        self.assertEqual(fixture.Verdict.MATCH, self.verdict(empty, fixture.Answer(0, True, ())))
        self.assertEqual(fixture.Verdict.WRONG_COMPLETE, self.verdict(empty, fixture.Answer(0, True, ("a",))))

    def test_a_refusal_must_not_claim_completeness(self) -> None:
        refusal = case(fixture.Kind.REFUSAL)
        self.assertEqual(fixture.Verdict.MATCH, self.verdict(refusal, fixture.Answer(10, False, ())))
        self.assertEqual(fixture.Verdict.NOT_REFUSED, self.verdict(refusal, fixture.Answer(0, True, ())))
        self.assertEqual(fixture.Verdict.WRONG_ROWS, self.verdict(refusal, fixture.Answer(10, False, ("a",))))

    def test_a_usage_error_is_no_refusal(self) -> None:
        reply = fixture.Reply(2, {"type": "RECIPE_REJECTED"})
        answer = fixture.read(reply, NAMES)
        self.assertEqual(fixture.Verdict.NO_ANSWER, self.verdict(case(fixture.Kind.REFUSAL), answer))

    def test_the_exit_status_and_the_stated_completeness_must_agree(self) -> None:
        for status, state in ((1, "COMPLETE"), (10, "COMPLETE"), (0, "PARTIAL")):
            with self.subTest(status=status, state=state):
                reply = fixture.Reply(status, {"completeness": {"state": state}, "callers": []})
                answer = fixture.read(reply, NAMES)
                self.assertEqual(fixture.Verdict.NO_ANSWER, self.verdict(case(fixture.Kind.EMPTY), answer))

    def test_a_gate_on_wrong_answers_tolerates_only_an_answer_that_is_not_complete(self) -> None:
        verdicts = {level: {one for one in fixture.Verdict if not fixture.fails(one, level)} for level in fixture.FailOn}
        self.assertEqual(
            {
                fixture.FailOn.DIFFERENCE: {fixture.Verdict.MATCH},
                fixture.FailOn.WRONG_ANSWER: {fixture.Verdict.MATCH, fixture.Verdict.NOT_COMPLETE},
            },
            verdicts,
        )


class RunTest(unittest.TestCase):
    """The exit status, the named case and the record of one run, with a scripted `kast`."""

    def run_with(self, document: dict[str, object], status: int) -> tuple[int, str, dict[str, object]]:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            shutil.copytree(fixture.FIXTURE / "jvm", root / "jvm")
            kast = root / "kast"
            kast.write_text(
                "#!/bin/sh\n"
                'if [ "$1" = --version ]; then echo 9.9.9; exit 0; fi\n'
                f"cat <<'EOF'\n{json.dumps(document)}\nEOF\nexit {status}\n",
                encoding="utf-8",
            )
            kast.chmod(0o755)
            printed = io.StringIO()
            with contextlib.redirect_stdout(printed):
                code = fixture.main(["run", "--workspaces", directory, "--kast", str(kast), "--only", "callers-none",
                                     "--fail-on", "wrong-answer", "--out", str(root / "report.json")])
            return code, printed.getvalue(), json.loads((root / "report.json").read_text(encoding="utf-8"))

    def test_a_wrong_complete_answer_fails_the_run_and_names_its_case(self) -> None:
        extra = {"caller": "a.f", "uses": [{"file": "a/A.kt", "line": 1}]}
        code, printed, report = self.run_with({"completeness": {"state": "COMPLETE"}, "callers": [extra]}, 0)
        self.assertEqual(1, code)
        self.assertIn("WRONG_COMPLETE callers-none: ", printed)
        self.assertEqual("9.9.9", report["kast"])
        self.assertEqual(hashlib.sha256(fixture.CASES.read_bytes()).hexdigest(), report["cases_sha256"])

    def test_an_answer_that_is_not_complete_is_reported_and_passes(self) -> None:
        code, printed, report = self.run_with({"completeness": {"state": "PARTIAL"}, "callers": []}, 10)
        self.assertEqual(0, code)
        self.assertIn("NOT_COMPLETE callers-none: ", printed)
        self.assertEqual(["callers-none"], [one["id"] for one in report["differences"]])


if __name__ == "__main__":
    unittest.main()
