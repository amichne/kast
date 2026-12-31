"""Checks of the overload suite that need no model, no Kast and no checkout."""

import json
import unittest

import answer_truth  # noqa: F401  First, because it adds the directory of `callsite_oracle`.
import overloads as suite
import overloads_key as keys
from callsite_oracle import MethodId
from overloads import Asked, Case, Control
from overloads_key import LeftOut
from tool_suites import Verdict

A, B = "a/src/main/kotlin/A.kt", "b/src/main/kotlin/B.kt"
CASE = Case("one", "repo", ("src/main/kotlin",), (), (
    Asked(f"{A}:1", "put", frozenset({f"{B}:3", f"{B}:4"}), frozenset({f"{B}:4", f"{B}:9"})),
    Asked(f"{A}:7", "get", frozenset({f"{B}:5"}), frozenset({f"{B}:6"})),
))


def reply(first, second, complete=True):
    return json.dumps({"F1": first, "F2": second, "complete": complete})


class GradeTest(unittest.TestCase):
    def graded(self, text):
        return suite.check(suite.parse(text, CASE), CASE)

    def test_only_the_exact_lists_are_right(self):
        self.assertEqual((Verdict.TRUSTED, {}), self.graded(reply([f"./{B}:4", f"{B}:3"], [f"{B}:5"])))
        self.assertEqual(Verdict.CAUTIOUS, self.graded(reply([f"{B}:3", f"{B}:4"], [f"{B}:5"], False))[0])

    def test_a_wrong_line_has_its_kind(self):
        verdict, wrong = self.graded(reply([f"{B}:3", f"{B}:9", f"{A}:2"], [f"{B}:5"]))
        self.assertIs(Verdict.MISLEADING, verdict)
        self.assertEqual({"F1": suite.Difference(frozenset({f"{B}:4"}), frozenset({f"{B}:9"}), frozenset({f"{A}:2"}))}, wrong)

    def test_a_reply_without_the_form_makes_no_claim(self):
        for text in ("", "none", reply("x", []), reply([1], []), reply([], [], "yes"), json.dumps({"F3": [], "complete": True})):
            with self.subTest(text):
                self.assertIs(Verdict.WARNED, self.graded(text)[0])

    def test_each_control_gets_its_grade(self):
        for control in Control:
            with self.subTest(control):
                self.assertEqual(control.is_right, not self.graded(suite.control_reply(CASE, control))[1])

    def test_the_prompt_does_not_hold_the_key(self):
        self.assertNotIn(B, CASE.prompt)


class ScreenTest(unittest.TestCase):
    def report(self, *texts):
        cases = [Case(f"c{at}", "repo", CASE.source_roots, (), CASE.functions) for at in range(3)]
        rows = [{"vars": {"case": f"c{at}"}, "response": {"output": text, "cost": 0.5}} for at, text in enumerate(texts)]
        return suite.screen_report(rows, cases)

    def test_one_failure_in_three_continues(self):
        right, wrong = suite.control_reply(CASE, Control.CORRECT), suite.control_reply(CASE, Control.MISSED_LINE)
        self.assertEqual("CONTINUE", self.report(right, wrong, right)["decision"])
        self.assertEqual("REJECT", self.report(right, right, right)["decision"])
        self.assertEqual(("INCOMPLETE", ["c2"]), (lambda r: (r["decision"], r["absent"]))(self.report(right, wrong)))


class SelectTest(unittest.TestCase):
    def select(self, second="(J)V", twin_uses=3, own_uses=3, called=B):
        one, two = f"{A}:1:put", f"{A}:5:put"
        declared = {MethodId("AKt", "put", "(I)V"): one, MethodId("AKt", "put", second): two, MethodId("AKt", "put$default", "(IILjava/lang/Object;)V"): one}
        uses = {one: frozenset(f"{B}:{n}" for n in range(own_uses)), two: frozenset(f"{B}:{n}" for n in range(50, 50 + twin_uses))}
        return keys.select(declared, {one: [f"{called}:1"]}, uses, [one])

    def test_a_function_needs_a_used_twin(self):
        pooled, _ = self.select()
        self.assertEqual([f"{A}:1"], [p.asked.site for p in pooled])
        for reason, change in {LeftOut.NO_TWIN: {"second": "(IJ)V"}, LeftOut.TWIN_NOT_USED: {"twin_uses": 2}, LeftOut.FEW_USES: {"own_uses": 2},
                               LeftOut.MANY_USES: {"own_uses": 41}, LeftOut.SOURCES_DISAGREE: {"called": A}}.items():
            with self.subTest(reason):
                self.assertEqual(([], {reason: 1}), self.select(**change))

    def test_a_draw_takes_one_function_of_each_group(self):
        pooled = [{"group": f"G{at // 2}", **Asked(f"{A}:{at}", "put", frozenset({f"{B}:{at}"}), frozenset()).encode()} for at in range(16)]
        held = {"repository": "repo", "source_roots": ["src/main/kotlin"], "omitted": [], "pooled": pooled}
        cases = keys.draw(held, 2)
        self.assertEqual(cases, keys.draw(held, 2))
        self.assertEqual(2 * suite.FUNCTIONS, len({int(f.site.rpartition(":")[2]) // 2 for case in cases for f in case.functions}))
        with self.assertRaises(keys.TooFew):
            keys.draw(held, 3)


if __name__ == "__main__":
    unittest.main()
