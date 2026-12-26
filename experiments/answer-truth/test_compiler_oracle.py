"""Rules of the compiler oracle, with explicit values and a scripted compiler at the process boundary."""

from __future__ import annotations

import hashlib
import json
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

import compiler_oracle as co

MARKED = f'@Deprecated("{co.MARK}") '


class AnnotateTest(unittest.TestCase):
    def test_the_mark_goes_before_fun_after_modifiers_and_keeps_the_line(self) -> None:
        self.assertEqual(
            f"    private inline {MARKED}fun <T> Box<T>.greet(x: T) = x",
            co.annotate("    private inline fun <T> Box<T>.greet(x: T) = x", "greet"),
        )

    def test_no_header_or_two_headers_cannot_be_marked(self) -> None:
        self.assertIsNone(co.annotate("val greet = { x: Int -> x }", "greet"))
        self.assertIsNone(co.annotate("fun greet() = 1; fun greet(x: Int) = x", "greet"))
        self.assertIsNone(co.annotate("fun greeting() = 1", "greet"))


class UseKindTest(unittest.TestCase):
    def test_imports_and_callable_references_are_set_aside(self) -> None:
        self.assertEqual(co.UseKind.IMPORT, co.use_kind("import org.example.greet", 19))
        self.assertEqual(co.UseKind.CALLABLE_REFERENCE, co.use_kind("val f = Box:: greet", 15))
        self.assertEqual(co.UseKind.CALLABLE_REFERENCE, co.use_kind("list.map(::greet)", 12))
        self.assertEqual(co.UseKind.USE, co.use_kind("box.greet(1)", 5))
        self.assertEqual(co.UseKind.USE, co.use_kind("new Box().greet(1);", None))


class ParseUsesTest(unittest.TestCase):
    def test_only_marked_kotlin_warnings_and_java_warnings_naming_the_function_count(self) -> None:
        root = Path("/work/repo")
        lines = {("a/src/main/kotlin/A.kt", 3): "    box.greet(1)", ("a/src/main/kotlin/A.kt", 4): "import p.greet",
                 ("a/src/test/java/B.java", 7): "    box.greet(2);"}
        output = "\n".join([
            f"w: file:///work/repo/a/src/main/kotlin/A.kt:3:9 'fun greet(x: Int): Int' is deprecated. {co.MARK}.",
            f"w: file:///work/repo/a/src/main/kotlin/A.kt:4:10 'fun greet(x: Int): Int' is deprecated. {co.MARK}.",
            "w: file:///work/repo/a/src/main/kotlin/A.kt:9:1 'fun old(): Unit' is deprecated. Use new.",
            "/work/repo/a/src/test/java/B.java:7: warning: [deprecation] greet(int) in Box has been deprecated",
            "/work/repo/a/src/test/java/B.java:8: warning: [deprecation] old() in Box has been deprecated",
        ])
        self.assertEqual(
            frozenset({
                co.Use("a/src/main/kotlin/A.kt", 3, 9, co.UseKind.USE),
                co.Use("a/src/main/kotlin/A.kt", 4, 10, co.UseKind.IMPORT),
                co.Use("a/src/test/java/B.java", 7, None, co.UseKind.USE),
            }),
            co.parse_uses(output, root, "greet", lambda path, line: lines.get((path, line), "")),
        )

    def test_a_marked_warning_outside_the_checkout_fails(self) -> None:
        output = f"w: file:///elsewhere/A.kt:3:9 'fun greet(): Unit' is deprecated. {co.MARK}."
        with self.assertRaises(ValueError):
            co.parse_uses(output, Path("/work/repo"), "greet", lambda path, line: "")


