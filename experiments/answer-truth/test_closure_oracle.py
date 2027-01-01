"""Rules of the closure and edit oracles, with explicit class facts and answers."""

from __future__ import annotations

import contextlib
import dataclasses
import io
import struct
import tempfile
import unittest
from pathlib import Path
from typing import ClassVar
from unittest import mock

import closure_oracle as co
import compiler_oracle as compiler
import edit_oracle as eo
from callsite_oracle import JvmMethod, MethodId
from evidence import EvidenceError

FILE = "core/core/src/main/kotlin/p/A.kt"


def class_bytes(name: str, parent: str, interfaces: list[str], invoked: tuple[str, str, str]) -> bytes:
    """A class file with one method, `run`, that calls one method of another class directly and through a lambda."""
    pool: list[bytes] = []

    def add(entry: bytes) -> int:
        pool.append(entry)
        return len(pool)

    def text(value: str) -> int:
        return add(b"\x01" + struct.pack(">H", len(value)) + value.encode())

    def type_named(value: str) -> int:
        return add(b"\x07" + struct.pack(">H", text(value)))

    this, above, others = type_named(name), type_named(parent), [type_named(i) for i in interfaces]
    owner, member, descriptor = type_named(invoked[0]), text(invoked[1]), text(invoked[2])
    pair = add(b"\x0c" + struct.pack(">HH", member, descriptor))
    method = add(b"\x0a" + struct.pack(">HH", owner, pair))
    handle = add(b"\x0f" + struct.pack(">BH", 6, method))
    dynamic = add(b"\x12" + struct.pack(">HH", 0, pair))
    label, source, run, nothing = text("SourceFile"), text("A.kt"), text("run"), text("()V")
    code_label, bootstrap_label = text("Code"), text("BootstrapMethods")
    # iconst_0, a tableswitch with one case and 2 bytes of padding, wide iinc, invokestatic, invokedynamic, return.
    code = (b"\x03\xaa\x00\x00" + struct.pack(">iiii", 23, 0, 0, 23) + b"\xc4\x84\x00\x01\x00\xb8"
            + b"\xb8" + struct.pack(">H", method) + b"\xba" + struct.pack(">HH", dynamic, 0) + b"\xb1")
    body = struct.pack(">HHI", 2, 2, len(code)) + code + struct.pack(">HH", 0, 0)
    bootstraps = struct.pack(">HHHH", 1, handle, 1, handle)
    return (b"\xca\xfe\xba\xbe" + struct.pack(">HHH", 0, 65, len(pool) + 1) + b"".join(pool)
            + struct.pack(">HHHH", 0x0400, this, above, len(others)) + b"".join(struct.pack(">H", i) for i in others)
            + struct.pack(">HH", 0, 1) + struct.pack(">HHHH", 9, run, nothing, 1)
            + struct.pack(">HI", code_label, len(body)) + body
            + struct.pack(">H", 2) + struct.pack(">HIH", label, 2, source)
            + struct.pack(">HI", bootstrap_label, len(bootstraps)) + bootstraps)


def known(name: str, *parents: str, flags: int = 0, methods: tuple[co.ClassMethod, ...] = (),
          unnamed: bool = False, names: frozenset[str] = frozenset()) -> co.ClassType:
    return co.ClassType(name, flags, parents, "A.kt", methods, names, {}, unnamed)


def expected(types: list[co.ClassType] | None = None, sites: tuple[str, ...] = (), text: str = "",
             names_at: dict[str, frozenset[str]] | None = None) -> co.Expected:
    listed = types or []
    program = co.Program({t.name: t for t in listed}, {t.name: co.MODULE for t in listed}, frozenset(),
                         {t.name: FILE for t in listed})
    target = co.Target("t", "f", FILE, 2, "p/Base", frozenset(sites))
    uses = frozenset(compiler.Use(s.rsplit(":", 1)[0], int(s.rsplit(":", 1)[1]), 1, compiler.UseKind.USE) for s in sites)
    return co.Expected({"t": target}, {"t": compiler.Compiled("t", uses)}, program, names_at or {}, frozenset(),
                       {FILE: text})


