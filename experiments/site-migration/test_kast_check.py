import contextlib
import io
import json
import os
import shutil
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import kast_check
import pilot
import support
from kast_check import (Check, Comparable, CompleteAnswer, ExtraSites, Finding, NotComplete, OmitsSites, Rejected, Reserved, SameSites,
                        State, Unreadable, Verdict, compare, control, judge, parse_answer)
from site_oracle import TaskError

# The forms of Kast 0.0.5866. PARTIAL and `cause` are in kotlin/apps/control/src/test/resources/callers/unproven.expected.json.
COMPLETE = {"state": "COMPLETE", "failures": 0, "omissions": 0, "total": 3, "gaps": []}


def answer(sites, references=(), **completeness) -> str:
    def rows(values):
        return [{"file": site.rpartition(":")[0], "line": int(site.rpartition(":")[2]), "context": "CODE"} for site in values]
    return json.dumps({"completeness": {**COMPLETE, **completeness}, "uses": rows(sites), "callable_reference_sites": rows(references),
                       "documentation_links": 2, "import_lines": 3, "callable_references": len(references), "labels": 0})


NOT_IMPORTED = json.dumps({"type": "REJECTED_DOCUMENT", "document": {"operation": "query.run", "status": "REJECTED", "rejection": {
    "type": "EXECUTION_REJECTED", "reason": "DISCOVERY_SOURCE_ROOT_NOT_IMPORTED", "unimported_source_roots": ["app/src/test/java"],
    "recovery_command": "kast stop --workspace /w"}, "next_action": "REIMPORT_WORKSPACE"}})
# Kast keeps each call, so a test can prove what it was asked. The answer is in a file next to it.
KAST = """#!/bin/sh
here={bin}
echo "$*" >> "$here/calls"
case "$1" in
  status) echo '{{"installedBuild": {{"state": "VERIFIED", "value": {{"version": "0.0.1", "mainRevision": "abc", "buildRevision": "def"}}}}}}';;
  --version) echo 0.0.1;;
  workspace) [ -f "$here/not-ready" ] && {{ echo refused; exit 4; }}; exit 0;;
  uses) cat "$here/answer"; exit "$(cat "$here/exit")";;
  stop) exit 0;;
esac
"""


class AnswerTest(unittest.TestCase):
    def test_two_uses_on_one_line_are_one_site_and_a_callable_reference_is_a_site(self):
        found = parse_answer(0, answer(["A.kt:3", "A.kt:3", "B.kt:1"], ["A.kt:9"]))
        self.assertEqual(CompleteAnswer(frozenset({"A.kt:3", "A.kt:9", "B.kt:1"})), found)
        self.assertEqual(SameSites(3), compare(found, frozenset({"A.kt:3", "A.kt:9", "B.kt:1"})))

    def test_a_complete_answer_that_omits_a_site_is_named_also_when_it_has_an_extra_site(self):
        compiler = frozenset({"A.kt:3", "A.kt:10", "A.kt:9"})
        self.assertEqual(OmitsSites(("A.kt:9", "A.kt:10"), ("B.kt:1",)), compare(parse_answer(0, answer(["A.kt:3", "B.kt:1"])), compiler))
        self.assertEqual(ExtraSites(("B.kt:1",)), compare(parse_answer(0, answer([*compiler, "B.kt:1"])), compiler))

    def test_callable_references_that_kast_counts_and_does_not_list_are_a_gap(self):
        document = {**json.loads(answer(["A.kt:3"])), "callable_references": 2}
        self.assertEqual(NotComplete(("CALLABLE_REFERENCES_NOT_LISTED",)), parse_answer(0, json.dumps(document)))

    def test_partial_and_rejected_answers_keep_their_reason(self):
        partial = answer(["A.kt:3"], state="PARTIAL", gaps=["PARTIAL_REPLY"], cause="CALLBACK_GRAPH_UNPROVEN")
        self.assertEqual(NotComplete(("CALLBACK_GRAPH_UNPROVEN", "PARTIAL_REPLY")), parse_answer(10, partial))
        self.assertEqual(Rejected("DISCOVERY_SOURCE_ROOT_NOT_IMPORTED", ("app/src/test/java",)), parse_answer(10, NOT_IMPORTED))
        self.assertEqual(Rejected("NO_DECLARATION_AT_LINE", ()),
                         parse_answer(64, '{"type": "RECIPE_REJECTED", "failure": "NO_DECLARATION_AT_LINE", "candidates": []}'))

    def test_a_failure_of_kast_itself_is_named(self):
        # Kast 0.0.5869 on hexagontk/hexagon, exit 6.
        capture = json.dumps({"type": "REJECTED_DOCUMENT", "document": {"failure": "NAMED_SOURCE_SCOPE_REJECTED", "detail": {
            "cause": "OWNER_UNAVAILABLE", "module": {"value": "hexagon.buildSrc", "truncated": False}, "reason": "CACHED_PROJECT_UNAVAILABLE"},
            "stage": "MODEL_CAPTURE", "recovery": {"kind": "REVIEW_FAILURE"}, "schema_version": 1, "outcome": "REJECTED"}})
        self.assertEqual(Rejected("NAMED_SOURCE_SCOPE_REJECTED cause=OWNER_UNAVAILABLE module=hexagon.buildSrc "
                                  "reason=CACHED_PROJECT_UNAVAILABLE", ()), parse_answer(6, capture))
        self.assertEqual(Rejected("USAGE INVALID type=T", ()), parse_answer(
            2, '{"status": "REJECTED", "boundary": "USAGE", "failure": "INVALID", "detail": {"type": "T", "minimum_bytes": 4096}}'))

    def test_an_unknown_form_is_not_a_good_result_and_shows_no_row(self):
        for status, text in ((0, "Secret.kt:3"), (0, "[]"), (0, '{"completeness": {"state": "COMPLETE", "gaps": []}}'),
                             (1, answer(["Secret.kt:3"])), (0, answer(["Secret.kt:3"], state="OTHER"))):
            with self.subTest(text=text[:30], status=status):
                found = parse_answer(status, text)
                self.assertIsInstance(found, Unreadable)
                self.assertNotIn("Secret", found.detail)


