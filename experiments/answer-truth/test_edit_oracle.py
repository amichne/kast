"""Tests for the cases, the compiler comparison and the grades of `edit_oracle.py`."""

from __future__ import annotations

import unittest

import edit_oracle as edits

HTTP = """package http

data class Box(
    val size: Int,
) : Comparable<Box> {
    override fun compareTo(other: Box) = 0
}

interface Handler

fun Box.grow(by: Int): Box = when (by) {
    0 -> this

    else -> Box(size + by)
}

infix fun Handler.then(next: Handler): Handler = next
"""


def case(name: str) -> edits.Case:
    return next(c for c in edits.cases({"http.kt": HTTP}, 10) if c.name == name)


class CasesTest(unittest.TestCase):
    def test_a_member_keeps_the_whole_body_of_its_extension(self) -> None:
        body = "(by: Int): Box = when (by) {\n    0 -> this\n\n    else -> Box(size + by)\n}"
        self.assertEqual(case("grow").declaration, f"fun grow{body}")
        self.assertEqual(case("growZq").declaration, f"fun growZq{body}")
        self.assertEqual(case("then").declaration, "infix fun then(next: Handler): Handler = next")

    def test_a_limit_selects_pairs(self) -> None:
        chosen = edits.cases({"http.kt": HTTP}, 1)
        self.assertEqual([c.arm for c in chosen], [edits.Arm.CAPTURE, edits.Arm.CONTROL])

    def test_a_member_goes_into_the_body_or_into_a_new_body(self) -> None:
        self.assertIn(") : Comparable<Box> {\n    fun grow(", edits.insert(HTTP, case("grow")))
        self.assertIn("interface Handler {\n    infix fun then(next: Handler): Handler = next\n}\n",
                      edits.insert(HTTP, case("then")))


class GradesTest(unittest.TestCase):
    def test_a_call_that_goes_to_another_method_has_moved(self) -> None:
        extension, member = "Ext.grow (LBox;)V", "Box.grow ()V"
        before = {"User.class": {"run ()V": (extension, extension)}}
        after = {"User.class": {"run ()V": (extension, member), "added ()V": (member,)}}
        self.assertEqual(edits.moved_calls(before, after), [f"User.class: run ()V: {extension}"])
        self.assertEqual(edits.moved_calls(before, {**before, "New.class": {}}), [])
        self.assertEqual(edits.moved_calls(before, {}), ["User.class: run ()V: another number of calls"])

    def test_each_outcome(self) -> None:
        kept, moved = {"compiled": True, "moved": []}, {"compiled": True, "moved": ["User.class: Ext.grow"]}
        broken = {"compiled": False, "moved": []}
        verified, refused = {"status": 0, "changed": True}, {"status": 10, "changed": False}
        left_behind = {"status": 10, "changed": True}
        for answer, compiled, expected in (
            (verified, kept, edits.Outcome.VERIFIED_AND_UNCHANGED),
            (verified, moved, edits.Outcome.WRONG),
            (verified, broken, edits.Outcome.WRONG),
            (left_behind, kept, edits.Outcome.WRONG),
            (refused, moved, edits.Outcome.REFUSED_CAPTURE),
            (refused, broken, edits.Outcome.REFUSED_COMPILE_ERROR),
            (refused, kept, edits.Outcome.REFUSED),
        ):
            self.assertIs(edits.outcome(answer, compiled), expected)

    def test_a_stale_reference_asks_for_one_more_try(self) -> None:
        rejected = {"document": {"error": {"explanation": {"next_action": "FIND_TARGET_AGAIN"}}}}
        self.assertEqual(edits.next_action(rejected), "FIND_TARGET_AGAIN")
        self.assertIsNone(edits.next_action({"status": "COMPLETE"}))


if __name__ == "__main__":
    unittest.main()