class GradeTest(unittest.TestCase):
    inside = staticmethod(lambda site: site.startswith("core/core/src/"))

    def test_expected_sites_are_uses_inside_the_scope(self) -> None:
        uses = [co.Use("core/core/src/main/kotlin/A.kt", 3, 9, co.UseKind.USE),
                co.Use("core/core/src/main/kotlin/A.kt", 4, 1, co.UseKind.IMPORT),
                co.Use("core/core/src/main/kotlin/A.kt", 5, 12, co.UseKind.CALLABLE_REFERENCE),
                co.Use("core/other/src/main/kotlin/B.kt", 6, 2, co.UseKind.USE)]
        self.assertEqual(frozenset({"core/core/src/main/kotlin/A.kt:3"}), co.expected_sites(uses, self.inside))

    def test_complete_answers_are_compared_inside_the_scope_and_others_are_not_complete(self) -> None:
        expected = frozenset({"core/core/src/main/kotlin/A.kt:3"})
        outside = "core/other/src/main/kotlin/B.kt:6"
        answer = lambda complete, sites, rejection=None: co.KastAnswer(complete, sites, rejection, 1.0)  # noqa: E731
        self.assertEqual(co.Grade.EXACT_COMPLETE, co.grade(
            answer(True, frozenset({"core/core/src/main/kotlin/A.kt:3", outside})), expected, self.inside))
        self.assertEqual(co.Grade.WRONG_COMPLETE, co.grade(answer(True, frozenset()), expected, self.inside))
        self.assertEqual(co.Grade.NOT_COMPLETE, co.grade(
            answer(False, frozenset({"core/core/src/main/kotlin/A.kt:3"})), expected, self.inside))
        self.assertEqual(co.Grade.NOT_COMPLETE, co.grade(answer(False, None, "kast:COMPLETION_UNPROVEN"),
                                                         expected, self.inside))

    def test_an_answer_that_never_came_is_not_a_decline(self) -> None:
        for rejection in ("harness:TIMEOUT", "unparseable:exit-1", "unrecognized:None", "kast:IMPORT_FAILED"):
            with self.subTest(rejection=rejection):
                self.assertEqual(co.Grade.NO_ANSWER,
                                 co.grade(co.KastAnswer(False, None, rejection, 1.0), frozenset(), self.inside))

    def test_only_a_wrong_or_an_absent_answer_fails(self) -> None:
        self.assertEqual({co.Grade.WRONG_COMPLETE, co.Grade.NO_ANSWER}, {one for one in co.Grade if co.fails(one)})

    def test_a_kast_site_outside_the_workspace_shape_is_malformed(self) -> None:
        completeness = {"state": "COMPLETE", "failures": 0, "omissions": 0, "total": 1, "excluded_callback_calls": 0, "gaps": []}
        good = {"completeness": completeness, "uses": [{"file": "core/x/src/main/kotlin/A.kt", "line": 3}]}
        self.assertEqual(frozenset({"core/x/src/main/kotlin/A.kt:3"}), co.kast_answer(0, json.dumps(good), 1.0).sites)
        bad = {"completeness": completeness, "uses": [{"file": "../A.kt", "line": 3}]}
        with self.assertRaises(ValueError):
            co.kast_answer(0, json.dumps(bad), 1.0)


class KastLedgerTest(unittest.TestCase):
    site = "core/core/src/main/kotlin/A.kt:3"

    def test_rows_encode_to_the_ledger_shape(self) -> None:
        row = co.KastRow("i", co.KastAnswer(True, frozenset({self.site}), None, 0.5),
                         co.KastAnswer(False, None, "harness:TIMEOUT", 600.0))
        expected = {"id": "i",
                    "module": {"complete": True, "rejection": None, "sites": [self.site], "seconds": 0.5},
                    "workspace": {"complete": False, "rejection": "harness:TIMEOUT", "sites": None, "seconds": 600.0}}
        self.assertEqual(expected, row.encode())
        self.assertEqual(row, co.KastRow.decode(json.loads(json.dumps(expected))))

    def test_a_qualified_answer_keeps_its_sites_and_is_not_complete(self) -> None:
        answer = co.KastAnswer.decode({"complete": False, "rejection": None, "sites": [self.site], "seconds": 1})
        self.assertFalse(answer.complete)
        self.assertEqual(frozenset({self.site}), answer.sites)

    def test_answers_that_cannot_exist_are_refused(self) -> None:
        for answer in (
            {"complete": True, "rejection": None, "sites": None, "seconds": 1},
            {"complete": False, "rejection": "X", "sites": [self.site], "seconds": 1},
            {"complete": False, "rejection": None, "sites": None, "seconds": 1},
            {"complete": True, "rejection": None, "sites": [self.site, self.site], "seconds": 1},
            {"complete": True, "rejection": None, "sites": ["../A.kt:3"], "seconds": 1},
            {"complete": True, "rejection": None, "sites": [], "seconds": -1},
            {"complete": True, "rejection": None, "sites": []},
            {"complete": True, "rejection": None, "sites": [], "seconds": 1, "extra": 0},
        ):
            with self.subTest(answer=answer), self.assertRaises(ValueError):
                co.KastAnswer.decode(answer)


