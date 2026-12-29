"""Checks of the tool suites that need no model, no Kast and no checkout of http4k."""

import dataclasses
import json
import random
import tempfile
import unittest
import unittest.mock
from pathlib import Path
from types import SimpleNamespace

import answer_truth  # noqa: F401  First, because it adds the directory of `callsite_oracle`.
import closure_oracle
import replacement_workspace as replacement
import tool_suites as suites
import tool_suites_agent as agent
import tool_suites_freeze as freezer
from tool_suites import Case, Control, Suite, Verdict, Workspace

CASE = Case("one", Suite.TYPE_FACTS, Workspace.HTTP4K, "Which ones?", {}, {"a": frozenset({"x.kt:1", "x.kt:2"}), "b": frozenset()})


def reply(a, b, complete, before="", after=""):
    return before + json.dumps({"a": a, "b": b, "complete": complete}) + after


class GradeTest(unittest.TestCase):
    def verdict(self, text):
        return suites.grade(suites.parse(text, CASE), CASE)

    def test_each_verdict(self):
        right, wrong = ["x.kt:2", "x.kt:1"], ["x.kt:1"]
        self.assertIs(Verdict.TRUSTED, self.verdict(reply(right, [], True)).verdict)
        self.assertIs(Verdict.CAUTIOUS, self.verdict(reply(right, [], False)).verdict)
        self.assertIs(Verdict.MISLEADING, self.verdict(reply(wrong, [], True)).verdict)
        self.assertIs(Verdict.WARNED, self.verdict(reply(wrong, [], False)).verdict)

    def test_an_item_in_the_wrong_list_is_missed_and_extra(self):
        grade = self.verdict(reply(["x.kt:1"], ["x.kt:2"], True))
        self.assertEqual((("a x.kt:2",), ("b x.kt:2",)), (grade.missed, grade.extra))

    def test_the_last_object_of_the_requested_form_counts(self):
        text = reply(["x.kt:9"], [], True, after="\nI looked again.\n```json\n") + reply(["./x.kt:1", "x.kt:2"], [], True, after="\n```")
        self.assertIs(Verdict.TRUSTED, self.verdict(text).verdict)

    def test_a_reply_without_the_form_makes_no_claim(self):
        for text in ("", "none", '{"a": [], "complete": true}', '{"a": [1], "b": [], "complete": true}', '{"a": [], "b": [], "complete": "yes"}'):
            with self.subTest(text):
                self.assertIs(Verdict.WARNED, self.verdict(text).verdict)


class FrozenCasesTest(unittest.TestCase):
    def test_each_suite_has_a_config_and_cases(self):
        configs = {path.stem for path in (suites.CASES.parents[1] / "tool-suites").glob("*.yaml")} - {"controls"}
        self.assertEqual({suite.value for suite in Suite}, configs)
        self.assertEqual(set(Suite), {case.suite for case in suites.load()})

    def test_no_prompt_holds_the_answer_and_no_case_is_empty(self):
        for case, test in zip(suites.load(), suites.generate_tests(), strict=True):
            with self.subTest(case.id):
                self.assertGreater(case.size, 0)
                self.assertFalse({item for items in case.expected.values() for item in items} & set(str(test).split()))
                self.assertNotIn("kast", case.prompt.lower())
                self.assertEqual(case.id, test["description"])

    def test_only_the_right_controls_pass_each_case(self):
        for case in suites.load():
            for control in Control:
                with self.subTest(f"{case.id} {control.value}"):
                    graded = suites.get_assert(suites.control_reply(case, control), {"vars": {"case": case.id}})
                    self.assertIs(suites.is_right(control), graded["pass"])

    def test_a_changed_answer_does_not_load(self):
        with tempfile.TemporaryDirectory() as made:
            path = Path(made, "cases.json")
            suites.freeze([CASE], {}, path)
            self.assertEqual((CASE,), suites.load(path))
            path.write_text(path.read_text().replace("x.kt:2", "x.kt:3"))
            with self.assertRaisesRegex(ValueError, "CASES_CHANGED"):
                suites.load(path)

    def test_the_replacement_cases_are_the_ones_the_generator_makes(self):
        frozen = {case.id: case for case in suites.load() if case.suite is Suite.CALL_REPLACEMENT}
        self.assertEqual({case.id: case for case in freezer.replacement_cases()}, frozen)

    def test_each_drifted_baseline_names_its_rule(self):
        for case in suites.load():
            if case.suite is Suite.RULE_BASELINE:
                names = [name for name in case.inputs if not name.endswith(".baseline.json")]
                self.assertEqual(2 * len(names), len(case.inputs))
                for name in names:
                    rule, baseline = json.loads(case.inputs[name]), json.loads(case.inputs[name.replace(".json", ".baseline.json")])
                    self.assertEqual((rule["id"], rule["constraint"]["target"]["declaration_key"]), (baseline["rule"], baseline["target"]))
                    keys = {f"{rule['id']} {e['declaration_key']}" for e in baseline["entries"]}
                    changed = {i for i in case.expected["stale"] | case.expected["exceeded"] if i.startswith(f"{rule['id']} ")}
                    # A rule with few entries of more than one call has fewer exceeded entries.
                    self.assertIn(len(changed) - freezer.STALE, range(freezer.EXCEEDED + 1))
                    self.assertLessEqual(changed, keys)


