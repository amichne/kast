"""Check the bytecode call-site oracle against compiled Kotlin and hand-derived expectations."""

from __future__ import annotations

import json
import unittest
from pathlib import Path
from typing import Any

from callsite_oracle import (
    AMBIGUOUS,
    LOCATED,
    NOT_LOCATED,
    Declaration,
    JvmMethod,
    MethodId,
    Site,
    jvm_methods,
    locate,
    oracle_sites,
    parse_javap,
    parse_javap_sets,
    report_row,
)

SAMPLE = Path(__file__).resolve().parent / "oracle-sample"
# A plain `kotlinc` build names its module `main`, which suffixes `internal` members.
MODULE = "main"


def _line_count(path: str) -> int:
    source = SAMPLE / path
    return len(source.read_text(encoding="utf-8").splitlines()) if source.is_file() else 0


def _expected() -> list[dict[str, Any]]:
    document: dict[str, Any] = json.loads((SAMPLE / "expected.json").read_text(encoding="utf-8"))
    return document["declarations"]


METHODS = parse_javap((SAMPLE / "javap.txt").read_text(encoding="utf-8"), "src", _line_count)
SCORED = [row for row in _expected() if not row["inline"]]


def _declaration(row: dict[str, Any]) -> Declaration:
    return Declaration(
        row["name"], row["file"], row["first"], row["last"], row.get("owner"), row.get("kind")
    )


# The snippets below follow javap's layout. Each isolates one rule with explicit values.
CALLER = """Compiled from "Caller.kt"
public final class p.Caller {
  public final void run();
    descriptor: ()V
    Code:
       0: aload_0
       1: invokevirtual #1                  // Method helper:()V
       4: aload_0
       5: invokevirtual #2                  // Method p/Child.greet:()V
       8: invokestatic  #3                  // Method p/Caller.inlined:()V
      11: return
    LineNumberTable:
      line 3: 0
      line 4: 4
      line 99: 8
  public final void helper();
    descriptor: ()V
    Code:
       0: return
    LineNumberTable:
      line 7: 0
  public static void helper$default(p.Caller, int, java.lang.Object);
    descriptor: (Lp/Caller;ILjava/lang/Object;)V
    Code:
       0: aload_0
       1: invokevirtual #1                  // Method helper:()V
       4: return
    LineNumberTable:
      line 7: 0
  public static final void access$helper(p.Caller);
    descriptor: (Lp/Caller;)V
    Code:
       0: aload_0
       1: invokevirtual #1                  // Method helper:()V
       4: return
    LineNumberTable:
      line 1: 0
}
Compiled from "Caller.kt"
public class p.Parent {
  public void greet();
    descriptor: ()V
    Code:
       0: return
    LineNumberTable:
      line 10: 0
}
Compiled from "Caller.kt"
public final class p.Child extends p.Parent {
}
"""


def _snippet_methods() -> list[Any]:
    return parse_javap(CALLER, "src", lambda path: 12 if path == "src/p/Caller.kt" else 0)


