"""Check the bytecode call-site oracle against compiled Kotlin and expectations derived by hand.

`fixtures/callsite-oracle` holds a small Kotlin source tree, its `javap` output and the call sites of each declaration.
To compile it
again, run `kotlinc src/sample/*.kt -d out` with kotlinc 2.4.21 and JDK 25, then
`cd out && javap -c -l -p -s $(find sample -name '*.class' | sort) > ../javap.txt`. `expected.json` comes from the source
text, and `javap` gave only the descriptors and the lines of calls that span lines. A call through a synthetic `access$`
method counts at the line that calls the accessor.
"""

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
    SourceMap,
    parse_javap,
    parse_javap_sets,
    parse_source_map,
    report_row,
    source_debug_extension,
)

SAMPLE = Path(__file__).resolve().parents[2] / "fixtures/callsite-oracle"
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

    def test_a_comma_in_a_class_name_belongs_to_the_name(self) -> None:
        from callsite_oracle import _read
        text = 'Compiled from "T.kt"\nfinal class p.T$one, two$1 extends q.L implements q.F<A, B>, q.G {\n}\n'
        self.assertEqual(_read(text)[1], {"p/T$one, two$1": ["q/L", "q/F", "q/G"]})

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


def _class_file(attributes: list[tuple[str, bytes]]) -> bytes:
    """A minimal class file with a Long constant, one field, one method and the given class attributes.

    The Long takes two constant-pool slots, and the field and method each carry one attribute,
    so a reader that miscounts slots or member attributes cannot reach the class attributes.
    """
    pool: list[bytes] = []

    def utf8(text: str) -> int:
        data = text.encode()
        pool.append(b"\x01" + len(data).to_bytes(2) + data)
        return len(pool) + sum(1 for entry in pool[:-1] if entry[0] in (5, 6))

    def index_after(entry: bytes) -> int:
        pool.append(entry)
        return len(pool) + sum(1 for item in pool[:-1] if item[0] in (5, 6))

    this_name = utf8("p/A")
    this_class = index_after(b"\x07" + this_name.to_bytes(2))
    super_name = utf8("java/lang/Object")
    super_class = index_after(b"\x07" + super_name.to_bytes(2))
    index_after(b"\x05" + (7).to_bytes(8))
    member, code = utf8("x"), utf8("Code")
    names = {name: utf8(name) for name, _ in attributes}
    count = len(pool) + sum(1 for entry in pool if entry[0] in (5, 6)) + 1
    body = b"".join(pool)
    one_member = (1).to_bytes(2) + b"\x00\x01" + member.to_bytes(2) + member.to_bytes(2)
    one_member += (1).to_bytes(2) + code.to_bytes(2) + (3).to_bytes(4) + b"abc"
    class_attributes = len(attributes).to_bytes(2) + b"".join(
        names[name].to_bytes(2) + len(value).to_bytes(4) + value for name, value in attributes
    )
    return (
        b"\xca\xfe\xba\xbe" + (0).to_bytes(2) + (65).to_bytes(2) + count.to_bytes(2) + body
        + b"\x00\x21" + this_class.to_bytes(2) + super_class.to_bytes(2) + (0).to_bytes(2)
        + one_member + one_member + class_attributes
    )


# The map that kotlinc 2.4 wrote for a lambda that a test passes to an inline function in http4k:
# output lines 1 to 427 are the inline function's own file, and line 428 is the test's line 341.
HTTP4K_SMAP = """SMAP
lensSpec.kt
Kotlin
*S Kotlin
*F
+ 1 lensSpec.kt
org/http4k/lens/LensSpecKt$composite$2
+ 2 BiDiLensSpecTest.kt
org/http4k/lens/BiDiLensSpecTest
*L
1#1,427:1
341#2:428
*E
"""