class TextSitesTest(unittest.TestCase):
    def test_whole_words_less_imports_and_the_declaration_line(self) -> None:
        files = {"m/src/main/kotlin/A.kt": ["import p.greet", "fun greet() = 1", "val a = greet()",
                                           "val b = greeting()", "val c = \"$greet\""]}
        self.assertEqual(
            frozenset({"m/src/main/kotlin/A.kt:3", "m/src/main/kotlin/A.kt:5"}),
            co.text_sites("greet", "m/src/main/kotlin/A.kt:2", files),
        )


# A stand-in for Gradle: it warns at line 3 only while the probed header carries the mark.
_SCRIPTED_COMPILER = """
import pathlib, sys
source = pathlib.Path("m/src/main/kotlin/A.kt").resolve()
if sys.argv[1] == "fail":
    sys.exit(1)
if "{mark}" in source.read_text().split("\\n")[0]:
    print(f"w: file://{{source}}:3:9 'fun greet(): Int' is deprecated. {mark}.")
"""


class ProbeTest(unittest.TestCase):
    def _checkout(self, root: Path) -> Path:
        source = root / "m/src/main/kotlin/A.kt"
        source.parent.mkdir(parents=True)
        source.write_text("fun greet() = 1\n\nval a = greet()\n", encoding="utf-8")
        (root / "compiler.py").write_text(_SCRIPTED_COMPILER.format(mark=co.MARK), encoding="utf-8")
        return source

    def test_compiled_probe_reports_marked_uses_and_restores_the_file(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = self._checkout(root)
            before = source.read_bytes()
            case = {"id": "m/src/main/kotlin/A.kt:1:greet", "name": "greet", "file": "m/src/main/kotlin/A.kt", "line": 1}
            row = co.probe(case, root, [sys.executable, "compiler.py", "ok"])
            self.assertEqual(before, source.read_bytes())
            self.assertEqual(co.Compiled(case["id"], frozenset({co.Use("m/src/main/kotlin/A.kt", 3, 9, co.UseKind.USE)})),
                             row.probe)
            self.assertIsNotNone(row.seconds)

    def test_failed_compile_is_its_own_outcome_and_restores_the_file(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = self._checkout(root)
            before = source.read_bytes()
            case = {"id": "m/src/main/kotlin/A.kt:1:greet", "name": "greet", "file": "m/src/main/kotlin/A.kt", "line": 1}
            row = co.probe(case, root, [sys.executable, "compiler.py", "fail"])
            self.assertEqual(before, source.read_bytes())
            self.assertEqual(co.CompileFailed(case["id"], "no compiler error in the output"), row.probe)
            self.assertEqual("", row.tail)
            self.assertEqual(row, co.ProbeRun.decode(json.loads(json.dumps(row.encode()))))

    def test_an_unmarkable_case_runs_no_compiler(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self._checkout(root)
            case = {"id": "m/src/main/kotlin/A.kt:3:a", "name": "a", "file": "m/src/main/kotlin/A.kt", "line": 3}
            row = co.probe(case, root, ["false-command-that-must-not-run"])
            self.assertEqual(co.ProbeRun(co.NotAnnotatable(case["id"]), None), row)


class RunRecipeTest(unittest.TestCase):
    def test_a_timeout_kills_the_child_that_holds_the_pipe_and_returns_none(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            recipe = root / "recipe"
            # The shell starts a child that keeps stdout open, as `kast` does under the recipe script.
            recipe.write_text("sleep 30 &\nwait\n", encoding="utf-8")
            started = time.monotonic()
            self.assertIsNone(co.run_recipe(recipe, root, [], 0.5))
            self.assertLess(time.monotonic() - started, 10)

    def test_a_finished_recipe_gives_its_status_and_stdout(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            recipe = root / "recipe"
            recipe.write_text('echo "$@"\nexit 3\n', encoding="utf-8")
            status, stdout, _ = co.run_recipe(recipe, root, ["uses"], 10)
            self.assertEqual((3, "uses --json\n"), (status, stdout))


class ProbeLedgerTest(unittest.TestCase):
    def test_each_outcome_encodes_to_its_ledger_shape(self) -> None:
        use = co.Use("m/src/main/kotlin/A.kt", 3, None, co.UseKind.USE)
        cases = (
            (co.ProbeRun(co.Compiled("a", frozenset({use})), 5.0),
             {"id": "a", "outcome": "COMPILED", "uses": [["m/src/main/kotlin/A.kt", 3, None, "USE"]], "seconds": 5.0}),
            (co.ProbeRun(co.CompileFailed("b", "e: A.kt:2:5 not repeatable"), 4.0, "out"),
             {"id": "b", "outcome": "COMPILE_FAILED", "reason": "e: A.kt:2:5 not repeatable", "seconds": 4.0,
              "tail": "out"}),
            (co.ProbeRun(co.CompileFailed("d", "no compiler error in the output"), 1.0, ""),
             {"id": "d", "outcome": "COMPILE_FAILED", "reason": "no compiler error in the output", "seconds": 1.0,
              "tail": ""}),
            (co.ProbeRun(co.NotAnnotatable("c"), None), {"id": "c", "outcome": "NOT_ANNOTATABLE"}),
        )
        for run, expected in cases:
            with self.subTest(outcome=expected["outcome"]):
                self.assertEqual(expected, run.encode())
                self.assertEqual(run, co.ProbeRun.decode(json.loads(json.dumps(expected))))

    def test_rows_that_break_the_outcome_shape_are_refused(self) -> None:
        for row in (
            {"id": "a", "outcome": "COMPILED", "seconds": 5.0},
            {"id": "a", "outcome": "COMPILED", "uses": [], "reason": "x", "seconds": 5.0},
            {"id": "a", "outcome": "COMPILED", "uses": [["A.kt", 0, 1, "USE"]], "seconds": 5.0},
            {"id": "a", "outcome": "COMPILED", "uses": [["A.kt", 3, 1, "CALL"]], "seconds": 5.0},
            {"id": "a", "outcome": "COMPILED", "uses": [["A.kt", 3, 1, "USE"], ["A.kt", 3, 1, "USE"]], "seconds": 5.0},
            {"id": "a", "outcome": "COMPILED", "uses": []},
            {"id": "b", "outcome": "COMPILE_FAILED", "reason": "x", "seconds": 4.0},
            {"id": "b", "outcome": "COMPILE_FAILED", "reason": "x", "seconds": 4.0, "tail": "y" * (co.TAIL + 1)},
            {"id": "b", "outcome": "COMPILE_FAILED", "reason": "x", "seconds": 4.0, "tail": None},
            {"id": "c", "outcome": "NOT_ANNOTATABLE", "seconds": 1.0},
            {"id": "c", "outcome": "TIMED_OUT"},
        ):
            with self.subTest(row=row), self.assertRaises(ValueError):
                co.ProbeRun.decode(row)

    def test_the_first_compiler_error_is_kept_relative_to_the_checkout(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            output = f"> Task :m:compileKotlin\ne: file://{root}/m/A.kt:2:5 not repeatable\ne: file://{root}/m/B.kt:1:1 x\n"
            self.assertEqual("e: m/A.kt:2:5 not repeatable", co.first_error(output, root))


class FreezeTest(unittest.TestCase):
    case = {"id": "m/src/main/kotlin/A.kt:1:greet", "name": "greet", "file": "m/src/main/kotlin/A.kt", "line": 1}
    failed = {"id": "m/src/main/kotlin/A.kt:2:old", "name": "old", "file": "m/src/main/kotlin/A.kt", "line": 2}
    workspace = co.Workspace("https://example.com/r", "a" * 40, "m", "m", ("main",))
    use = co.Use("m/src/main/kotlin/A.kt", 3, 9, co.UseKind.USE)

    def _checkout(self, root: Path) -> dict[str, list[str]]:
        source = root / "m/src/main/kotlin/A.kt"
        source.parent.mkdir(parents=True)
        source.write_text("fun greet() = 1\n", encoding="utf-8")
        return co.scope_files(root, ["m/src/main/"])

    def _ledger(self) -> dict[str, co.ProbeRun]:
        return {
            self.case["id"]: co.ProbeRun(co.Compiled(self.case["id"], frozenset({self.use})), 5.0),
            self.failed["id"]: co.ProbeRun(co.CompileFailed(self.failed["id"], "e: m/A.kt:2:5 x"), 4.0, "e: ..."),
        }

    def test_the_case_file_keeps_probes_without_timing_and_digests_the_source_contents(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            files = self._checkout(root)
            document = co.freeze([self.case, self.failed], self._ledger(), self.workspace, [":m:compileKotlin"],
                                 ["m/src/main/"], files).encode()
            probes = [{"id": self.case["id"], "outcome": "COMPILED", "uses": [["m/src/main/kotlin/A.kt", 3, 9, "USE"]]},
                      {"id": self.failed["id"], "outcome": "COMPILE_FAILED", "reason": "e: m/A.kt:2:5 x"}]
            source = hashlib.sha256(b"fun greet() = 1\n").hexdigest()
            self.assertEqual({
                "schema": "kast.answer-truth.compiler-oracle.v2",
                "workspace": {"repository": "https://example.com/r", "revision": "a" * 40, "module_dir": "m",
                              "kotlin_module": "m", "source_sets": ["main"]},
                "tasks": [":m:compileKotlin"],
                "scope": ["m/src/main/"],
                "sources_sha256": hashlib.sha256(
                    f"m/src/main/kotlin/A.kt\t{source}\n".encode()).hexdigest(),
                "probes": probes,
                "digest": hashlib.sha256(json.dumps(probes, sort_keys=True).encode()).hexdigest(),
            }, document)

    def test_a_ledger_without_every_case_cannot_be_frozen(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            files = self._checkout(Path(directory).resolve())
            ledger = self._ledger()
            del ledger[self.failed["id"]]
            with self.assertRaises(SystemExit):
                co.freeze([self.case, self.failed], ledger, self.workspace, [], ["m/src/main/"], files)

    def test_a_changed_probe_a_new_source_or_a_changed_source_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            files = self._checkout(root)
            frozen = co.freeze([self.case, self.failed], self._ledger(), self.workspace, [], ["m/src/main/"], files)
            path = root / "frozen.json"
            path.write_text(json.dumps(frozen.encode()), encoding="utf-8")
            probes, _ = co.frozen_probes(co.load_frozen(path), root)
            self.assertEqual({self.case["id"], self.failed["id"]}, set(probes))
            source = root / "m/src/main/kotlin/A.kt"
            for change in (lambda: (root / "m/src/main/kotlin/B.kt").write_text("fun other() = 2\n"),
                           lambda: source.write_text("fun greeting() = 1\n")):
                change()
                with self.assertRaises(SystemExit):
                    co.frozen_probes(co.load_frozen(path), root)
                (root / "m/src/main/kotlin/B.kt").unlink(missing_ok=True)
                source.write_text("fun greet() = 1\n", encoding="utf-8")
            co.frozen_probes(co.load_frozen(path), root)
            edited = frozen.encode()
            edited["probes"][0]["uses"] = []
            path.write_text(json.dumps(edited), encoding="utf-8")
            with self.assertRaises(SystemExit):
                co.load_frozen(path)

    def test_a_case_file_with_an_unknown_field_or_schema_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            files = self._checkout(root)
            encoded = co.freeze([self.case, self.failed], self._ledger(), self.workspace, [], ["m/src/main/"],
                                files).encode()
            path = root / "frozen.json"
            for edited in (encoded | {"scope_sha256": "x"}, encoded | {"schema": "kast.answer-truth.compiler-oracle.v1"}):
                path.write_text(json.dumps(edited), encoding="utf-8")
                with self.subTest(keys=sorted(edited)), self.assertRaises(SystemExit):
                    co.load_frozen(path)


class ReportTest(unittest.TestCase):
    """The rows of `report`, the failures that they give and the change against the known incomplete answers."""

    module = "core/core"
    declared = "core/core/src/main/kotlin/A.kt"
    outside = "core/other/src/main/kotlin/B.kt"

    def rows(self, module: co.KastAnswer, workspace: co.KastAnswer) -> list[dict[str, object]]:
        case = {"id": "greet-id", "name": "greet", "file": self.declared, "line": 1, "stratum": "few", "sites": []}
        uses = frozenset({co.Use(self.declared, 3, 9, co.UseKind.USE), co.Use(self.outside, 6, 2, co.UseKind.USE)})
        files = {self.declared: ["fun greet() = 1", "", "val a = greet()"], self.outside: [""] * 6}
        return co.report([case], {"greet-id": co.Compiled("greet-id", uses)},
                         {"greet-id": co.KastRow("greet-id", module, workspace)}, files, self.module)

    def test_a_wrong_complete_answer_names_the_declaration_the_scope_and_the_lines(self) -> None:
        complete = lambda *sites: co.KastAnswer(True, frozenset(sites), None, 1.0)  # noqa: E731
        right = complete(f"{self.declared}:3")
        self.assertEqual(
            [f"WRONG_COMPLETE greet-id (kast_workspace): missing ['{self.outside}:6'], extra []"],
            co.failures(self.rows(right, right)),
        )
        self.assertEqual([], co.failures(self.rows(right, complete(f"{self.declared}:3", f"{self.outside}:6"))))

    def test_an_absent_answer_fails_and_a_declined_one_does_not(self) -> None:
        declined = co.KastAnswer(False, None, "kast:COMPLETION_UNPROVEN", 1.0)
        timeout = co.KastAnswer(False, None, "harness:TIMEOUT", 600.0)
        self.assertEqual(["NO_ANSWER greet-id (kast_module): harness:TIMEOUT"],
                         co.failures(self.rows(timeout, declined)))

    def test_the_known_incomplete_answers_show_each_change(self) -> None:
        declined = co.KastAnswer(False, None, "kast:COMPLETION_UNPROVEN", 1.0)
        right = co.KastAnswer(True, frozenset({f"{self.declared}:3"}), None, 1.0)
        known = co.KnownIncomplete.decode({"schema": "kast.answer-truth.not-complete.v1", "kast_module": ["greet-id"],
                                           "kast_workspace": []})
        self.assertEqual(
            {"kast_module": {"before": 1, "now": 0, "no_longer_complete": [], "now_complete": ["greet-id"]},
             "kast_workspace": {"before": 0, "now": 1, "no_longer_complete": ["greet-id"], "now_complete": []}},
            known.changes(self.rows(right, declined)),
        )

    def test_a_list_of_incomplete_answers_in_another_shape_is_refused(self) -> None:
        good = {"schema": "kast.answer-truth.not-complete.v1", "kast_module": [], "kast_workspace": []}
        for edited in (good | {"schema": "v0"}, good | {"extra": []}, good | {"kast_module": [1]}):
            with self.subTest(edited=edited), self.assertRaises(ValueError):
                co.KnownIncomplete.decode(edited)

    def test_the_known_incomplete_answers_of_http4k_name_frozen_cases(self) -> None:
        cases = Path(co.__file__).parent / "cases"
        known = co.KnownIncomplete.decode(json.loads((cases / "compiler-http4k-core-not-complete.json").read_text()))
        frozen = {probe.id for probe in co.load_frozen(cases / "compiler-http4k-core.json").probes}
        self.assertEqual(set(), frozenset().union(*known.ids.values()) - frozen)


class RevisionTest(unittest.TestCase):
    def _git(self, root: Path, *arguments: str) -> str:
        return subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@example.com", *arguments], cwd=root,
                              capture_output=True, text=True, check=True).stdout.strip()

    def test_only_a_clean_checkout_at_the_recorded_revision_is_accepted(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self._git(root, "init", "-q")
            (root / "A.kt").write_text("fun greet() = 1\n", encoding="utf-8")
            self._git(root, "add", "A.kt")
            self._git(root, "commit", "-q", "-m", "one")
            first = self._git(root, "rev-parse", "HEAD")
            co._require_revision(root, first)
            (root / "A.kt").write_text("fun greet() = 2\n", encoding="utf-8")
            with self.assertRaises(SystemExit):
                co._require_revision(root, first)
            self._git(root, "commit", "-q", "-am", "two")
            with self.assertRaises(SystemExit):
                co._require_revision(root, first)


if __name__ == "__main__":
    unittest.main()