class CompiledSampleTests(unittest.TestCase):
    def test_spaced_junit_method_names_preserve_the_full_enclosing_caller(self) -> None:
        text = """Compiled from "EditorConfigResolverTest.kt"
public final class p.EditorConfigResolverTest {
  public final void overrides blockIndent based on editorconfig indent_size();
    descriptor: ()V
  public final void doesn't override blockIndent based on editorconfig indent_size();
    descriptor: ()V
  public final void Parsing errors are reported (stdin)();
    descriptor: ()V
  public final void Parsing errors are reported (file)();
    descriptor: ()V
}
"""
        methods = parse_javap(text, "src", lambda _: 1)
        self.assertEqual(
            [
                "overrides blockIndent based on editorconfig indent_size",
                "doesn't override blockIndent based on editorconfig indent_size",
                "Parsing errors are reported (stdin)",
                "Parsing errors are reported (file)",
            ],
            [method.identity.name for method in methods],
        )

    def test_a_generic_class_header_keeps_its_own_owner_source_and_parents(self) -> None:
        # Real javap headers: type parameters hold spaces, so the class name is not one token.
        text = """Compiled from "Delete.java"
public class a.delete.Delete {
  public void run();
    descriptor: ()V
    Code:
       0: return
    LineNumberTable:
      line 3: 0
}
Compiled from "From.java"
public abstract class a.domain.From<O, T> extends a.domain.Path<T> implements a.domain.Join<O, T>, a.domain.Named {
  public a.domain.Path<T> resolve(a.domain.Path<T>);
    descriptor: (La/domain/Path;)La/domain/Path;
    Code:
       0: aload_0
       1: invokevirtual #1                  // Method a/domain/Path.name:()V
       4: areturn
    LineNumberTable:
      line 7: 0
}
public final class a.domain.NoSource {
  public void lost();
    descriptor: ()V
    Code:
       0: return
}
"""
        methods = parse_javap(text, "", lambda _: 20)
        self.assertEqual(
            [(method.identity.owner, method.identity.name, method.path) for method in methods],
            [("a/delete/Delete", "run", "a/delete/Delete.java"),
             ("a/domain/From", "resolve", "a/domain/From.java")],
        )

    def test_a_generic_class_header_names_each_parent_once(self) -> None:
        from callsite_oracle import _read
        text = ("Compiled from \"From.java\"\n"
                "public abstract class a.From<O, T> extends a.Path<T> implements a.Join<O, T>, a.Named {\n}\n")
        self.assertEqual(_read(text)[1], {"a/From": ["a/Path", "a/Join", "a/Named"]})

    def test_a_property_without_its_kind_is_not_located(self) -> None:
        # Without the kind the oracle looks for a method named `unitSize` and finds none.
        declaration = Declaration("unitSize", "src/sample/Shapes.kt", 31, 31)
        self.assertEqual(NOT_LOCATED, locate(declaration, METHODS, MODULE)[0])

    def test_compiled_sample_matches_sites_derived_from_source(self) -> None:
        for row in SCORED:
            with self.subTest(declaration=f"{row['name']}@{row['first']}"):
                declaration = _declaration(row)
                self.assertEqual(LOCATED, locate(declaration, METHODS, MODULE)[0])
                sites = oracle_sites(declaration, METHODS, MODULE)
                self.assertEqual(sorted(row["callSites"]), sorted(str(site) for site in sites))

    def test_compiled_sample_maps_each_declaration_to_its_jvm_methods(self) -> None:
        for row in SCORED:
            with self.subTest(declaration=f"{row['name']}@{row['first']}"):
                declaration = _declaration(row)
                identities = {method.identity for method in jvm_methods(declaration, METHODS, MODULE)}
                self.assertEqual({MethodId(**method) for method in row["jvmMethods"]}, identities)

    def test_sample_covers_shared_names_and_an_inline_declaration(self) -> None:
        names = [row["name"] for row in SCORED]
        self.assertTrue(any(names.count(name) > 1 for name in names))
        self.assertTrue(any(row["inline"] for row in _expected()))

    def test_same_named_bodiless_members_without_an_owner_are_ambiguous(self) -> None:
        declaration = Declaration("label", "src/sample/Shapes.kt", 6, 6)
        self.assertEqual((AMBIGUOUS, []), locate(declaration, METHODS, MODULE))
        self.assertIsNone(report_row(declaration, METHODS, MODULE)["callSites"])

    def test_a_located_declaration_without_callers_answers_an_empty_list(self) -> None:
        declaration = Declaration("label", "src/sample/Shapes.kt", 18, 18, "sample/Tagged")
        row = report_row(declaration, METHODS, MODULE)
        self.assertEqual((LOCATED, []), (row["status"], row["callSites"]))

    def test_a_declaration_without_a_jvm_method_is_not_located(self) -> None:
        # `private val side` in Square's constructor compiles to a field with no accessor; a local
        # variable compiles to a slot. Neither has a method, so neither gets an empty answer.
        declaration = Declaration("side", "src/sample/Shapes.kt", 9, 9)
        self.assertEqual(NOT_LOCATED, locate(declaration, METHODS, MODULE)[0])