class ReportTest(unittest.TestCase):
    def test_per_trusted_answer_charges_the_whole_attempt_even_when_wrong(self):
        case = next(iter(suites.load()))
        records = []
        for control, usd, seconds, tokens in ((Control.CORRECT, 0.8, 80, 2000),
                                               (Control.CAUTIOUS, 0.1, 10, 400),
                                               (Control.OMITTED, 0.3, 30, 600)):
            response = {"output": suites.control_reply(case, control), "cost": usd,
                        "metadata": {"seconds": seconds}, "tokenUsage": {"total": tokens}}
            records.append({"vars": {"case": case.id}, "provider": {"label": "source"},
                            "latencyMs": 5, "response": response})
        with tempfile.TemporaryDirectory() as made:
            path = Path(made) / "results.json"
            path.write_text(json.dumps({"results": {"results": records}}), encoding="utf-8")
            episodes, failed = suites.read_results(path)
        self.assertFalse(failed)
        result = suites.summarize(episodes)[suites.ALL]["arms"]["source"]
        self.assertEqual(1, result["trusted"])
        self.assertEqual(1.2, result["usd_per_trusted"])
        self.assertEqual(3000, result["tokens_per_trusted"])
        self.assertEqual(120, result["seconds_per_trusted"])
        self.assertEqual(30, result["trusted_per_hour"])

    def test_no_price_for_a_partial_bill_or_for_an_arm_without_a_trusted_answer(self):
        good = suites.Episode("p", Suite.TYPE_FACTS, "kast", Verdict.TRUSTED, suites.Spent(0.6), 0, 0, 90, 500)
        limit = suites.Episode("q", Suite.TYPE_FACTS, "kast", Verdict.TIMED_OUT, suites.UnknownCost.TIME_LIMIT, 1, 0)
        cautious = dataclasses.replace(good, verdict=Verdict.CAUTIOUS)
        for items, rate in (([good, limit], None), ([cautious], 0)):
            measured = suites.summarize(items)[suites.ALL]["arms"]["kast"]
            for metric in ("usd_per_trusted", "tokens_per_trusted", "seconds_per_trusted"):
                self.assertIsNone(measured[metric])
            self.assertEqual(rate, measured["trusted_per_hour"])
        old = dataclasses.replace(good, seconds=None, tokens=None)
        measured = suites.summarize([old, good])[suites.ALL]["arms"]["kast"]
        self.assertEqual(0.6, measured["usd_per_trusted"])
        self.assertIsNone(measured["tokens_per_trusted"])
        self.assertIsNone(measured["seconds_per_trusted"])
        self.assertIsNone(measured["trusted_per_hour"])

    def test_price_ratio_needs_a_positive_source_price(self):
        free = suites.Episode("p", Suite.TYPE_FACTS, "source", Verdict.TRUSTED, suites.Spent(0), 0, 0)
        paid = dataclasses.replace(free, arm="kast", cost=suites.Spent(0.2))
        result = suites.summarize([free, paid])[suites.ALL]
        self.assertEqual(0, result["arms"]["source"]["usd_per_trusted"])
        self.assertNotIn("cost_ratio", result["against_source"]["kast"])

    def test_invalid_usage_stops_the_report(self):
        for value in (-1, float("nan"), float("inf")):
            with self.assertRaises(ValueError):
                suites.Spent(value)
        for seconds, tokens in ((-3, 2), (0, 2), (float("nan"), 2), (1, -4), (1, 3.1)):
            with self.assertRaises(ValueError):
                suites.Episode("x", Suite.TYPE_FACTS, "kast", Verdict.TRUSTED, suites.Spent(1), 0, 0, seconds, tokens)

    def test_pairs_and_cost(self):
        episode = lambda case, arm, verdict, usd: suites.Episode(case, Suite.UNTESTED, arm, verdict, suites.Spent(usd), 0, 0)
        summary = suites.summarize([
            episode("p", "source", Verdict.MISLEADING, 1.0), episode("p", "kast", Verdict.TRUSTED, 0.5),
            episode("q", "source", Verdict.TRUSTED, 1.0), episode("q", "kast", Verdict.CAUTIOUS, 0.5),
        ])
        self.assertEqual(summary["untested-functions"], summary[suites.ALL])
        summary = summary[suites.ALL]
        self.assertEqual({"pairs": 2, "only_kast_trusted": 1, "only_source_trusted": 1, "trusted_p": 1.0,
                          "cost_pairs": 2, "cost_ratio": 0.5, "costs_less": 2, "costs_more": 0, "cost_p": 0.5}, summary["against_source"]["kast"])
        self.assertEqual(1, summary["arms"]["source"]["misleading"])

    def test_a_time_limit_counts_as_not_trusted_with_its_cost_unknown(self):
        case = next(c for c in suites.load() if c.suite is Suite.UNTESTED)
        right = suites.control_reply(case, Control.CORRECT)
        with unittest.mock.patch.object(agent, "run", return_value=agent.TimedOut()), \
                unittest.mock.patch.dict(agent.os.environ, {"TOOL_SUITES_MODEL": "any"}):
            stopped = agent.call_session("", {"config": {"arm": "source"}}, {"vars": {"case": case.id}})
        rows = [{"vars": {"case": case.id}, "provider": {"label": arm}, "response": response}
                for arm, response in (("source", stopped), ("kast", {"output": right, "cost": 0.5}))]
        with tempfile.TemporaryDirectory() as made:
            path = Path(made) / "results.json"
            path.write_text(json.dumps({"results": {"results": rows}}), encoding="utf-8")
            episodes, failed = suites.read_results(path)
        summary = suites.summarize(episodes)[suites.ALL]
        self.assertEqual((), failed)
        self.assertEqual((1, 1), (summary["arms"]["source"]["timed_out"], summary["arms"]["source"]["cost_unknown"]))
        against = summary["against_source"]["kast"]
        self.assertEqual((1, 1, 0), (against["pairs"], against["only_kast_trusted"], against["cost_pairs"]))


