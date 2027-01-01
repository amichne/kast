"""Pure rules of the inventory and of the answers that Kast gives, with explicit values."""

from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import answer_truth as at
from callsite_oracle import JvmMethod, MethodId

COMPLETE = {"state": "COMPLETE", "failures": 0, "omissions": 0, "total": 1, "excluded_callback_calls": 0, "gaps": []}


class StratumTest(unittest.TestCase):
    def test_a_shared_name_outranks_the_site_count(self) -> None:
        self.assertEqual(
            [at.Stratum.ZERO, at.Stratum.FEW, at.Stratum.FEW, at.Stratum.MANY, at.Stratum.SHARED],
            [at.stratum_of(0, 1), at.stratum_of(1, 2), at.stratum_of(5, 1), at.stratum_of(6, 1), at.stratum_of(0, 3)],
        )


class WholeProgramTest(unittest.TestCase):
    """Other modules complete the type hierarchy; they add no candidates and no call sites."""

    def test_dependency_classes_are_the_main_class_directories_of_other_modules(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for path in (
                "core/core/build/classes/kotlin/main",
                "core/other/build/classes/kotlin/main",
                "core/other/build/classes/java/main",
                "core/other/build/classes/kotlin/test",
                "core/other/build/tmp/build/classes/kotlin/main",
            ):
                (root / path).mkdir(parents=True)
            self.assertEqual(
                [
                    (root / "core/other/build/classes/java/main", "core/other/src/main/java"),
                    (root / "core/other/build/classes/kotlin/main", "core/other/src/main/kotlin"),
                ],
                at.dependency_classes(root, "core/core"),
            )

    def test_a_source_file_is_found_only_inside_the_module_of_its_root(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for path in ("core/core/src/main/kotlin/a/Spec.kt", "core/other/src/main/kotlin/b/Only.kt"):
                (root / path).parent.mkdir(parents=True, exist_ok=True)
                (root / path).write_text("package x\n", encoding="utf-8")
            find = at._source_index(root, ["core/core/src/main/kotlin", "core/core/src/test/kotlin", "core/other/src/main/kotlin"])
            self.assertEqual("core/core/src/main/kotlin/a/Spec.kt", find("x", "Spec.kt", "core/core/src/test/kotlin"))
            self.assertIsNone(find("x", "Only.kt", "core/core/src/test/kotlin"))
            self.assertEqual("core/other/src/main/kotlin/b/Only.kt", find("x", "Only.kt", "core/other/src/main/kotlin"))

    def test_the_inventory_keeps_only_the_module_candidates_and_sites(self) -> None:
        source = {
            "core/core/src/main/kotlin/p/A.kt": ["package p", "class A {", "    fun greet(): Int {", "        return 1", "    }", "}"],
            "core/core/src/test/kotlin/p/T.kt": ["package p", "class T {", "    fun check() {", "        A().greet()", "    }", "}"],
            "core/other/src/main/kotlin/q/B.kt": ["package q", "class B {", "    fun wave(): Int {", "        A().greet()", "        return 2", "    }", "}"],
        }
        greet = MethodId("p/A", "greet", "()I")
        methods = [
            JvmMethod(greet, "core/core/src/main/kotlin/p/A.kt", (3, 4), ()),
            JvmMethod(MethodId("p/T", "check", "()V"), "core/core/src/test/kotlin/p/T.kt", (4, 5), ((greet, 4),)),
            JvmMethod(MethodId("q/B", "wave", "()I"), "core/other/src/main/kotlin/q/B.kt", (4, 5), ((greet, 4),)),
        ]

        def line_text(path: str, line: int) -> str:
            lines = source.get(path, [])
            return lines[line - 1] if 0 < line <= len(lines) else ""

        candidates, _, _ = at.inventory(methods, lambda path: source.get(path, []), "m", line_text, "core/core")
        # `wave` belongs to another module, and its call to `greet` is outside this module.
        self.assertEqual(
            {"check": (), "greet": ("core/core/src/test/kotlin/p/T.kt:4",)}, {row.name: row.sites for row in candidates}
        )


class AnswerTest(unittest.TestCase):
    def test_a_complete_answer_lists_its_sites(self) -> None:
        stdout = json.dumps({"completeness": COMPLETE, "uses": [{"file": "a.kt", "line": 3, "context": "CODE"}]})
        self.assertEqual(at.Answer(True, frozenset({"a.kt:3"}), None), at.read_answer(0, stdout))

    def test_a_verdict_short_of_complete_qualifies_the_answer(self) -> None:
        stdout = json.dumps({"completeness": {**COMPLETE, "failures": 1}, "uses": []})
        self.assertFalse(at.read_answer(0, stdout).complete)

    def test_each_refusal_shape_names_its_reason(self) -> None:
        cases = {
            '{"type":"RECIPE_REJECTED","failure":"LINE_UNAVAILABLE"}': "recipe:LINE_UNAVAILABLE",
            '{"type":"REJECTED_DOCUMENT","document":{"rejection":{"type":"COMPLETION_UNPROVEN"}}}':
                "kast:COMPLETION_UNPROVEN",
            '{"type":"REJECTED_DOCUMENT","document":{"operation":"source.read","status":"REJECTED",'
            '"reason":"COMPILER_ANALYSIS_UNAVAILABLE"}}': "kast:source.read:COMPILER_ANALYSIS_UNAVAILABLE",
            "not json": "unparseable:exit-10",
        }
        for stdout, reason in cases.items():
            with self.subTest(reason=reason):
                self.assertEqual(at.Answer(False, None, reason), at.read_answer(10, stdout))


if __name__ == "__main__":
    unittest.main()