def callers(state: str, *rows: tuple[str, int], excluded: int = 0, listed: tuple[int, ...] = ()) -> co.Record:
    return {"relation": "callers", "id": "t", "status": 0 if state == "COMPLETE" else 10, "seconds": 1, "answer": {
        "completeness": {"state": state}, "excluded_callback_calls": excluded,
        "source_uses": {"type": "LISTED", "uses": [{"file": FILE, "line": line} for line in listed]},
        "callers": [{"caller": name, "uses": [{"file": FILE, "line": line, "attribution": {"kind": "LEXICAL"}}]}
                    for name, line in rows]}}


class CalleesTest(unittest.TestCase):
    def test_a_property_with_the_name_of_a_function_is_not_that_function(self) -> None:
        def item(kind: str) -> co.Record:
            return {"file": FILE, "line": 1, "name": "f", "signature": {"type": kind}}

        self.assertIsNone(co.nearest(expected(), item("PROPERTY")))
        self.assertEqual("t", getattr(co.nearest(expected(), item("FUNCTION")), "id", None))


class ReadClassTest(unittest.TestCase):
    def test_the_hierarchy_the_source_and_the_invoked_methods_come_from_the_file(self) -> None:
        read = co.read_class(class_bytes("p/Sub", "p/Base", ["p/Face"], ("p/Other", "go", "(I)V")))
        self.assertEqual(("p/Sub", ("p/Base", "p/Face"), "A.kt"), (read.name, read.parents, read.source))
        self.assertEqual({"run ()V": ("p/Other.go (I)V", "p/Other.go (I)V")}, read.calls)
        self.assertIn("p/Other", read.named_types)


class SourceNamesTest(unittest.TestCase):
    def names(self, owner: str, name: str, jvm_names: dict[str, str] | None = None, local: bool = False) -> frozenset[str]:
        return co.source_names(JvmMethod(MethodId(owner, name, "()V"), FILE, (3,), ()), jvm_names or {}, local)

    def test_a_lambda_and_a_local_object_belong_to_the_function_that_holds_them(self) -> None:
        self.assertIn("p.f", self.names("p/AKt", "f$lambda$0"))
        self.assertIn("p.Box.f", self.names("p/Box$f$1", "invoke"))
        self.assertIn("invoke", self.names("p/Box$f$1", "invoke", local=True))
        self.assertIn("inner", self.names("p/AKt", "f$inner"))

    def test_an_anonymous_object_in_a_companion_belongs_to_the_function_that_constructs_it(self) -> None:
        self.assertIn("p.Box.Companion.f", self.names("p/Box$Companion$f$1", "<init>"))
        self.assertIn("p.Box.Companion.f", self.names("p/Box$Companion$f$1", "invoke"))

    def test_a_named_member_of_an_anonymous_object_is_not_run_by_the_function_that_constructs_it(self) -> None:
        self.assertEqual({"load"}, {n for n in self.names("p/Box$Companion$f$1", "load", local=True) if "$" not in n and n.count(".") < 2})
        self.assertNotIn("p.Box.Companion.f", self.names("p/Box$Companion$f$1", "load"))

    def test_a_member_of_a_named_local_class_has_its_bare_name_and_a_member_of_a_nested_class_does_not(self) -> None:
        self.assertIn("header", self.names("p/Box$f$Local", "header", local=True))
        self.assertTrue(co.names_caller("Local", self.names("p/Box$f$Local", "<init>", local=True)))
        self.assertNotIn("header", self.names("p/Box$Nested", "header"))

    def test_an_accessor_belongs_to_its_property_and_a_renamed_method_to_its_source_name(self) -> None:
        self.assertIn("p.Box.size", self.names("p/Box", "getSize"))
        renamed = co.jvm_names('@JvmName("create")\n    operator fun invoke(x: Int) = 1')
        self.assertIn("p.Box.invoke", self.names("p/Box", "create", renamed))

    def test_an_initializer_stands_for_the_properties_of_its_type_only(self) -> None:
        names = self.names("p/Box", "<init>")
        self.assertTrue(co.names_caller("p.Box.size", names))
        self.assertTrue(co.names_caller("p.Box.Companion.size", names))
        self.assertFalse(co.names_caller("p.Bag.size", names))
        self.assertTrue(co.names_caller("size", self.names("p/Box$f$1", "<init>", local=True)))
        self.assertFalse(co.names_caller("size", names))