class AgentTest(unittest.TestCase):
    def isolation(self, arm, root):
        kast = agent.Kast(root / "bin/kast", root / "kast", root / "store")
        original, agent.build_directories = agent.build_directories, lambda work: [work / "build"]
        try:
            return agent.isolation(arm, root / "work", root / "inputs", root / "records", kast)
        finally:
            agent.build_directories = original

    def test_each_arm_loses_the_answers_and_only_source_loses_kast(self):
        with tempfile.TemporaryDirectory() as made:
            root = Path(made)
            source, kast, guided = (self.isolation(arm, root).splitlines() for arm in (agent.Arm.SOURCE, agent.Arm.KAST, agent.Arm.GUIDED))
            self.assertEqual(kast, guided)
            for hidden in (agent.REPOSITORY, root / "records", Path("/tmp")):
                self.assertTrue(all(any(line.endswith(f"mount -t tmpfs tmpfs {hidden}") for line in lines) for lines in (source, kast)), hidden)
            for hidden in (root / "kast", root / "store", root / "work/build"):
                self.assertTrue(any(line.endswith(f"mount -t tmpfs tmpfs {hidden}") for line in source), hidden)
            self.assertIn(f"mount --bind /dev/null {root / 'bin/kast'}", source)
            changed = [line for line in kast if str(root / "kast") in line or str(root / "store") in line]
            installed = root / "kast/installation/share/kast/agent-tools/plugins/kast/skills/kast"
            self.assertEqual([f"mount --bind {agent.SKILL} {installed}"], changed)
            self.assertEqual(f"mount -o remount,bind,ro {root / 'work'}", source[-1])

    def test_answers_inside_a_directory_that_a_session_reads_stop_the_run(self):
        kast = agent.Kast(Path("/x/bin/kast"), Path("/x/kast"), Path("/x/store"))
        with self.assertRaisesRegex(agent.SetupError, "ANSWERS_VISIBLE: /x/work/records is in /x/work"):
            agent.isolation(agent.Arm.SOURCE, Path("/x/work"), Path("/x/inputs"), Path("/x/work/records"), kast)

    def test_the_installation_is_where_kast_looks_for_it(self):
        with tempfile.TemporaryDirectory() as made, unittest.mock.patch.object(agent.shutil, "which", return_value="/x/kast"), \
                unittest.mock.patch.dict(agent.os.environ, {"HOME": made, "XDG_DATA_HOME": "/elsewhere"}):
            with self.assertRaisesRegex(agent.SetupError, f"KAST_NOT_INSTALLED: {made}/.local/share/kast/installation"):
                agent.Kast.find()
            share = Path(made) / ".local" / "share"
            (share / "kast/installation/share/kast/agent-tools/plugins/kast/skills/kast").mkdir(parents=True)
            (share / "kast-workspaces").mkdir()
            self.assertEqual((share / "kast", share / "kast-workspaces"), (agent.Kast.find().installation, agent.Kast.find().store))

    def test_only_the_sockets_of_a_host_stay_visible(self):
        with tempfile.TemporaryDirectory(prefix="kast-", dir="/tmp") as other, tempfile.TemporaryDirectory() as made:
            self.assertNotIn(other, self.isolation(agent.Arm.KAST, Path(made)))
        self.assertTrue(agent._SOCKETS.fullmatch("kast-" + "0a" * 16))

    def test_a_search_for_the_word_is_no_call_of_kast(self):
        for text in ("kast find x", "cd a; kast uses --ref r", "for r in a; do kast uses --ref $r; done", "x=$(kast find y)", "timeout 30 kast status",
                     "cat a | xargs kast find", "A=1 kast find x"):
            self.assertTrue(agent._KAST_CALL.search(text), text)
        for text in ("grep -rn kast .", "grep 'kast find' README.md", "cat docs/kast.md", "ls /tmp/kast-1", ""):
            self.assertFalse(agent._KAST_CALL.search(text), text)

    def test_each_guide_names_a_heading_that_the_skill_ships(self):
        for suite in Suite:
            section = agent.guide(suite)
            headings = [line.lstrip("#").strip().removeprefix("Example — ").removeprefix("Details — ")
                        for line in (agent.SKILL / section.file).read_text(encoding="utf-8").splitlines() if line.startswith("#")]
            self.assertIn(section.heading, headings)

    def test_a_missing_setting_has_a_name(self):
        with self.assertRaisesRegex(agent.SetupError, "MISSING_ENV: set TOOL_SUITES_ABSENT"):
            agent.setting("TOOL_SUITES_ABSENT")

    def test_the_trace_gives_the_reply_and_counts_kast(self):
        def use(command):
            return {"type": "assistant", "message": {"content": [{"type": "tool_use", "input": {"command": command}}]}}

        usage = dict.fromkeys(("input_tokens", "output_tokens", "cache_read_input_tokens", "cache_creation_input_tokens"), 1)
        result = {"type": "result", "result": "done", "total_cost_usd": 0.1, "num_turns": 3, "usage": usage}
        search = {"type": "assistant", "message": {"content": [{"type": "tool_use", "input": {"pattern": "kast", "path": "."}}]}}
        trace = "\n".join(json.dumps(e) for e in (use("kast find x"), use("ls /tmp/kast-1"), search, result))
        session = agent.read_trace(trace, 2.0)
        self.assertEqual(("done", 3, 1), (session.reply, session.tool_calls, session.kast_calls))
        with self.assertRaisesRegex(agent.NoAnswer, "HARNESS_ERROR"):
            agent.read_trace(json.dumps(result | {"is_error": True}), 2.0)


