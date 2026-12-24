import os
import tempfile
import unittest
from pathlib import Path

import site_oracle
import support
from site_oracle import Compiled, CompileFailed, Declaration, NotAnnotatable, TaskError


class MarkTest(unittest.TestCase):
    def test_mark_goes_before_the_named_text_on_the_same_line(self):
        self.assertEqual('    @Deprecated("kast-compiler-oracle") operator fun get(key: String): String? =',
                         site_oracle.mark("    operator fun get(key: String): String? =", "operator fun"))

    def test_mark_is_refused_unless_the_text_occurs_exactly_once(self):
        self.assertIsNone(site_oracle.mark("val a = 1; val b = 2", "val "))
        self.assertIsNone(site_oracle.mark("fun f() = 1", "var "))

    def test_locate_finds_the_header_after_lines_move(self):
        declaration = Declaration.decode(support.task("0" * 40)["declaration"])
        self.assertEqual(5, site_oracle.locate("package demo\n// one\n// two\n\nfun old(): Int = 1\n", declaration))
        self.assertIsNone(site_oracle.locate("fun old(): Int = 2\n", declaration))
        self.assertIsNone(site_oracle.locate("fun old(): Int = 1\nfun old(): Int = 1\n", declaration))

    def test_a_malformed_declaration_is_a_named_error(self):
        raw = support.task("0" * 40)["declaration"]
        for change in ({"line": 0}, {"before": "val "}, {"jvm_names": []}, {"name": ""}):
            with self.subTest(change=change), self.assertRaises(TaskError) as raised:
                Declaration.decode({**raw, **change})
            self.assertEqual("MALFORMED_DECLARATION", raised.exception.name)


class ParseTest(unittest.TestCase):
    def test_old_and_new_kotlin_warnings_and_javac_warnings_are_uses(self):
        root = Path("/work")
        output = "\n".join([
            "w: file:///work/src/A.kt:3:9 'fun old(): Int' is deprecated. kast-compiler-oracle",
            "w: /work/src/B.kt: (5, 9): 'old(): Int' is deprecated. kast-compiler-oracle",
            "w: file:///work/src/B.kt:2:8 'fun old(): Int' is deprecated. kast-compiler-oracle",
            "w: file:///work/src/A.kt:9:1 'fun other(): Int' is deprecated. Use something else",
            "/work/src/C.java:2: warning: [deprecation] getOld() in Api has been deprecated",
            "/work/src/C.java:7: warning: [deprecation] getOther() in Api has been deprecated",
        ])
        lines = {("src/B.kt", 2): "import demo.old as legacy"}
        uses = site_oracle.parse(output, root, ["getOld"], lambda path, line: lines.get((path, line), "val x = old()"))
        self.assertEqual(["src/A.kt:3", "src/B.kt:5", "src/C.java:2"], site_oracle.sites(uses))

    def test_a_site_is_hidden_when_its_line_lacks_the_whole_word(self):
        lines = {"a.kt:1": "val x = old()", "a.kt:2": "val y = holder[0]", "a.kt:3": "val z = oldest()", "C.java:4": "x.getOld();"}
        hidden = site_oracle.hidden(sorted(lines), "old", lambda path, line: lines[f"{path}:{line}"])
        self.assertEqual(["C.java:4", "a.kt:2", "a.kt:3"], hidden)


    def test_a_callable_reference_and_a_java_caller_are_indirect_with_the_name_on_the_line(self):
        root = Path("/work")
        output = "\n".join([
            "w: file:///work/src/A.kt:3:11 'fun old(): Int' is deprecated. kast-compiler-oracle",
            "w: file:///work/src/A.kt:4:11 'fun old(): Int' is deprecated. kast-compiler-oracle",
            "w: file:///work/src/A.kt:5:9 'fun old(): Int' is deprecated. kast-compiler-oracle",
            "/work/src/C.java:2: warning: [deprecation] old() in ApiKt has been deprecated",
        ])
        lines = {("src/A.kt", 3): "val f = ::old", ("src/A.kt", 4): "val x = old()", ("src/A.kt", 5): "val y = holder[0]",
                 ("src/C.java", 2): "int c = ApiKt.old();"}
        read = lambda path, line: lines[(path, line)]
        uses = site_oracle.parse(output, root, ["old"], read)
        self.assertEqual({"src/A.kt:3": ["CALLABLE_REFERENCE"], "src/A.kt:5": ["NAME_ABSENT"], "src/C.java:2": ["JAVA_CALLER"]},
                         site_oracle.indirect(uses, "old", read))


    def test_a_java_use_of_a_class_is_a_site_and_its_java_import_is_not(self):
        root = Path("/work")
        output = "\n".join([
            "/work/src/C.java:1: warning: [deprecation] Old in demo has been deprecated",
            "/work/src/C.java:4: warning: [deprecation] Old in demo has been deprecated",
            "/work/src/C.java:6: warning: [deprecation] Older in demo has been deprecated",
        ])
        lines = {("src/C.java", 1): "import demo.Old;", ("src/C.java", 4): "  @Old int x;", ("src/C.java", 6): "  @Older int y;"}
        uses = site_oracle.parse(output, root, ["Old"], lambda path, line: lines[(path, line)])
        self.assertEqual(["src/C.java:4"], site_oracle.sites(uses))


class ProbeTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name) / "w"
        self.base = support.workspace(self.root)
        self.declaration = Declaration.decode(support.task(self.base)["declaration"])
        self.command = site_oracle.gradle_command(["compileKotlin"])

    def tearDown(self):
        self.directory.cleanup()

    def test_probe_lists_the_compiler_sites_and_restores_the_file(self):
        before = (self.root / "src/Api.kt").read_bytes()
        result, _, _ = site_oracle.probe(self.root, self.declaration, self.command, os.environ)
        self.assertIsInstance(result, Compiled)
        self.assertEqual(support.SITES, site_oracle.sites(result.uses))
        self.assertEqual(before, (self.root / "src/Api.kt").read_bytes())
        self.assertEqual(["src/B.kt:4", "src/C.java:2"], site_oracle.hidden(support.SITES, "old", site_oracle.reader(self.root)))

    def test_probe_reports_a_use_in_the_declaration_file_when_that_file_suppresses_the_warning(self):
        path = self.root / "src/Api.kt"
        text = path.read_text() + '@Suppress("DEPRECATION")\nfun wrapper() = old()\n'
        path.write_text(text)
        result, _, _ = site_oracle.probe(self.root, self.declaration, self.command, os.environ)
        self.assertIn("src/Api.kt:6", site_oracle.sites(result.uses))
        self.assertEqual(text, path.read_text())

    def test_probe_reports_a_use_in_a_file_that_suppresses_the_deprecation_warning(self):
        kotlin = '@file:Suppress("UNUSED", "DEPRECATION")\npackage demo\n\nval s = old()\n'
        java = 'class S {\n  @SuppressWarnings("deprecation")\n  int s = new Api().getOld();\n}\n'
        (self.root / "src/S.kt").write_text(kotlin)
        (self.root / "src/S.java").write_text(java)
        result, _, _ = site_oracle.probe(self.root, self.declaration, self.command, os.environ)
        self.assertEqual(sorted([*support.SITES, "src/S.java:3", "src/S.kt:4"], key=site_oracle.site_key), site_oracle.sites(result.uses))
        self.assertEqual((kotlin, java), ((self.root / "src/S.kt").read_text(), (self.root / "src/S.java").read_text()))

    def test_each_probe_compiles_again(self):
        self.assertIn("--rerun-tasks", self.command)
        self.assertEqual(["--rerun-tasks", "compileKotlin"], self.command[-2:])
        self.assertIn("--offline", self.command)

    def test_a_failed_compile_is_reported_with_its_first_error(self):
        (self.root / "src/Broken.kt").write_text("DOES_NOT_COMPILE\n")
        result, _, _ = site_oracle.probe(self.root, self.declaration, self.command, os.environ)
        self.assertIsInstance(result, CompileFailed)
        self.assertIn("Unresolved reference", result.reason)

    def test_a_changed_header_is_not_annotatable(self):
        (self.root / "src/Api.kt").write_text("package demo\n\nfun old(): Int = 2\n")
        result, _, _ = site_oracle.probe(self.root, self.declaration, self.command, os.environ)
        self.assertIsInstance(result, NotAnnotatable)

    def test_a_missing_java_home_is_a_named_error(self):
        with self.assertRaises(TaskError) as raised:
            site_oracle.build_environment(self.root / "no-jdk", None)
        self.assertEqual("MISSING_JAVA_HOME", raised.exception.name)


if __name__ == "__main__":
    unittest.main()