class CallersTest(unittest.TestCase):
    site = f"{FILE}:9"
    facts = expected(sites=(site,), names_at={site: frozenset({"p.g"})})

    def test_a_complete_list_must_hold_each_call_and_the_function_that_makes_it(self) -> None:
        self.assertEqual(co.Grade.EXACT, co.grade_callers(self.facts, callers("COMPLETE", ("p.g", 9))).grade)
        self.assertEqual(co.Grade.WRONG, co.grade_callers(self.facts, callers("COMPLETE")).grade)
        self.assertEqual(co.Grade.WRONG, co.grade_callers(self.facts, callers("COMPLETE", ("p.h", 9))).grade)
        self.assertEqual(co.Grade.WRONG,
                         co.grade_callers(self.facts, callers("COMPLETE", ("p.g", 9), ("p.g", 20))).grade)

    def test_a_call_that_kast_counts_as_not_run_is_shown_to_the_reader(self) -> None:
        verdict = co.grade_callers(self.facts, callers("COMPLETE", excluded=1))
        self.assertEqual((co.Grade.EXCLUDES_CALLS, (self.site,)), (verdict.grade, verdict.missing))

    def test_a_partial_answer_must_still_list_each_source_use(self) -> None:
        self.assertEqual(co.Grade.NOT_COMPLETE, co.grade_callers(self.facts, callers("PARTIAL", listed=(9,))).grade)
        self.assertEqual(co.Grade.WRONG_ROW, co.grade_callers(self.facts, callers("PARTIAL")).grade)

    def test_a_wrong_row_in_a_partial_answer_is_not_a_wrong_complete_list(self) -> None:
        verdict = co.grade_callers(self.facts, callers("PARTIAL", ("p.h", 9)))
        self.assertEqual((co.Grade.WRONG_ROW, "caller"), (verdict.grade, verdict.note))
        rows = [{"relation": "callers", "id": grade.value, "grade": grade.value} for grade in co.Grade]
        kept = dict(line.split("\t")[::2] for line in co.observations(rows).splitlines()[1:])
        self.assertEqual("NOT_COMPLETE_WRONG_ROW", kept["callers:WRONG_ROW"])
        self.assertEqual(["callers:WRONG"], [id_ for id_, grade in kept.items() if grade == "WRONG"])

    def test_a_report_of_an_interrupted_run_writes_no_record(self) -> None:
        asked = [co.Question(co.Relation.ABSENCE, name, ("find", name)) for name in ("one", "two")]
        with tempfile.TemporaryDirectory() as directory:
            answers, out = Path(directory) / "answers.jsonl", Path(directory) / "observations.tsv"
            report = ["report", "--inventory", "i", "--frozen", "f", "--checkout", ".", "--answers", str(answers), "--observations", str(out)]
            with (
                mock.patch.object(co, "load_expected", return_value=self.facts),
                mock.patch.object(co, "questions", lambda _, relation: asked if relation is co.Relation.ABSENCE else []),
                mock.patch.dict(co.GRADERS, {co.Relation.ABSENCE: lambda *_: co.Verdict(co.Grade.EXACT)}),
                contextlib.redirect_stdout(io.StringIO()),
            ):
                line = '{"relation": "absence", "id": "%s", "seconds": 1}\n'
                answers.write_text(line % "one")
                with self.assertRaisesRegex(EvidenceError, "NOT_THE_PLANNED_SAMPLE: 1 absent .'absence:two'"):
                    co.main(report)
                self.assertFalse(out.exists())
                answers.write_text(line % "one" + line % "two")
                co.main(report)
                self.assertEqual(3, len(out.read_text().splitlines()))

    def test_a_name_that_exists_is_no_question_about_an_absent_name(self) -> None:
        rows = [{"relation": "absence", "id": grade.value, "grade": grade.value} for grade in (co.Grade.DECLARED, co.Grade.EXACT)]
        self.assertEqual("id\tlist\tgrade\nabsence:EXACT\tabsence\tEXACT\n", co.observations(rows))


