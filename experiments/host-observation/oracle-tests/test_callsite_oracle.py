"""Check the bytecode call-site oracle against compiled Kotlin and hand-derived expectations."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest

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
    report_row,
)

SAMPLE = Path(__file__).resolve().parent / "sample"
# A plain `kotlinc` build names its module `main`, which suffixes `internal` members.
MODULE = "main"


def _line_count(path: str) -> int:
    source = SAMPLE / path
    return len(source.read_text(encoding="utf-8").splitlines()) if source.is_file() else 0


def _expected() -> list[dict[str, Any]]:
    document: dict[str, Any] = json.loads((SAMPLE / "expected.json").read_text(encoding="utf-8"))
    return document["declarations"]


METHODS = parse_javap((SAMPLE / "javap.txt").read_text(encoding="utf-8"), "src", _line_count)


def test_spaced_junit_method_names_preserve_the_full_enclosing_caller() -> None:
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
    assert [method.identity.name for method in methods] == [
        "overrides blockIndent based on editorconfig indent_size",
        "doesn't override blockIndent based on editorconfig indent_size",
        "Parsing errors are reported (stdin)",
        "Parsing errors are reported (file)",
    ]


SCORED = [row for row in _expected() if not row["inline"]]


def _declaration(row: dict[str, Any]) -> Declaration:
    return Declaration(
        row["name"], row["file"], row["first"], row["last"], row.get("owner"), row.get("kind")
    )


def test_a_property_without_its_kind_is_not_located() -> None:
    # Without the kind the oracle looks for a method named `unitSize` and finds none.
    assert locate(Declaration("unitSize", "src/sample/Shapes.kt", 31, 31), METHODS, MODULE)[0] == (
        NOT_LOCATED
    )


@pytest.mark.parametrize("row", SCORED, ids=[f"{row['name']}@{row['first']}" for row in SCORED])
def test_compiled_sample_matches_sites_derived_from_source(row: dict[str, Any]) -> None:
    declaration = _declaration(row)
    assert locate(declaration, METHODS, MODULE)[0] == LOCATED
    sites = oracle_sites(declaration, METHODS, MODULE)
    assert sorted(str(site) for site in sites) == sorted(row["callSites"])


@pytest.mark.parametrize("row", SCORED, ids=[f"{row['name']}@{row['first']}" for row in SCORED])
def test_compiled_sample_maps_each_declaration_to_its_jvm_methods(row: dict[str, Any]) -> None:
    declaration = _declaration(row)
    identities = {method.identity for method in jvm_methods(declaration, METHODS, MODULE)}
    assert identities == {MethodId(**method) for method in row["jvmMethods"]}


def test_sample_covers_shared_names_and_an_inline_declaration() -> None:
    names = [row["name"] for row in SCORED]
    assert any(names.count(name) > 1 for name in names)
    assert any(row["inline"] for row in _expected())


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


def test_a_call_without_an_owner_belongs_to_the_printed_class() -> None:
    sites = oracle_sites(Declaration("helper", "src/p/Caller.kt", 7, 8), _snippet_methods(), "m")
    assert sites == {Site("src/p/Caller.kt", 3)}


def test_bridges_and_accessors_add_no_sites() -> None:
    methods = _snippet_methods()
    callers = {
        method.identity.name
        for method in methods
        for target, _ in method.calls
        if target == MethodId("p/Caller", "helper", "()V")
    }
    assert callers == {"run", "helper$default", "access$helper"}
    assert oracle_sites(Declaration("helper", "src/p/Caller.kt", 7, 8), methods, "m") == {
        Site("src/p/Caller.kt", 3)
    }


def test_a_call_through_a_subclass_resolves_to_the_declaring_class() -> None:
    sites = oracle_sites(Declaration("greet", "src/p/Caller.kt", 10, 10), _snippet_methods(), "m")
    assert sites == {Site("src/p/Caller.kt", 4)}


def test_a_line_past_the_end_of_the_file_is_not_a_call_site() -> None:
    run = next(method for method in _snippet_methods() if method.identity.name == "run")
    assert all(line <= 12 for _, line in run.calls)
    assert len(run.calls) == 2


def test_a_declaration_outside_the_file_or_range_is_not_located_and_has_no_answer() -> None:
    methods = _snippet_methods()
    for declaration in (
        Declaration("helper", "src/p/Other.kt", 7, 8),
        Declaration("helper", "src/p/Caller.kt", 1, 2),
    ):
        assert locate(declaration, methods, "m") == (NOT_LOCATED, [])
        row = report_row(declaration, methods, "m")
        assert row["status"] == NOT_LOCATED
        assert row["callSites"] is None


def test_same_named_bodiless_members_without_an_owner_are_ambiguous() -> None:
    declaration = Declaration("label", "src/sample/Shapes.kt", 6, 6)
    assert locate(declaration, METHODS, MODULE) == (AMBIGUOUS, [])
    assert report_row(declaration, METHODS, MODULE)["callSites"] is None


def test_a_located_declaration_without_callers_answers_an_empty_list() -> None:
    declaration = Declaration("label", "src/sample/Shapes.kt", 18, 18, "sample/Tagged")
    row = report_row(declaration, METHODS, MODULE)
    assert (row["status"], row["callSites"]) == (LOCATED, [])


def test_a_declaration_without_a_jvm_method_is_not_located() -> None:
    # `private val side` in Square's constructor compiles to a field with no accessor; a local
    # variable compiles to a slot. Neither has a method, so neither gets an empty answer.
    declaration = Declaration("side", "src/sample/Shapes.kt", 9, 9)
    assert locate(declaration, METHODS, MODULE)[0] == NOT_LOCATED


def test_only_the_named_module_suffix_maps_an_internal_member() -> None:
    def method(name: str) -> JvmMethod:
        return JvmMethod(MethodId("p/Owner", name, "()V"), "src/p/Owner.kt", (5,), ())

    methods = [method(name) for name in ("audit$main", "audit$other", "audit$local", "audit-x1")]
    mapped = jvm_methods(Declaration("audit", "src/p/Owner.kt", 5, 5), methods, "main")
    assert {found.identity.name for found in mapped} == {"audit$main", "audit-x1"}