class JudgeTest(unittest.TestCase):
    def test_a_worse_state_or_a_new_fact_is_worse(self):
        same, answered = Finding(State.SAME_SITES, ()), Finding(State.ANSWERED, ())
        rejected = Finding(State.REJECTED, ("R", "not imported a"))
        for found, expected, verdict in (
                (same, same, Verdict.AS_EXPECTED), (rejected, answered, Verdict.WORSE), (answered, rejected, Verdict.BETTER),
                (rejected, rejected, Verdict.AS_EXPECTED), (rejected, Finding(State.REJECTED, ("R",)), Verdict.WORSE),
                (Finding(State.REJECTED, ("R",)), rejected, Verdict.BETTER), (Finding(State.REJECTED, ("S",)), rejected, Verdict.WORSE)):
            with self.subTest(found=found, expected=expected):
                self.assertEqual(verdict, judge(found, expected))

    def test_a_complete_answer_that_omits_a_site_is_worse_than_each_other_state(self):
        self.assertEqual(State.OMITS_SITES, max(State, key=lambda state: state.rank))


class CommandTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.top = Path(directory.name).resolve()
        self.pilot_origin, self.free_origin = self.top / "origins/example/demo", self.top / "origins/example/free"
        for origin in (self.pilot_origin, self.free_origin):
            support.workspace(origin)
            (origin / "src/Zed.kt").write_text("package demo\n\ninternal class Zed\n")
            support.git(origin, "add", "-A")
            support.git(origin, "commit", "-q", "-m", "control")
        self.study = self.top / "study"
        shutil.copytree(kast_check.HERE / "prompts", self.study / "prompts")
        for name in ("protocol.json", "repositories.gradle"):
            shutil.copyfile(kast_check.HERE / name, self.study / name)
        (self.study / "screen/drafts").mkdir(parents=True)
        self.write("tasks.json", {"tasks": [self.task("one", self.pilot_origin)], "development": [self.task("check", self.free_origin)]})
        # A free draft of a pilot repository: a wrong entry must not open the repository.
        self.write("screen/drafts/two.json", self.task("two", self.pilot_origin))
        self.write("kast-check-drafts.json", {"sites": {"two": support.SITES}})
        self.write("kast-check-expectations.json", {"tasks": {}})
        support.git(self.study, "init", "-q")
        self.commit()
        self.bin = self.top / "bin"
        self.bin.mkdir()
        (self.bin / "kast").write_text(KAST.format(bin=self.bin))
        (self.bin / "kast").chmod(0o755)
        self.answers(answer(support.SITES))
        (self.top / "jdk/bin").mkdir(parents=True)
        (self.top / "jdk/bin/java").write_text("")
        self.state = self.top / "state"
        # Stand-ins and system directories only: an agent or a Kast on the developer's own PATH must be out of reach.
        for patch in (mock.patch.object(kast_check, "HERE", self.study), mock.patch.object(pilot, "HERE", self.study),
                      mock.patch.object(pilot, "require_frozen", lambda: "freeze"),
                      mock.patch.dict(os.environ, {"PATH": os.pathsep.join([str(self.bin), "/usr/bin", "/bin"]),
                                                   "JAVA_HOME_17": str(self.top / "jdk"), "SITE_MIGRATION_STATE": str(self.state)})):
            patch.start()
            self.addCleanup(patch.stop)

    def task(self, name: str, origin: Path) -> dict:
        head = support.git(origin, "rev-parse", "HEAD").strip()
        return {**support.task(head), "id": name, "repository": f"example/{origin.name}", "java_version": "17"}

    def write(self, name: str, value: dict) -> None:
        (self.study / name).write_text(json.dumps(value))

    def commit(self) -> None:
        support.git(self.study, "add", "-A")
        support.git(self.study, "commit", "-q", "-m", "study")

    def answers(self, text: str, status: int = 0) -> None:
        (self.bin / "answer").write_text(text)
        (self.bin / "exit").write_text(str(status))

    def run_check(self, *arguments: str) -> tuple[int, dict, str]:
        with contextlib.redirect_stdout(io.StringIO()) as out, contextlib.redirect_stderr(io.StringIO()):
            status = kast_check.main(["run", "--repositories", str(self.top / "origins") + "/{repository}".replace("example/", ""),
                                      "--out", str(self.top / "out.json"), *arguments])
        results = json.loads((self.top / "out.json").read_text())
        return status, {task["id"]: task for task in results["tasks"]}, out.getvalue()

    def queries(self) -> list[str]:
        return [line for line in (self.bin / "calls").read_text().splitlines() if line.startswith("uses")]

    def test_before_the_end_of_the_pilot_a_pilot_repository_is_never_asked_about_its_task(self):
        status, tasks, text = self.run_check()
        self.assertEqual(0, status)
        self.assertEqual({"check": ("FULL", "SAME_SITES"), "one": ("READINESS", "ANSWERED"), "two": ("READINESS", "ANSWERED")},
                         {name: (task["check"], task["state"]) for name, task in tasks.items()})
        self.assertEqual(["uses --name old --file src/Api.kt --line 3 --json", *["uses --name Zed --file src/Zed.kt --line 3 --json"] * 2],
                         self.queries())
        self.assertIn("Kast 0.0.1, main commit `abc`", text)
        self.assertNotIn("src/A.kt", text)
        self.assertEqual([], list((self.state / "bases").iterdir()) + list((self.state / "check").iterdir()))

    def test_results_that_are_not_committed_do_not_end_the_pilot(self):
        (self.study / "records").mkdir()
        self.write("records/results.json", {})
        self.assertEqual("READINESS", self.run_check("--task", "one")[1]["one"]["check"])
        self.commit()
        self.assertEqual("FULL", self.run_check("--task", "one")[1]["one"]["check"])

    def test_an_omitted_site_fails_the_run_and_the_next_task_still_runs(self):
        self.answers(answer(support.SITES[1:]))
        status, tasks, text = self.run_check()
        self.assertEqual((1, "OMITS_SITES", ["omits src/A.kt:3"], "ANSWERED"),
                         (status, tasks["check"]["state"], tasks["check"]["details"], tasks["one"]["state"]))
        self.assertIn("| omits src/A.kt:3 | WORSE |", text)

    def test_a_recorded_rejection_stays_visible_with_its_issue_and_passes(self):
        self.answers(NOT_IMPORTED, 10)
        self.assertEqual(1, self.run_check("--task", "one")[0])
        kast_check.main(["record", str(self.top / "out.json")])
        recorded = json.loads((self.study / "kast-check-expectations.json").read_text())
        recorded["tasks"]["one"]["READINESS"]["issues"] = ["#7"]
        self.write("kast-check-expectations.json", recorded)
        status, tasks, text = self.run_check("--task", "one")
        self.assertEqual((0, "REJECTED", "AS_EXPECTED"), (status, tasks["one"]["state"], tasks["one"]["verdict"]))
        self.assertIn("DISCOVERY_SOURCE_ROOT_NOT_IMPORTED<br>not imported app/src/test/java<br>known: #7 | as expected", text)
        kast_check.main(["record", str(self.top / "out.json")])
        self.assertEqual(recorded, json.loads((self.study / "kast-check-expectations.json").read_text()))
        self.answers(NOT_IMPORTED.replace("DISCOVERY_SOURCE_ROOT_NOT_IMPORTED", "OTHER"), 10)
        self.assertEqual(1, self.run_check("--task", "one")[0])

    def test_a_workspace_that_is_not_ready_and_a_base_that_does_not_build_are_results(self):
        (self.bin / "not-ready").write_text("")
        (self.free_origin / "src/Broken.kt").write_text("DOES_NOT_COMPILE")
        support.git(self.free_origin, "add", "-A")
        support.git(self.free_origin, "commit", "-q", "-m", "broken")
        self.write("tasks.json", {"tasks": [self.task("one", self.pilot_origin)], "development": [self.task("check", self.free_origin)]})
        status, tasks, _ = self.run_check()
        self.assertEqual((1, "NOT_PREPARED", ["BASE_DOES_NOT_BUILD"], "NOT_READY"),
                         (status, tasks["check"]["state"], tasks["check"]["details"], tasks["one"]["state"]))
        self.assertFalse((self.bin / "calls").read_text().count("uses "))

    def test_a_base_of_pilot_warm_is_kept(self):
        with contextlib.redirect_stdout(io.StringIO()):
            pilot.main(["warm", "--repositories", str(self.top / "origins") + "/{repository}".replace("example/", "")])
        self.run_check("--task", "one")
        self.assertTrue((self.state / "bases/one/.git").is_dir())

    def test_an_unknown_task_and_a_missing_kast_are_refused(self):
        with self.assertRaises(TaskError) as raised:
            self.run_check("--task", "absent")
        self.assertEqual("UNKNOWN_TASK", raised.exception.name)
        (self.bin / "kast").unlink()
        with self.assertRaises(TaskError) as raised:
            self.run_check()
        self.assertEqual("MISSING_TOOL", raised.exception.name)

    def test_the_matrix_lists_each_task(self):
        with contextlib.redirect_stdout(io.StringIO()):
            kast_check.main(["tasks", "--github-output", str(self.top / "github")])
        self.assertEqual('tasks=["check", "one", "two"]\n', (self.top / "github").read_text())

    def test_the_control_avoids_the_name_the_declaration_file_and_tests(self):
        reserved = kast_check.subjects(json.loads((self.study / "tasks.json").read_text()), [], False)[1]
        self.assertIsInstance(reserved, Reserved)
        for name, text in {"src/AA.kt": "class AA { val x = old() }", "src/test/AB.kt": "class AB", "src/AC.kt": "// class AC\nfun x() = 1",
                           "src/AD.kt": "package demo\ndata class AD(val threshold: Int)"}.items():
            (self.pilot_origin / name).parent.mkdir(exist_ok=True)
            (self.pilot_origin / name).write_text(text)
        support.git(self.pilot_origin, "add", "-A")
        self.assertEqual(("AD", "src/AD.kt", 2), (lambda c: (c.name, c.file, c.line))(control(self.pilot_origin, reserved)))


class StudyTest(unittest.TestCase):
    def test_only_a_repository_without_a_pilot_task_is_compared_before_the_end(self):
        document = kast_check.read_json("tasks.json")
        reserved = {task["repository"] for task in document["tasks"]}
        found = kast_check.subjects(document, kast_check.free_drafts(), False)
        self.assertEqual(set(), {subject.base.repository for subject in found if isinstance(subject, Comparable)} & reserved)
        self.assertEqual(len(document["tasks"]), sum(isinstance(subject, Reserved) for subject in found))
        self.assertTrue(all(isinstance(subject, Comparable) for subject in kast_check.subjects(document, kast_check.free_drafts(), True)))

    def test_each_expectation_names_a_task_and_a_known_state(self):
        ids = {subject.base.id for subject in kast_check.subjects(kast_check.read_json("tasks.json"), kast_check.free_drafts(), True)}
        recorded = kast_check.read_json(kast_check.EXPECTATIONS)["tasks"]
        self.assertLessEqual(set(recorded), ids)
        for checks in recorded.values():
            for name, entry in checks.items():
                Check(name), kast_check.decode_expectation(entry)


if __name__ == "__main__":
    unittest.main()