class HierarchyTest(unittest.TestCase):
    source = "package p\ninterface Base { fun f(x: Int) }\nabstract class Mid : Base\nclass Leaf : Mid() {\n    override fun f(x: Int) {}\n}\nclass Made(b: Base) : Base by b\n"
    method = co.ClassMethod("f", "(I)V", co.ACC_ABSTRACT, None)
    types: ClassVar[list[co.ClassType]] = [known("p/Base", "java/lang/Object", methods=(method,)), known("p/Mid", "p/Base", flags=co.ACC_ABSTRACT),
             known("p/Leaf", "p/Mid", methods=(co.ClassMethod("<init>", "()V", 1, 4), co.ClassMethod("f", "(I)V", 1, 5))),
             known("p/Made", "java/lang/Object", "p/Base", methods=(co.ClassMethod("f", "(I)V", 1, None),))]

    def answer(self, relation: str, identity: str, *names: str) -> co.Record:
        return {"relation": relation, "id": identity, "status": 0, "seconds": 1, "answer": {
            "completeness": {"state": "COMPLETE"},
            "items": [{"signature": {"qualified_identity": n}, "file": FILE} for n in names]}}

    def test_every_type_below_counts_with_the_abstract_ones(self) -> None:
        facts = expected(self.types, text=self.source)
        whole = self.answer("implementations", "p/Base", "p.Mid", "p.Leaf", "p.Made")
        self.assertEqual(co.Grade.EXACT, co.grade_hierarchy(facts, whole).grade)
        verdict = co.grade_hierarchy(facts, self.answer("implementations", "p/Base", "p.Leaf", "p.Made"))
        self.assertEqual((co.Grade.WRONG, ("p.Mid",)), (verdict.grade, verdict.missing))

    def test_a_delegated_member_is_not_an_override_in_the_source(self) -> None:
        facts = expected(self.types, text=self.source)
        self.assertEqual([co.Member("p.Leaf.f", co.overload_at(5))], co.overriders(facts, facts.targets["t"]))


class AbsenceTest(unittest.TestCase):
    def grade(self, path: str, text: str) -> co.Grade:
        facts = dataclasses.replace(expected(), files={path: text})
        row = {"relation": "absence", "id": "gone", "status": 0, "seconds": 1,
               "answer": {"completeness": {"state": "COMPLETE"}, "declarations": []}}
        return co.grade_absence(facts, row).grade

    def test_a_declaration_in_kotlin_or_java_makes_the_absence_wrong(self) -> None:
        for path, text in (("A.kt", "fun <T> List<T>.gone() = 1"), ("A.kt", "class A(val gone: Int)"),
                           ("J.java", "class J { public void gone() {} }"), ("J.java", "class J { List<A> gone; }"),
                           ("J.java", "class J { int[] gone = {}; }"), ("J.java", "record gone() {}"),
                           ("A.kt", "enum class E(val a: Int) {\n    @Old(1) FIRST(1), // one\n    gone(2) { };\n}"),
                           ("J.java", "enum E implements I { FIRST, gone }")):
            self.assertIs(self.grade(path, text), co.Grade.WRONG, text)

    def test_a_declaration_makes_no_claim_of_absence_when_its_uses_are_open(self) -> None:
        for state in ("COMPLETE", "PARTIAL"):
            row = {"relation": "absence", "id": "gone", "status": 0, "seconds": 1,
                   "answer": {"completeness": {"state": state}, "declarations": [{"declaration": "p.gone"}]}}
            self.assertIs(co.grade_absence(expected(), row).grade, co.Grade.DECLARED)

    def test_too_many_declarations_to_list_make_no_claim_of_absence(self) -> None:
        row = {"relation": "absence", "id": "gone", "status": 64, "seconds": 1,
               "answer": {"failure": "TOO_MANY_DECLARATIONS", "candidates": {"A.kt": ["1: p.gone"]}}}
        self.assertIs(co.grade_absence(expected(), row).grade, co.Grade.DECLARED)

    def test_text_and_uses_are_not_declarations(self) -> None:
        for path, text in (("A.kt", "// gone\nval a = gone()"), ("J.java", "class J { int a() { return gone(); } }"),
                           ("J.java", "class J { Object a = new gone(); }"), ("J.java", "class J { /* gone */ }"),
                           ("A.kt", "enum class E { A(\"}\", gone), B; fun f() = gone }")):
            self.assertIs(self.grade(path, text), co.Grade.EXACT, text)