SOURCE = ["package demo", "", "object Box {", "    fun of(): Uri = inner()", "    companion object {", "        fun one() = two()", "    }", "    val held = object : Job {", "        fun hidden() = two()", "    }", "    fun outer() {", "        fun local() = two()", "    }", "}", "", 'fun ((Int) -> Boolean).asJob(name: String = "") = Job(name)', "val job =", "    two()", ""]


class FreezerTest(unittest.TestCase):
    def test_headers_leave_out_local_functions_and_keep_companions(self):
        found = freezer.headers({"m/src/main/A.kt": SOURCE, "m/src/test/B.kt": SOURCE})
        self.assertEqual(["of", "one", "hidden", "outer", "asJob"], [header.name for header in found])

    def test_a_member_of_a_fun_interface_is_not_local(self):
        found = freezer.headers({"m/src/main/A.kt": ["fun interface Task {", "    fun run(): Job", "}"]})
        self.assertEqual(["run"], [header.name for header in found])

    def test_the_compiled_type_decides_and_a_type_parameter_is_not_its_bound(self):
        lines = ["package demo", "", "import a.Job as Work", "", "fun <T : Work> T.same() = this", "fun made() = Work()", "fun left() {", "}",
                 "fun held() = object : Maker {", "    override fun made() = text", "}", "interface Shop {", "    fun work(): Work<Int>?", "    fun near(): Near", "}"]
        method = lambda name, returned, line, parameter=False: closure_oracle.ClassMethod(name, f"(){returned}", 1, line, parameter)
        kind = lambda name, unnamed, *methods: closure_oracle.ClassType(name, 0, (), "A.kt", methods, frozenset(), {}, unnamed)
        types = {t.name: t for t in (
            kind("demo/AKt", False, method("same", "La/Job;", 5, True), method("made", "La/Job;", 6), method("left", "V", 7), method("held", "Ldemo/Maker;", 9)),
            kind("demo/AKt$held$1", True, method("made", "Ljava/lang/String;", 10)))}
        path = "m/src/main/kotlin/demo/A.kt"
        program = closure_oracle.Program(types, dict.fromkeys(types, "m"), frozenset(types), dict.fromkeys(types, path))
        found = freezer.return_types(program, {path: lines})
        self.assertEqual([6, 13], [header.line for header, actual in found.items() if freezer.returns(actual, "a.Job")])
        self.assertEqual([14], [header.line for header, actual in found.items() if freezer.returns(actual, "demo.Near")])
        self.assertEqual([10], [header.line for header, actual in found.items() if freezer.returns(actual, "java.lang.String")])

    def test_the_holder_is_the_outermost_function_or_property(self):
        names = {number: freezer.holder(SOURCE, number) for number, text in enumerate(SOURCE, 1) if "two()" in text}
        self.assertEqual(["demo.Box.Companion.one", "demo.Box.held", "demo.Box.outer", "demo.job"], list(names.values()))

    def test_the_name_in_a_key(self):
        for key, name in {
            "v1:function:a.B.c:[a.D](kotlin.Int)": "a.B.c",
            "v1:function:a.BTest.does this: that:()": "a.BTest.does this: that",
            "v1:function:a.c:<T:a.B>[T](vararg kotlin.Function1<T,T>)": "a.c",
            "v1:property:a.B.held": "a.B.held",
        }.items():
            self.assertEqual(name, freezer.entry_name(key))

    def test_drift_changes_each_kind_once_and_leaves_shared_names(self):
        entries = [freezer.Entry(f"v1:function:a.f{n}:()", 1 + n % 2) for n in range(12)]
        entries += [freezer.Entry("v1:function:a.g:(kotlin.Int)", 1), freezer.Entry("v1:function:a.g:()", 1)]
        held = {f"a.f{n}": [f"A.kt:{10 * n + i}" for i in range(1 + n % 2)] for n in range(12)} | {"a.g": ["A.kt:1", "A.kt:2"]}
        self.assertEqual([], freezer.check_baseline(freezer.RULES[0], entries, held))
        made = freezer.drift(entries, held, random.Random(1))
        now, before = {e.key: e.calls for e in made.entries}, {e.key: e.calls for e in entries}
        self.assertEqual(made.exceeded, {k for k, n in now.items() if n < before[k]})
        self.assertEqual(made.stale, {k for k, n in now.items() if n > before[k]})
        gone = before.keys() - now.keys()
        self.assertEqual(made.unlisted, {site for key in gone for site in held[freezer.entry_name(key)]})
        self.assertEqual((freezer.EXCEEDED, freezer.STALE, freezer.UNLISTED), (len(made.exceeded), len(made.stale), len(gone)))
        self.assertFalse([k for k in made.stale | made.exceeded | gone if ":a.g:" in k])
        self.assertEqual(1, len(freezer.check_baseline(freezer.RULES[0], entries[1:], held)))

    def test_a_library_call_needs_its_overload_and_its_spelling(self):
        function = freezer.LIBRARY_QUESTIONS[0].functions[0]
        call = SimpleNamespace(owner=function.owner, name=function.name, descriptor=function.descriptor)
        other = SimpleNamespace(owner=function.owner, name=function.name, descriptor="()V")
        method = SimpleNamespace(path="A.kt", calls=[(call, 1), (other, 2), (call, 3), (call, 99)], inlined=[])
        self.assertEqual({"A.kt:1"}, freezer.library_sites([method], {"A.kt": ["a.toList()", "b.toList()", "inlined"]}, function))


class ReplacementTest(unittest.TestCase):
    def test_the_project_is_the_same_each_time_and_each_verb_has_each_fate(self):
        made = replacement.project()
        self.assertEqual(made.files, replacement.project().files)
        for verb in replacement.VERBS:
            for fate in set(replacement.Fate) - {replacement.Fate.OTHER}:
                self.assertTrue(made.sites(verb, fate), (verb, fate))

    def test_a_case_does_not_change_after_it_is_made(self):
        with self.assertRaises(dataclasses.FrozenInstanceError):
            CASE.id = "two"


if __name__ == "__main__":
    unittest.main()
