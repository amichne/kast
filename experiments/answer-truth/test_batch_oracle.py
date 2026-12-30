"""Rules of the batch oracle, with source text in place of a checkout and a compiler."""

from __future__ import annotations

import unittest
from pathlib import Path

import batch_oracle as bo
import compiler_oracle as oracle

FILE = "lib/src/main/kotlin/A.kt"
TEST = "lib/src/test/kotlin/ATest.kt"
ROOT = Path("/work")
SOURCE = [
    "interface A {",
    "    fun <T : Any> name(x: T): Int",
    "    @Deprecated(\"old\")",
    "    @JvmName(\"y\")",
    "    fun old() = 1",
    "    // fun comment() = 1",
    "}",
    "class B : A { override fun <T : Any> name(x: T) = helper() }",
    "private fun helper() = 1",
]


class DeclaredTest(unittest.TestCase):
    def test_overrides_are_marked_and_deprecated_functions_and_comments_are_not(self) -> None:
        found = bo.declared({FILE: SOURCE})
        self.assertEqual([("name", 2, False), ("name", 8, True), ("helper", 9, False)],
                         [(f.name, f.line, f.is_override) for f in found])

    def test_a_deprecation_that_spans_lines_is_found_and_a_call_above_is_no_annotation(self) -> None:
        spans = ["@Deprecated(", '    "use other :)",', "    ReplaceWith(\"other()\"),", ")", "@JvmStatic", "context(scope: Scope)", "fun old() = 1"]
        self.assertEqual((), bo.declared({FILE: spans}))
        apart = ["@Deprecated(", '    "x"', ")", "val old = 1", "val y = call(", "    2", ")", "fun kept() = 1"]
        self.assertEqual(["kept"], [f.name for f in bo.declared({FILE: apart})])

    def test_a_deprecation_above_a_comment_is_found(self) -> None:
        lines = ['@Deprecated("x", ReplaceWith("fun f(a)"))', "/**", " * one (two", " */", "fun old() = 1", "", "/** of new */", "fun new() = 2"]
        self.assertEqual(["new"], [f.name for f in bo.declared({"A.kt": lines})])

    def test_a_header_inside_a_string_is_no_function(self) -> None:
        files = {"A.kt": ["fun real() =", "    error(\"Removed: 'fun gone(a: Int)'\")", 'fun other(a: String = "fun x(") = a']}
        found = bo.declared(files)
        self.assertEqual(["real", "other"], [f.name for f in found])
        self.assertTrue(bo.mark(files, found)["A.kt"][2].startswith("@Deprecated("))

    def test_each_function_has_its_own_mark_and_no_line_moves(self) -> None:
        marked = bo.mark({FILE: SOURCE}, bo.declared({FILE: SOURCE}))[FILE]
        self.assertEqual(len(SOURCE), len(marked))
        self.assertEqual(f'    @Deprecated("{oracle.MARK}-0") fun <T : Any> name(x: T): Int', marked[1])
        self.assertIn(f'override @Deprecated("{oracle.MARK}-1") fun', marked[7])


class ParseTest(unittest.TestCase):
    def setUp(self) -> None:
        self.functions = bo.declared({FILE: SOURCE})
        self.marked = bo.mark({FILE: SOURCE}, self.functions)

    def parse(self, *warnings: tuple[str, int, int, int]) -> dict[str, frozenset[oracle.Use]]:
        output = "\n".join(f"w: file://{ROOT}/{path}:{line}:{column} 'fun f()' is deprecated. {oracle.MARK}-{number}."
                           for path, line, column, number in warnings)
        lines = {1: "import a.helper", 2: "val x = ::helper", 3: "helper()"}
        probes = bo.parse(output, ROOT, self.functions, self.marked, lambda _, line: lines[line])
        return {p.id: p.uses for p in probes}

    def test_the_number_and_not_the_name_selects_the_function(self) -> None:
        uses = self.parse((TEST, 3, 1, 1))
        self.assertEqual(frozenset(), uses[f"{FILE}:2:name"])
        self.assertEqual(1, len(uses[f"{FILE}:8:name"]))

    def test_the_warnings_of_old_and_new_compilers_give_the_same_place(self) -> None:
        for raw in ("w: file:///r/a/A.kt:12:5 'f' is deprecated. m", "w: /r/a/A.kt: (12, 5): 'f' is deprecated. m"):
            found = oracle._KOTLIN_WARNING.match(raw)
            self.assertEqual({"path": "/r/a/A.kt", "line": "12", "column": "5", "message": "'f' is deprecated. m"}, found and found.groupdict())

    def test_a_use_inside_a_marked_line_is_read_at_the_column_of_the_compiler(self) -> None:
        column = self.marked[FILE][7].index("helper") + 1
        (use,) = self.parse((FILE, 8, column, 2))[f"{FILE}:9:helper"]
        self.assertIs(oracle.UseKind.USE, use.kind)

    def test_imports_and_callable_references_keep_their_kind(self) -> None:
        kinds = {use.line: use.kind for use in self.parse((TEST, 1, 10, 2), (TEST, 2, 11, 2), (TEST, 3, 1, 2))[f"{FILE}:9:helper"]}
        self.assertEqual({1: oracle.UseKind.IMPORT, 2: oracle.UseKind.CALLABLE_REFERENCE, 3: oracle.UseKind.USE}, kinds)


class DifferenceTest(unittest.TestCase):
    def probe(self, *uses: tuple[str, int, int]) -> oracle.Compiled:
        return oracle.Compiled("a", frozenset(oracle.Use(p, l, c, oracle.UseKind.USE) for p, l, c in uses))

    def test_a_moved_column_and_a_java_line_are_no_difference_but_a_lost_line_is(self) -> None:
        single = [self.probe((TEST, 3, 9))]
        self.assertEqual((1, {}), bo.differences([self.probe((TEST, 3, 40))], [self.probe((TEST, 3, 9), ("A.java", 1, 1))]))
        self.assertEqual((1, {"a": [[], [f"{TEST}:3 USE"]]}), bo.differences([self.probe()], single))


if __name__ == "__main__":
    unittest.main()