class OverloadTest(unittest.TestCase):
    source = ("package p\nclass Child : Base<Int>, Other {\n    override fun f(x: Int) {}\n    @Old\n    override fun f(x: String) {}\n}\n"
              "interface Base<T> { fun f(x: T) }\ninterface Other { fun f(x: String) }\n")

    def test_a_member_overrides_the_family_of_its_own_signature_only(self) -> None:
        generic, text = "(Ljava/lang/Object;)V", "(Ljava/lang/String;)V"
        child = dataclasses.replace(known("p/Child", "java/lang/Object", "p/Base", "p/Other", methods=(
            co.ClassMethod("<init>", "()V", 1, 2), co.ClassMethod("f", "(I)V", 1, 3), co.ClassMethod("f", text, 1, 5),
            co.ClassMethod("f", generic, co.ACC_BRIDGE | co.ACC_SYNTHETIC, 2))), calls={f"f {generic}": ("p/Child.f (I)V",)})
        facts = expected([child, known("p/Base", methods=(co.ClassMethod("f", generic, co.ACC_ABSTRACT, None),)),
                          known("p/Other", methods=(co.ClassMethod("f", text, co.ACC_ABSTRACT, None),))], text=self.source)

        def target(owner: str, line: int) -> co.Target:
            return co.Target("t", "f", FILE, line, owner, frozenset())

        one, two = co.overload_with(1), co.overload_at(5)
        self.assertEqual([co.Member("p.Base.f", one)], co.overridden(facts, target("p/Child", 3)))
        self.assertEqual([co.Member("p.Other.f", one)], co.overridden(facts, target("p/Child", 5)))
        self.assertEqual([co.Member("p.Child.f", co.overload_at(3))], co.overriders(facts, target("p/Base", 0)))
        self.assertEqual([co.Member("p.Child.f", two)], co.overriders(facts, target("p/Other", 0)))

        def answer(line: int) -> co.Record:
            return {"relation": "implementations", "id": "t", "status": 0, "seconds": 1, "answer": {
                "completeness": {"state": "COMPLETE"}, "items": [{"name": "f", "file": FILE, "line": line, "signature": {
                    "qualified_identity": "p.Child.f", "receiver": {"type": "ABSENT"}, "value_parameters": ["T"]}}]}}

        other = dataclasses.replace(facts, targets={"t": target("p/Other", 0)})
        self.assertEqual(co.Grade.EXACT, co.grade_hierarchy(other, answer(4)).grade)  # The line of the annotation.
        self.assertEqual(co.Grade.WRONG, co.grade_hierarchy(other, answer(3)).grade)  # The other overload.


class EditCaseTest(unittest.TestCase):
    files: ClassVar[dict[str, str]] = {"core/core/src/main/kotlin/p/T.kt": "package p\n\ndata class T(\n    val a: Int = (1)\n) : Any()\n\n"
                                                 "fun T.twice(n: Int) =\n    a * n\n\nfun T.once() = a\nval x = 1\n"}

    def test_an_extension_becomes_a_member_with_the_same_body_and_a_control_with_a_new_name(self) -> None:
        capture, control = eo.cases(self.files, 1)
        self.assertEqual("fun twice(n: Int) =\n    a * n", capture.declaration)
        self.assertEqual("fun twiceZq(n: Int) =\n    a * n", control.declaration)

    def test_a_type_with_no_body_gets_one_after_its_supertypes(self) -> None:
        capture = eo.cases(self.files, 2)[2]
        self.assertIn(") : Any() {\n    fun once() = a\n}\n", eo.insert(self.files[capture.file], capture))

    def test_a_verified_edit_is_wrong_when_it_moves_a_call_or_does_not_compile(self) -> None:
        verified, clean = {"status": 0, "changed": True}, {"compiled": True, "moved": []}
        self.assertEqual(eo.Outcome.VERIFIED_AND_UNCHANGED, eo.outcome(verified, clean))
        self.assertEqual(eo.Outcome.WRONG, eo.outcome(verified, clean | {"moved": ["A.class: p/TKt.twice (I)I"]}))
        self.assertEqual(eo.Outcome.WRONG, eo.outcome(verified, clean | {"compiled": False}))
        self.assertEqual(eo.Outcome.WRONG, eo.outcome({"status": 10, "changed": True}, clean))


if __name__ == "__main__":
    unittest.main()