class JavapRuleTests(unittest.TestCase):
    def test_a_call_without_an_owner_belongs_to_the_printed_class(self) -> None:
        sites = oracle_sites(Declaration("helper", "src/p/Caller.kt", 7, 8), _snippet_methods(), "m")
        self.assertEqual({Site("src/p/Caller.kt", 3)}, sites)

    def test_bridges_and_accessors_add_no_sites(self) -> None:
        methods = _snippet_methods()
        callers = {
            method.identity.name
            for method in methods
            for target, _ in method.calls
            if target == MethodId("p/Caller", "helper", "()V")
        }
        self.assertEqual({"run", "helper$default", "access$helper"}, callers)
        self.assertEqual(
            {Site("src/p/Caller.kt", 3)},
            oracle_sites(Declaration("helper", "src/p/Caller.kt", 7, 8), methods, "m"),
        )

    def test_a_call_through_a_subclass_resolves_to_the_declaring_class(self) -> None:
        sites = oracle_sites(Declaration("greet", "src/p/Caller.kt", 10, 10), _snippet_methods(), "m")
        self.assertEqual({Site("src/p/Caller.kt", 4)}, sites)

    def test_a_line_past_the_end_of_the_file_is_not_a_call_site(self) -> None:
        run = next(method for method in _snippet_methods() if method.identity.name == "run")
        self.assertTrue(all(line <= 12 for _, line in run.calls))
        self.assertEqual(2, len(run.calls))

    def test_a_declaration_outside_the_file_or_range_is_not_located_and_has_no_answer(self) -> None:
        methods = _snippet_methods()
        for declaration in (
            Declaration("helper", "src/p/Other.kt", 7, 8),
            Declaration("helper", "src/p/Caller.kt", 1, 2),
        ):
            with self.subTest(declaration=declaration):
                self.assertEqual((NOT_LOCATED, []), locate(declaration, methods, "m"))
                row = report_row(declaration, methods, "m")
                self.assertEqual(NOT_LOCATED, row["status"])
                self.assertIsNone(row["callSites"])

    def test_a_call_through_an_accessor_counts_at_the_accessor_call(self) -> None:
        target = MethodId("p/Owner", "secret", "()I")
        accessor = MethodId("p/Owner", "access$secret", "(Lp/Owner;)I")
        methods = [
            JvmMethod(target, "src/p/Owner.kt", (3,), ()),
            JvmMethod(accessor, "src/p/Owner.kt", (1,), ((target, 1),)),
            JvmMethod(MethodId("p/Owner$Companion", "peek", "()I"), "src/p/Owner.kt", (6,), ((accessor, 6),)),
        ]
        sites = oracle_sites(Declaration("secret", "src/p/Owner.kt", 3, 3), methods, "m")
        self.assertEqual({Site("src/p/Owner.kt", 6)}, sites)

    def test_compiler_forwarders_are_not_credited_when_lines_are_readable(self) -> None:
        target = MethodId("p/A", "foo", "(Ljava/lang/String;I)V")
        path = "src/p/A.kt"
        lines = {1: "class A : I {", 5: "    fun foo(a: String, b: Int = 0) {", 8: "    fun foo(a: Int) = foo(a.toString(), a)"}
        methods = [
            JvmMethod(target, path, (5, 6), ()),
            # A generic bridge carries the class header line.
            JvmMethod(MethodId("p/A", "foo", "(Ljava/lang/Object;I)V"), path, (1,), ((target, 1),)),
            # A @JvmOverloads overload carries the declaration's own line.
            JvmMethod(MethodId("p/A", "foo", "(Ljava/lang/String;)V"), path, (5,), ((target, 5),)),
            # A source overload that delegates is a real call.
            JvmMethod(MethodId("p/A", "foo", "(I)V"), path, (8,), ((target, 8),)),
        ]
        declaration = Declaration("foo", path, 5, 6)
        self.assertEqual(
            {Site(path, 1), Site(path, 5), Site(path, 8)}, oracle_sites(declaration, methods, "m")
        )
        read = lambda _path, line: lines.get(line, "")  # noqa: E731
        self.assertEqual({Site(path, 8)}, oracle_sites(declaration, methods, "m", read))

    def test_an_overload_that_calls_an_implicit_invoke_is_a_caller(self) -> None:
        # `ApiKeyAuth { ... }` inside another `invoke` overload never spells `invoke`, and its body spans lines.
        target = MethodId("p/Auth", "invoke", "(Lkotlin/jvm/functions/Function1;)Lp/Filter;")
        path = "src/p/Auth.kt"
        lines = {2: "    operator fun <T> invoke(lens: Lens<T>, validate: (T) -> Boolean)", 3: "    = Auth { req ->", 9: "    }"}
        methods = [
            JvmMethod(target, path, (15,), ()),
            JvmMethod(MethodId("p/Auth", "invoke", "(Lp/Lens;Lkotlin/jvm/functions/Function1;)Lp/Filter;"), path, (3, 9), ((target, 3),)),
        ]
        read = lambda _path, line: lines.get(line, "")  # noqa: E731
        self.assertEqual({Site(path, 3)}, oracle_sites(Declaration("invoke", path, 15, 20), methods, "m", read))

    def test_a_default_impls_forwarder_is_not_a_caller(self) -> None:
        target = MethodId("p/Message", "text", "()Ljava/lang/String;")
        accessor = MethodId("p/Request", "access$text$jd", "(Lp/Request;)Ljava/lang/String;")
        path = "src/p/http.kt"
        lines = {3: "    fun text(): String = body", 8: "interface Request : Message {", 20: "}"}
        methods = [
            JvmMethod(target, path, (3,), ()),
            JvmMethod(accessor, path, (8,), ((target, 8),)),
            # Its lines are the interface header and its end; neither names the declaration.
            JvmMethod(MethodId("p/Request$DefaultImpls", "text", "(Lp/Request;)Ljava/lang/String;"), path, (8, 20), ((accessor, 8),)),
        ]
        read = lambda _path, line: lines.get(line, "")  # noqa: E731
        self.assertEqual(set(), oracle_sites(Declaration("text", path, 3, 3), methods, "m", read))

    def test_source_sets_resolve_calls_across_each_other(self) -> None:
        main = """Compiled from "Parent.kt"
public class p.Parent {
  public void greet();
    descriptor: ()V
    Code:
       0: return
    LineNumberTable:
      line 2: 0
}
Compiled from "Parent.kt"
public final class p.Child extends p.Parent {
}
"""
        test = """Compiled from "ParentTest.kt"
public final class p.ParentTest {
  public final void greets();
    descriptor: ()V
    Code:
       0: aload_0
       1: invokevirtual #1                  // Method p/Child.greet:()V
       4: return
    LineNumberTable:
      line 5: 0
}
"""
        methods = parse_javap_sets([(main, "src/main"), (test, "src/test")], lambda _: 10)
        sites = oracle_sites(Declaration("greet", "src/main/p/Parent.kt", 2, 2), methods, "m")
        self.assertEqual({Site("src/test/p/ParentTest.kt", 5)}, sites)

    def test_a_static_initializer_is_a_caller_and_a_jvm_static_wrapper_is_the_declaration(self) -> None:
        text = """Compiled from "Holder.kt"
public final class p.Holder {
  public static final p.Holder$Companion Companion;
    descriptor: Lp/Holder$Companion;

  public static final p.Holder of(java.lang.String);
    descriptor: (Ljava/lang/String;)Lp/Holder;
    Code:
       0: getstatic     #1                  // Field Companion:Lp/Holder$Companion;
       3: aload_0
       4: invokevirtual #2                  // Method p/Holder$Companion.of:(Ljava/lang/String;)Lp/Holder;
       7: areturn
    LineNumberTable:
      line 9: 0
}
Compiled from "Holder.kt"
public final class p.Holder$Companion {
  public final p.Holder of(java.lang.String);
    descriptor: (Ljava/lang/String;)Lp/Holder;
    Code:
       0: aconst_null
       1: areturn
    LineNumberTable:
      line 4: 0
      line 5: 1
}
Compiled from "User.java"
public interface p.User {
  static {};
    descriptor: ()V
    Code:
       0: ldc           #1                  // String x
       2: invokestatic  #2                  // Method p/Holder.of:(Ljava/lang/String;)Lp/Holder;
       5: putstatic     #3                  // Field held:Lp/Holder;
       8: return
    LineNumberTable:
      line 3: 0
}
"""
        methods = parse_javap(text, "src", lambda _: 12)
        declaration = Declaration("of", "src/p/Holder.kt", 3, 6)
        self.assertEqual(
            {"p/Holder$Companion", "p/Holder"},
            {method.identity.owner for method in jvm_methods(declaration, methods, "m")},
        )
        self.assertEqual({Site("src/p/User.java", 3)}, oracle_sites(declaration, methods, "m"))

    def test_only_the_named_module_suffix_maps_an_internal_member(self) -> None:
        def method(name: str) -> JvmMethod:
            return JvmMethod(MethodId("p/Owner", name, "()V"), "src/p/Owner.kt", (5,), ())

        methods = [method(name) for name in ("audit$main", "audit$other", "audit$local", "audit-x1")]
        mapped = jvm_methods(Declaration("audit", "src/p/Owner.kt", 5, 5), methods, "main")
        self.assertEqual({"audit$main", "audit-x1"}, {found.identity.name for found in mapped})


if __name__ == "__main__":
    unittest.main()