class CorrectionRuleTests(unittest.TestCase):
    def test_the_last_table_entry_at_a_shared_offset_holds_the_call(self) -> None:
        # http4k `val LINK = map(...)` then `.defaulted(...)`: the table lists line 80, then line 67, at offset 157.
        text = """Compiled from "Header.kt"
public final class p.Header {
  static {};
    descriptor: ()V
    Code:
       0: invokestatic  #1                  // Method map:()V
       3: return
    LineNumberTable:
      line 80: 0
      line 67: 0
  public static final void map();
    descriptor: ()V
    Code:
       0: return
    LineNumberTable:
      line 5: 0
}
"""
        methods = parse_javap(text, "src", lambda _: 100)
        self.assertEqual({Site("src/p/Header.kt", 67)}, oracle_sites(Declaration("map", "src/p/Header.kt", 5, 5), methods, "m"))

    def test_a_source_map_resolves_each_output_line_of_its_kotlin_stratum(self) -> None:
        source_map = parse_source_map(HTTP4K_SMAP)
        assert source_map is not None
        self.assertEqual(("BiDiLensSpecTest.kt", "org/http4k/lens/BiDiLensSpecTest", 341), source_map.resolve(428))
        self.assertEqual(("lensSpec.kt", "org/http4k/lens/LensSpecKt$composite$2", 427), source_map.resolve(427))
        self.assertIsNone(source_map.resolve(429))

    def test_a_repeated_range_gives_each_input_line_its_increment_of_output_lines(self) -> None:
        text = "SMAP\nA.kt\nKotlin\n*S Kotlin\n*F\n+ 1 A.kt\np/A\n+ 2 B.kt\np/B\n*L\n1#1,9:1\n10#2,3:100,2\n20:200\n*E\n"
        source_map = parse_source_map(text)
        assert source_map is not None
        resolved = {line: source_map.resolve(line) for line in (100, 101, 102, 105, 200)}
        self.assertEqual(
            {100: ("B.kt", "p/B", 10), 101: ("B.kt", "p/B", 10), 102: ("B.kt", "p/B", 11),
             105: ("B.kt", "p/B", 12), 200: ("B.kt", "p/B", 20)},
            resolved,
        )
        self.assertIsNone(source_map.resolve(106))

    def test_a_map_without_a_kotlin_stratum_is_no_map(self) -> None:
        self.assertIsNone(parse_source_map("SMAP\nA.kt\nJava\n*S Java\n*F\n1 A.kt\n*L\n1:1\n*E\n"))

    def test_the_class_file_reader_finds_the_source_debug_extension_after_the_members(self) -> None:
        data = _class_file([("Deprecated", b""), ("SourceDebugExtension", HTTP4K_SMAP.encode())])
        self.assertEqual(HTTP4K_SMAP, source_debug_extension(data))
        self.assertIsNone(source_debug_extension(_class_file([("Deprecated", b"")])))
        with self.assertRaises(ValueError):
            source_debug_extension(b"\x00" * 16)

    def test_a_mapped_inlined_line_is_a_call_site_in_the_file_the_map_names(self) -> None:
        text = """Compiled from "Spec.kt"
public final class p.Test$$inlined$composite$1 {
  public final void invoke();
    descriptor: ()V
    Code:
       0: invokestatic  #1                  // Method p/SpecKt.int:()V
       3: invokestatic  #2                  // Method p/SpecKt.int:()V
       6: return
    LineNumberTable:
      line 30: 0
      line 31: 3
      line 2: 6
}
Compiled from "Spec.kt"
public final class p.SpecKt {
  public static final void int();
    descriptor: ()V
    Code:
       0: return
    LineNumberTable:
      line 5: 0
}
"""
        counts = {"src/p/Spec.kt": 20, "src/p/Test.kt": 10}
        # Line 30 maps into the program's test file; line 31 maps into a file outside the program.
        smap = SourceMap({1: ("Spec.kt", "p/SpecKt"), 2: ("Test.kt", "p/Test"), 3: ("Strings.kt", "kotlin/text/StringsKt")},
                         ((1, 1, 20, 1, 1), (7, 2, 1, 30, 1), (40, 3, 1, 31, 1)))
        methods = parse_javap_sets([(text, "src")], lambda path: counts.get(path, 0), source_map=lambda _owner: smap)
        declaration = Declaration("int", "src/p/Spec.kt", 5, 5)
        self.assertEqual({Site("src/p/Test.kt", 7)}, oracle_sites(declaration, methods, "m"))
        # Without a map, a line past the end of the file is still never a call site.
        self.assertEqual(set(), oracle_sites(declaration, parse_javap_sets([(text, "src")], lambda path: counts.get(path, 0)), "m"))

    def test_a_call_through_an_inheriting_class_reaches_the_declaration_through_its_forwarders(self) -> None:
        declared = MethodId("p/Injector", "inject", "(Ljava/lang/Object;)Ljava/lang/Object;")
        specialized = MethodId("p/BodyLens", "inject", "(Ljava/lang/String;)Ljava/lang/String;")
        bridge = MethodId("p/BodyLens", "inject", "(Ljava/lang/Object;)Ljava/lang/Object;")
        lines = {
            ("src/p/Injector.kt", 3): "    fun inject(value: Any): Any = invoke(value)",
            ("src/p/BodyLens.kt", 4): ") : Injector, Lens(metas) {",
            ("src/p/BodyTest.kt", 9): "        body.inject(\"hello\")",
        }
        methods = [
            JvmMethod(declared, "src/p/Injector.kt", (3,), ()),
            # The specialized override calls the inherited default; the bridge calls the override.
            JvmMethod(specialized, "src/p/BodyLens.kt", (4,), ((declared, 4),), supertypes=frozenset({"p/Injector", "p/Lens"})),
            JvmMethod(bridge, "src/p/BodyLens.kt", (4,), ((specialized, 4),), supertypes=frozenset({"p/Injector", "p/Lens"})),
            JvmMethod(MethodId("p/BodyTest", "roundTrip", "()V"), "src/p/BodyTest.kt", (9, 10), ((bridge, 9),)),
        ]
        read = lambda path, line: lines.get((path, line), "")  # noqa: E731
        declaration = Declaration("inject", "src/p/Injector.kt", 3, 3)
        self.assertEqual({Site("src/p/BodyTest.kt", 9)}, oracle_sites(declaration, methods, "m", read))

    def test_a_one_line_function_that_calls_an_unrelated_class_is_a_caller_not_a_forwarder(self) -> None:
        # http4k `PrintRequestAndResponse.invoke` calls `PrintRequest(...)` on its body line, which never spells `invoke`.
        declared = MethodId("p/PrintRequest", "invoke", "()Lp/Filter;")
        both = MethodId("p/PrintBoth", "invoke", "()Lp/Filter;")
        lines = {
            ("src/p/Debug.kt", 3): "        operator fun invoke(): Filter = Tap { }",
            ("src/p/Debug.kt", 8): "            PrintRequest().then(PrintResponse())",
            ("src/p/Debug.kt", 12): "    PrintBoth().then(this)",
        }
        methods = [
            JvmMethod(declared, "src/p/Debug.kt", (3,), ()),
            JvmMethod(both, "src/p/Debug.kt", (8,), ((declared, 8),), supertypes=frozenset({"java/lang/Object"})),
            JvmMethod(MethodId("p/DebugKt", "debug", "()Lp/Handler;"), "src/p/Debug.kt", (12,), ((both, 12),)),
        ]
        read = lambda path, line: lines.get((path, line), "")  # noqa: E731
        declaration = Declaration("invoke", "src/p/Debug.kt", 3, 3)
        self.assertEqual({Site("src/p/Debug.kt", 8)}, oracle_sites(declaration, methods, "m", read))

    def test_parsed_methods_carry_every_declared_type_above_their_owner(self) -> None:
        text = """Compiled from "A.kt"
public interface p.Top {
}
Compiled from "A.kt"
public interface p.Middle extends p.Top {
}
Compiled from "A.kt"
public final class p.Leaf implements p.Middle {
  public void run();
    descriptor: ()V
    Code:
       0: return
    LineNumberTable:
      line 3: 0
}
"""
        leaf = next(method for method in parse_javap(text, "src", lambda _: 5) if method.identity.name == "run")
        self.assertEqual(frozenset({"p/Middle", "p/Top"}), leaf.supertypes)


if __name__ == "__main__":
    unittest.main()
