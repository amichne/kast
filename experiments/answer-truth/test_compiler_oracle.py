"""Rules of the compiler oracle, with explicit values and a scripted compiler at the process boundary."""

from __future__ import annotations

import json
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
        self.assertEqual(co.Grade.EXACT_COMPLETE, co.grade(
            {"complete": True, "sites": ["core/core/src/main/kotlin/A.kt:3", outside]}, expected, self.inside))
        self.assertEqual(co.Grade.WRONG_COMPLETE, co.grade({"complete": True, "sites": []}, expected, self.inside))
        self.assertEqual(co.Grade.NOT_COMPLETE, co.grade(
            {"complete": False, "sites": ["core/core/src/main/kotlin/A.kt:3"]}, expected, self.inside))
        self.assertEqual(co.Grade.NOT_COMPLETE, co.grade({"complete": False, "sites": None}, expected, self.inside))

    def test_a_kast_site_outside_the_workspace_shape_is_malformed(self) -> None:
        verdict = {"type": "complete", "status": "complete", "exhaustive": True, "failures": 0, "omissions": 0,
                   "evidence_complete": True}
        good = {"verdict": verdict, "sites": [{"file": "core/x/src/main/kotlin/A.kt", "line": 3}]}
        self.assertEqual(["core/x/src/main/kotlin/A.kt:3"], co.kast_answer(0, json.dumps(good))["sites"])
        bad = {"verdict": verdict, "sites": [{"file": "../A.kt", "line": 3}]}
        with self.assertRaises(ValueError):
            co.kast_answer(0, json.dumps(bad))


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
            self.assertEqual("COMPILED", row["outcome"])
            self.assertEqual([["m/src/main/kotlin/A.kt", 3, 9, "USE"]], row["uses"])

    def test_failed_compile_is_its_own_outcome_and_restores_the_file(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = self._checkout(root)
            before = source.read_bytes()
            case = {"id": "m/src/main/kotlin/A.kt:1:greet", "name": "greet", "file": "m/src/main/kotlin/A.kt", "line": 1}
            row = co.probe(case, root, [sys.executable, "compiler.py", "fail"])
            self.assertEqual(before, source.read_bytes())
            self.assertEqual("COMPILE_FAILED", row["outcome"])
            self.assertNotIn("uses", row)

    def test_an_unmarkable_case_runs_no_compiler(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self._checkout(root)
            case = {"id": "m/src/main/kotlin/A.kt:3:a", "name": "a", "file": "m/src/main/kotlin/A.kt", "line": 3}
            row = co.probe(case, root, ["false-command-that-must-not-run"])
            self.assertEqual({"id": case["id"], "outcome": "NOT_ANNOTATABLE"}, row)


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
            status, stdout, _ = co.run_recipe(recipe, root, ["call-sites"], 10)
            self.assertEqual((3, "call-sites --json\n"), (status, stdout))


class FreezeTest(unittest.TestCase):
    case = {"id": "m/src/main/kotlin/A.kt:1:greet", "name": "greet", "file": "m/src/main/kotlin/A.kt", "line": 1}
    failed = {"id": "m/src/main/kotlin/A.kt:2:old", "name": "old", "file": "m/src/main/kotlin/A.kt", "line": 2}

    def _checkout(self, root: Path) -> None:
        source = root / "m/src/main/kotlin/A.kt"
        source.parent.mkdir(parents=True)
        source.write_text("fun greet() = 1\n", encoding="utf-8")

    def _ledger(self, root: Path) -> dict[str, dict[str, object]]:
        tail = f"> Task :m:compileKotlin\ne: file://{root}/m/src/main/kotlin/A.kt:2:5 This annotation is not repeatable.\n"
        return {
            self.case["id"]: {"id": self.case["id"], "outcome": "COMPILED", "seconds": 5.0,
                              "uses": [["m/src/main/kotlin/A.kt", 3, 9, "USE"]]},
            self.failed["id"]: {"id": self.failed["id"], "outcome": "COMPILE_FAILED", "seconds": 4.0, "tail": tail},
        }

    def test_frozen_probes_drop_timing_and_keep_the_first_error_relative_to_the_checkout(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            self._checkout(root)
            files = co.scope_files(root, ["m/src/main/"])
            document = co.freeze([self.case, self.failed], self._ledger(root), {"revision": "r"}, [":m:compileKotlin"],
                                 ["m/src/main/"], files, root)
            self.assertEqual(
                [{"id": self.case["id"], "outcome": "COMPILED", "uses": [["m/src/main/kotlin/A.kt", 3, 9, "USE"]]},
                 {"id": self.failed["id"], "outcome": "COMPILE_FAILED",
                  "reason": "e: m/src/main/kotlin/A.kt:2:5 This annotation is not repeatable."}],
                document["probes"],
            )
            self.assertEqual(co.scope_digest(["m/src/main/kotlin/A.kt"]), document["scope_sha256"])

    def test_a_ledger_without_every_case_cannot_be_frozen(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            self._checkout(root)
            ledger = self._ledger(root)
            del ledger[self.failed["id"]]
            with self.assertRaises(SystemExit):
                co.freeze([self.case, self.failed], ledger, {}, [], ["m/src/main/"], [], root)

    def test_a_changed_probe_or_a_changed_scope_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            self._checkout(root)
            files = co.scope_files(root, ["m/src/main/"])
            document = co.freeze([self.case, self.failed], self._ledger(root), {}, [], ["m/src/main/"], files, root)
            path = root / "frozen.json"
            path.write_text(json.dumps(document), encoding="utf-8")
            probes, _ = co.frozen_probes(path, root)
            self.assertEqual({self.case["id"], self.failed["id"]}, set(probes))
            (root / "m/src/main/kotlin/B.kt").write_text("fun other() = 2\n", encoding="utf-8")
            with self.assertRaises(SystemExit):
                co.frozen_probes(path, root)
            (root / "m/src/main/kotlin/B.kt").unlink()
            document["probes"][0]["uses"] = []
            path.write_text(json.dumps(document), encoding="utf-8")
            with self.assertRaises(SystemExit):
                co.frozen_probes(path, root)


if __name__ == "__main__":
    unittest.main()
