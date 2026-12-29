"""Use javac itself to distinguish calls that share a name, arity, receiver and line."""

import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import overload_oracle as oracle
import overload_workspaces as workspaces
from overload_migration import Batch, Edit

HERE = Path(__file__).resolve().parent


class SelectionTest(unittest.TestCase):
    def test_modified_workspaces_cannot_supply_the_agent_or_the_grader(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fixture(root)
            workspaces.commit(root, "test")
            tree = workspaces.git(root, "rev-parse", "HEAD^{tree}").decode().strip()
            workspaces.clean(root, tree)
            (root / "src/test/java/Use.java").write_text("class Use {}\n")
            with self.assertRaises(ValueError):
                workspaces.clean(root, tree)
            workspaces.commit(root, "edited")
            with self.assertRaises(ValueError):
                workspaces.clean(root, tree)

    def test_one_live_sibling_with_matching_arity_stays_and_same_line_does_not_inflate_the_floor(self) -> None:
        def select(last: int) -> tuple:
            rows = []
            for i, count in enumerate((70, 15, 14, 13, 12, last), 1):
                key = f"src/main/java/A.java\t{i}\tadd"
                rows.append(f"D\t{key}\tA\t0\t1\t3\t1\tT{i}")
                for line in range(count):
                    rows.append(f"U\t{key}\tsrc/test/java/Use.java\t{i * 100 + line}\t1\ttrue")
                rows.append(f"U\t{key}\tsrc/test/java/Use.java\t{i * 100}\t11\ttrue")
            return oracle.select("tiny", oracle.read(rows))

        batch, = select(3)
        self.assertEqual("tiny-add", batch.name)
        self.assertEqual([2, 3, 4, 5, 6], [t.line for _, t in batch.labelled])
        self.assertEqual(71, batch.untouched)
        self.assertEqual(62, len(batch.edits))
        # 56 distinct lines would be too few. Leave the next eligible sibling out instead.
        batch, = select(2)
        self.assertEqual([1, 3, 4, 5, 6], [t.line for _, t in batch.labelled])


def fixture(root: Path) -> None:
    for folder in ("src/main/java", "src/test/java", "build"):
        (root / folder).mkdir(parents=True)
    (root / "build/test.cp").write_text("")
    (root / "src/main/java/Api.java").write_text(
        "public final class Api {\n"
        "  public void add(Integer i) {}\n"
        "  public void add(Number i) {}\n"
        "  public void add(String s) {}\n"
        "  @Deprecated public void add(boolean b) {}\n"
        "}\n"
    )
    (root / "src/test/java/Use.java").write_text(
        "class Use { void f(Api a, Number i) {\n"
        '  /* 🍰 */ a.add(1); a.add(i); a.add("x"); a.add(true);\n'
        "  java.util.function.Consumer<String> ref = a::add;\n"
        "} }\n"
    )


@unittest.skipUnless(shutil.which("javac"), "a JDK is required")
class CompilerTest(unittest.TestCase):
    def test_call_graph_resolves_overloads_and_distinguishes_lambdas_from_inner_methods(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fixture(root)
            (root / "src/test/java/Test.java").write_text("package org.junit; public @interface Test {}\n")
            (root / "src/test/java/Use.java").write_text(
                "class Use {\n"
                "  @org.junit.Test public void test() {\n"
                "    Runnable viaLambda = () -> helper();\n"
                "    Runnable ref = this::helper;\n"
                "    Object obj = new Object() {\n"
                "      public String toString() { new Api().add(1); return null; }\n"
                "    };\n"
                "  }\n"
                "  private void helper() { new Api().add((Number) 1); }\n"
                "}\n"
            )
            command = ["java", str(HERE / "ApiBindings.java"), "--graph"]
            rows = subprocess.check_output(command, cwd=root, text=True).splitlines()
            file, api = "src/test/java/Use.java", "src/main/java/Api.java"
            self.assertIn(f"D\t{file}:2\ttest\ttrue", rows)
            self.assertIn(f"D\t{file}:9\thelper\tfalse", rows)
            self.assertCountEqual([f"C\t{file}:2\t{file}:9\t3", f"C\t{file}:6\t{api}:2\t6",
                                   f"C\t{file}:9\t{api}:3\t9"], [line for line in rows if line.startswith("C\t")])

    def test_compatibility_api_compiles_a_miss_but_not_a_wrong_type(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fixture(root)
            command = ["java", str(HERE / "ApiBindings.java")]
            methods = oracle.read(subprocess.check_output(command, cwd=root, text=True).splitlines())
            batch = Batch("tiny-add", oracle.targets(methods[:2]), 1)
            api = root / "api"
            oracle.prepare_api(root, api, methods, [batch])
            self.assertTrue(oracle.compiles(api, batch, batch.edits))
            self.assertTrue(oracle.compiles(api, batch, frozenset()))
            integer, number = sorted(batch.edits)
            self.assertFalse(oracle.compiles(api, batch, frozenset([integer, Edit(number.site, "F01")])))
            self.assertTrue(oracle.compiles(api, batch, frozenset([Edit(integer.site, "F02"), number])))
            self.assertNotIn("addFor", (root / "src/main/java/Api.java").read_text())

    def test_uses_are_distinct_and_a_compile_error_refuses_the_key(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fixture(root)
            command = ["java", str(HERE / "ApiBindings.java")]
            output = subprocess.check_output(command, cwd=root, text=True)
            uses = [r.split("\t") for r in output.splitlines() if r.startswith("U\t")]
            self.assertEqual([("2", "13"), ("3", "23"), ("4", "33")], [(r[2], r[6]) for r in uses])
            self.assertTrue(all(r[5] == "2" and r[-1] == "true" for r in uses))
            test = root / "src/test/java/Use.java"
            test.write_text(test.read_text().replace("a.add(1)", "a.absent(1)"))
            result = subprocess.run(command, cwd=root, capture_output=True, text=True)
            self.assertNotEqual(0, result.returncode)
            self.assertEqual("", result.stdout)
            self.assertIn("absent", result.stderr)
