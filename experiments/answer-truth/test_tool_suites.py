"""Checks of the tool suites that need no model, no Kast and no checkout of http4k."""

import contextlib
import dataclasses
import io
import json
import random
import shutil
import socket
import subprocess
import sys
import tarfile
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
import tool_suites_ask as direct
import tool_suites_freeze as freezer
import tool_suites_provider as provider
import tool_suites_run as runner
import tool_suites_sandbox as sandbox
from evidence import EvidenceError
from tool_suites import Case, Control, Suite, Verdict, Workspace

ON_LINUX = unittest.skipUnless(sys.platform == "linux", "/proc is a part of Linux")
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
    def test_a_record_holds_each_planned_pair(self):
        cases = suites.load()
        planned = suites.paired_cases(cases)
        episodes = [
            suites.Episode(case.id, case.suite, arm, Verdict.TRUSTED, suites.Spent(1.0), 1.0, 0, 0)
            for case in planned for arm in ("kast", "source")
        ]
        kept = [line.split("\t")[0] for line in suites.observations(episodes, cases).splitlines()[1:]]
        record = Path(suites.__file__).parents[1] / "evidence/agent-answers/observations.tsv"
        self.assertEqual(kept, [line.split("\t")[0] for line in record.read_text().splitlines()[1:]])
        with self.assertRaisesRegex(EvidenceError, "NOT_THE_PLANNED_SAMPLE: 1 absent .*, 0 unplanned"):
            suites.observations(episodes[2:], cases)
        with self.assertRaisesRegex(EvidenceError, "NOT_THE_PLANNED_SAMPLE: 0 absent .*, 1 unplanned"):
            suites.observations([*episodes, dataclasses.replace(episodes[0], case="x"), dataclasses.replace(episodes[1], case="x")], cases)

    def test_pairs_and_cost(self):
        episode = lambda case, arm, verdict, usd: suites.Episode(case, Suite.UNTESTED, arm, verdict, suites.Spent(usd), 60 * usd, 0, 0)
        summary = suites.summarize([
            episode("p", "source", Verdict.MISLEADING, 1.0), episode("p", "kast", Verdict.TRUSTED, 0.5),
            episode("q", "source", Verdict.TRUSTED, 1.0), episode("q", "kast", Verdict.CAUTIOUS, 0.5),
        ])
        self.assertEqual(summary["untested-functions"], summary[suites.ALL])
        summary = summary[suites.ALL]
        self.assertEqual({"pairs": 2, "time_ratio": 0.5, "faster": 2, "slower": 0, "time_p": 0.5,
                          "only_kast_trusted": 1, "only_base_trusted": 1, "trusted_p": 1.0,
                          "cost_pairs": 2, "cost_ratio": 0.5, "costs_less": 2, "costs_more": 0, "cost_p": 0.5}, summary["against"]["source"]["kast"])
        self.assertEqual(1, summary["arms"]["source"]["misleading"])
        # The wrong answer is paid too.
        self.assertEqual((2.0, 120.0), (summary["arms"]["source"]["usd_per_trusted"], summary["arms"]["source"]["seconds_per_trusted"]))

    def test_the_new_kast_is_compared_with_each_base_and_each_group_of_cases_is_apart(self):
        episode = lambda case, arm, seconds: suites.Episode(case, Suite.TYPE_FACTS, arm, Verdict.TRUSTED, suites.Spent(1.0), seconds, 0, 0)
        summary = suites.summarize([episode(case, arm, seconds) for case in ("type-facts-core-routing", "type-facts-connect-amazon")
                                    for arm, seconds in (("source", 10.0), ("kast", 20.0), ("kast-before", 40.0))])
        for part in (suites.ALL, suites.DEVELOPED, suites.OTHER):
            against = summary[part]["against"]
            self.assertEqual({"source", "kast-before"}, set(against))
            self.assertEqual((2.0, 0.5), (against["source"]["kast"]["time_ratio"], against["kast-before"]["kast"]["time_ratio"]))
        self.assertEqual((2, 1, 1), tuple(summary[part]["arms"]["kast"]["sessions"] for part in (suites.ALL, suites.DEVELOPED, suites.OTHER)))

    def test_each_case_that_a_change_was_developed_on_exists(self):
        self.assertLessEqual(suites.DEVELOPED_ON, {case.id for case in suites.load()})

    def test_a_time_limit_counts_as_not_trusted_with_its_cost_unknown(self):
        case = next(c for c in suites.load() if c.suite is Suite.UNTESTED)
        right = suites.control_reply(case, Control.CORRECT)
        with unittest.mock.patch.object(agent, "run", return_value=agent.TimedOut()), \
                unittest.mock.patch.dict(agent.os.environ, {"TOOL_SUITES_PROVIDER": "claude", "TOOL_SUITES_MODEL": "any",
                                                                 "TOOL_SUITES_HTTP4K": "/nowhere"}):
            stopped = agent.call_session("", {"config": {"arm": "source"}}, {"vars": {"case": case.id}})
        rows = [{"vars": {"case": case.id}, "provider": {"label": arm}, "response": response}
                for arm, response in (("source", stopped), ("kast", {"output": right, "cost": 0.5, "metadata": {"seconds": 30.0}}))]
        with tempfile.TemporaryDirectory() as made:
            path = Path(made) / "results.json"
            path.write_text(json.dumps({"results": {"results": rows}}), encoding="utf-8")
            episodes, failed = suites.read_results(path)
        summary = suites.summarize(episodes)[suites.ALL]
        self.assertEqual((), failed)
        self.assertEqual((1, 1), (summary["arms"]["source"]["timed_out"], summary["arms"]["source"]["cost_unknown"]))
        self.assertEqual(suites.TIME_LIMIT_SECONDS, summary["arms"]["source"]["seconds"])
        against = summary["against"]["source"]["kast"]
        self.assertEqual((1, 1, 0), (against["pairs"], against["only_kast_trusted"], against["cost_pairs"]))


class AgentTest(unittest.TestCase):
    def seen(self, arm, root, *paths):
        """What a session of the arm finds at each path below `root`."""
        return [found.value for found in sandbox.look(self.confined(arm, root), [root / path if isinstance(path, str) else path for path in paths])]

    def confined(self, arm, root):
        """The sandbox of a session of the arm, and small files for each thing that it can see or not."""
        kast = agent.Kast(root / "bin/kast", root / "kast", root / "store")
        for path in (root / "work/src/a.kt", root / "work/build/a.class", root / "records/r", root / "bin/kast", root / "store/s", kast.skill / "SKILL.md",
                     kast.skill / "scripts/kast-recipe"):
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("text", encoding="utf-8")
        (root / "session").mkdir()
        place = agent.Place.make(root / "session", {"rule.json": "{}"}, agent.PLUGIN)
        with unittest.mock.patch.object(agent, "build_directories", lambda work: [work / "build"]), \
                unittest.mock.patch.dict(agent.os.environ, {"PATH": f"{root / 'bin'}:{agent.os.environ['PATH']}"}):
            return sandbox.Sandbox.write(agent.isolation(arm, root / "work", place, root / "records", kast, ()), root / "rules")

    def test_each_arm_loses_the_answers_and_only_source_loses_kast(self):
        installed = "kast/installation/share/kast/agent-tools/plugins/kast/skills/kast"
        answers = (suites.CASES, "records/r", "work/build/a.class", f"{installed}/SKILL.md", Path("/tmp"))
        # `kast find`, `kast uses` and each other recipe run this file of the installed skill.
        kast = ("bin/kast", "store/s", "session/plugin/skills/kast/SKILL.md", f"{installed}/scripts/kast-recipe")
        # A session can list the build output, and it can open nothing there.
        inputs = ("work/src/a.kt", "work", "work/build", "session/inputs/rule.json", "session/tmp")
        for arm, reach in ((agent.Arm.SOURCE, False), (agent.Arm.KAST, True), (agent.Arm.GUIDED, True)):
            with self.subTest(arm), tempfile.TemporaryDirectory() as made:
                found = self.seen(arm, Path(made), *answers, *kast, *inputs)
                self.assertEqual([False] * 5 + [reach] * 4 + [True] * 5, [state == "readable" for state in found], found)

    def test_a_session_lists_the_names_of_the_build_output(self):
        with tempfile.TemporaryDirectory() as made:
            root = Path(made).resolve()
            asked = agent.subprocess.run(self.confined(agent.Arm.SOURCE, root).around(["ls", str(root / "work/build")]), capture_output=True, text=True, check=False)
            self.assertEqual("a.class\n", asked.stdout, asked.stderr)

    @ON_LINUX
    def test_a_process_outside_gives_no_way_to_a_hidden_file(self):
        with tempfile.TemporaryDirectory() as made:
            root = Path(made).resolve()
            confined = self.confined(agent.Arm.SOURCE, root)
            with (root / "records/r").open(encoding="utf-8") as opened:
                outside = Path("/proc") / str(agent.os.getpid())
                ways = [outside / "root" / root.relative_to("/") / "records/r", outside / "fd" / str(opened.fileno()), outside / "environ"]
                self.assertEqual("text", ways[0].read_text(encoding="utf-8"))
                self.assertNotIn("readable", [found.value for found in sandbox.look(confined, ways)])

    def test_a_session_writes_only_in_its_temporary_directory(self):
        with tempfile.TemporaryDirectory() as made:
            root = Path(made)
            confined = self.confined(agent.Arm.SOURCE, root)
            script = "for path in work/new work/src/a.kt session/inputs/rule.json session/tmp/new; do (echo x > $path) 2>/dev/null && echo $path; done; rm -f work/src/a.kt"
            done = agent.subprocess.run(confined.around(["sh", "-c", script]), cwd=root, capture_output=True, text=True, check=False)
            self.assertEqual("session/tmp/new\n", done.stdout)
            for directory in (Path("/tmp"), Path("/var/tmp"), Path(tempfile.gettempdir())):
                other = directory / f"case-{agent.uuid.uuid4().hex}"
                agent.subprocess.run(confined.around(["touch", str(other)]), capture_output=True, check=False)
                self.assertFalse(other.exists(), other)
            self.assertEqual("text", (root / "work/src/a.kt").read_text(encoding="utf-8"))

    def test_no_other_name_opens_a_hidden_file(self):
        with tempfile.TemporaryDirectory() as made:
            root = Path(made).resolve()
            confined = self.confined(agent.Arm.SOURCE, root)
            # macOS shows the files of the user below a second path too.
            names = [root / "work/../records/r", Path("/System/Volumes/Data") / root.relative_to("/") / "records/r"]
            (root / "session/tmp/symbolic").symlink_to(root / "records/r")
            self.assertNotIn("readable", [found.value for found in sandbox.look(confined, [*names, root / "session/tmp/symbolic"])])
            for hidden in ("records/r", "work/build/a.class"):
                for way in (["ln"], ["cp"], ["mv"], *([["cp", "-c"]] if sys.platform == "darwin" else [])):
                    with self.subTest(way, hidden=hidden):
                        new = root / "session/tmp/new"
                        agent.subprocess.run(confined.around([*way, str(root / hidden), str(new)]), capture_output=True, check=False)
                        self.assertNotIn("readable", [found.value for found in sandbox.look(confined, [new])])
                        self.assertTrue((root / hidden).is_file())
                        new.unlink(missing_ok=True)

    def test_a_session_cannot_start_a_hidden_program(self):
        with tempfile.TemporaryDirectory() as made:
            root = Path(made).resolve()
            confined = self.confined(agent.Arm.SOURCE, root)
            # The name stays `echo`, because one program can hold many commands and choose by its name.
            for name, codes in (("records/echo", (126, 127)), ("work/build/echo", (126, 127)), ("session/tmp/echo", (0,))):
                shutil.copy("/bin/echo", root / name)
                self.assertEqual(0, agent.subprocess.run([root / name], capture_output=True, check=False).returncode)
                asked = agent.subprocess.run(confined.around(["sh", "-c", f"'{root / name}'"]), capture_output=True, text=True, check=False)
                self.assertIn(asked.returncode, codes, (name, asked.stderr))

    def test_here_documents_of_each_shell_work(self):
        with tempfile.TemporaryDirectory() as made:
            root = Path(made).resolve()
            confined = self.confined(agent.Arm.SOURCE, root)
            with unittest.mock.patch.object(provider.shutil, "which", return_value="/x/claude"):
                environment = provider.launch(provider.Subject(provider.Provider.CLAUDE, "m", "low"), root / "work", root / "session", root / "session/tmp", None).environment
            for shell in filter(None, map(shutil.which, ("sh", "bash", "zsh"))):
                asked = agent.subprocess.run(confined.around([shell, "-c", "cat <<E\ntext\nE"]), env=environment, capture_output=True, text=True, check=False)
                self.assertEqual("text\n", asked.stdout, (shell, asked.stderr))

    def test_the_nearest_mark_decides_in_a_profile_of_macos(self):
        root = Path("/none")
        view = sandbox.View.of([root / "a/b"], [root / "a/b/c"], [root / "a", root / 'q"\\'], [root / "w"])
        self.assertEqual("""(version 1)
(allow default)
(allow file-read-data process-exec* (subpath "/"))
(deny file-read-data process-exec* (subpath "/none/a"))
(deny file-read-data process-exec* (subpath "/none/q\\"\\\\"))
(allow file-read-data process-exec* (subpath "/none/a/b"))
(allow file-read-data (subpath "/none/a/b/c"))
(deny file-read-data process-exec* (require-all (subpath "/none/a/b/c") (vnode-type REGULAR-FILE)))
(deny file-write*)
(allow file-write* (subpath "/none/w"))
""" + sandbox._HERE_DOCUMENTS + "\n", sandbox.seatbelt_profile(view))
        with self.assertRaisesRegex(sandbox.NoIsolation, "NO_ISOLATION: '/none/a.nb' holds a character"):
            sandbox.seatbelt_profile(sandbox.View.of([], [], [root / "a\nb"], []))

    def test_another_system_stops_the_run(self):
        with unittest.mock.patch.object(sandbox.sys, "platform", "win32"), self.assertRaisesRegex(sandbox.NoIsolation, "NO_ISOLATION: .* this is win32"):
            sandbox.System.here()

    def test_answers_inside_a_directory_that_a_session_reads_stop_the_run(self):
        kast = agent.Kast(Path("/x/bin/kast"), Path("/x/kast"), Path("/x/store"))
        with self.assertRaisesRegex(agent.SetupError, "ANSWERS_VISIBLE: /x/work/records is in /x/work"):
            agent.isolation(agent.Arm.SOURCE, Path("/x/work"), agent.Place(Path("/x/session")), Path("/x/work/records"), kast, ())

    @ON_LINUX
    def test_a_machine_without_bubblewrap_stops_the_run(self):
        with tempfile.TemporaryDirectory() as made:
            view, root = sandbox.View.of([], [], [], []), Path(made)
            with unittest.mock.patch.object(sandbox.shutil, "which", return_value=None), \
                    self.assertRaisesRegex(sandbox.NoIsolation, "NO_ISOLATION: bwrap is not on PATH; install the package bubblewrap"):
                sandbox.Sandbox.write(view, root / "absent")
            # A kernel or a container without user namespaces ends `bwrap` with an error too.
            refused = sandbox.Sandbox(("sh", "-c", "echo 'bwrap: No permissions to create new namespace' >&2; exit 1"))
            with self.assertRaisesRegex(sandbox.NoIsolation, "NO_ISOLATION: bwrap: No permissions"):
                sandbox.look(refused, [root])

    def test_a_session_cannot_empty_a_file_of_the_checkout(self):
        with tempfile.TemporaryDirectory() as made:
            root = Path(made).resolve()
            confined = self.confined(agent.Arm.SOURCE, root)
            source = root / "work/src/a.kt"
            agent.subprocess.run(confined.around([sandbox.python_inside(), "-I", "-c", "import os, sys; os.truncate(sys.argv[1], 0)", str(source)]), capture_output=True, check=False)
            self.assertEqual("text", source.read_text(encoding="utf-8"))

    def test_a_session_cannot_change_permissions_or_times_of_the_checkout(self):
        with tempfile.TemporaryDirectory() as made:
            root = Path(made).resolve()
            confined = self.confined(agent.Arm.SOURCE, root)
            paths = [root / "work", root / "work/src", root / "work/src/a.kt", root / "work/build/a.class"]
            state = lambda: [(path.stat().st_mode, path.stat().st_mtime_ns) for path in paths]
            before = state()
            agent.subprocess.run(confined.around(["sh", "-c", "touch -t 200001010000 src/a.kt; chmod 0 src/a.kt build/a.class src ."]), cwd=root / "work", capture_output=True, check=False)
            self.assertEqual(before, state())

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
            sockets = Path("/tmp") / f"kast-{agent.uuid.uuid4().hex}"
            sockets.mkdir()
            try:
                confined = self.confined(agent.Arm.KAST, Path(made))
                self.assertEqual([False, True], [found is sandbox.Seen.READABLE for found in sandbox.look(confined, [Path(other), sockets])])
                with socket.socket(socket.AF_UNIX) as host:
                    host.bind(str(sockets / "s"))
                    host.listen()
                    client = "import socket, sys; socket.socket(socket.AF_UNIX).connect(sys.argv[1])"
                    asked = agent.subprocess.run(confined.around([sandbox.python_inside(), "-I", "-c", client, str(sockets / "s")]), capture_output=True, text=True, check=False)
                    self.assertEqual(0, asked.returncode, asked.stderr)
            finally:
                shutil.rmtree(sockets)

    def test_a_search_for_the_word_is_no_call_of_kast(self):
        for text in ("kast find x", "cd a; kast uses --ref r", "for r in a; do kast uses --ref $r; done", "x=$(kast find y)", "timeout 30 kast status",
                     "cat a | xargs kast find", "A=1 kast find x"):
            self.assertTrue(provider._KAST_CALL.search(text), text)
        for text in ("grep -rn kast .", "grep 'kast find' README.md", "cat docs/kast.md", "ls /tmp/kast-1", ""):
            self.assertFalse(provider._KAST_CALL.search(text), text)

    def test_each_guide_names_a_heading_that_the_skill_ships(self):
        for suite in Suite:
            section = agent.guide(suite)
            headings = [line.lstrip("#").strip().removeprefix("Example — ").removeprefix("Details — ")
                        for line in (agent.SKILL / section.file).read_text(encoding="utf-8").splitlines() if line.startswith("#")]
            self.assertIn(section.heading, headings)

    def test_a_missing_setting_has_a_name(self):
        with self.assertRaisesRegex(agent.SetupError, "MISSING_ENV: set TOOL_SUITES_ABSENT"):
            agent.setting("TOOL_SUITES_ABSENT")

    def test_a_kast_arm_refuses_the_version_of_another_arm(self):
        kast = agent.Kast(Path("/x/kast"), Path("/x"), Path("/x"))
        with unittest.mock.patch.dict(agent.os.environ, {"TOOL_SUITES_KAST_VERSION": "0.0.9000"}), \
                unittest.mock.patch.object(agent, "installed_version", return_value="0.0.9000"):
            self.assertEqual("0.0.9000", agent.check_version(agent.Arm.KAST, kast))
            with self.assertRaisesRegex(agent.SetupError, "WRONG_KAST: arm kast-before measures 0.0.6305, and 0.0.9000 is installed"):
                agent.check_version(agent.Arm.BEFORE, kast)

    def test_the_older_arm_gets_the_older_skill(self):
        packed = io.BytesIO()
        with tarfile.open(fileobj=packed, mode="w") as archive:
            for path in ("skills/kast/SKILL.md", "hooks/hooks.json"):
                name = tarfile.TarInfo(f"agent-tools/{path}")
                name.size = 3
                archive.addfile(name, io.BytesIO(b"old"))
        original = agent.subprocess.run

        def answer(arguments, **options):
            return SimpleNamespace(returncode=0, stdout=packed.getvalue()) if arguments[0] == "git" else original(arguments, **options)

        with tempfile.TemporaryDirectory() as made, unittest.mock.patch.object(agent.subprocess, "run", answer):
            (Path(made) / "place").mkdir()
            place = agent.Place.make(Path(made) / "place", {}, agent.plugin_of(agent.Arm.BEFORE, Path(made)))
            self.assertEqual(["old", "old"], [path.read_text(encoding="utf-8") for path in (place.skill / "SKILL.md", place.plugin / "hooks/hooks.json")])
            self.assertTrue(agent.arm_text(agent.Arm.BEFORE, Suite.UNTESTED, place.skill, provider.Delivery.PROMPT).endswith("old"))
            self.assertEqual(agent.PLUGIN, agent.plugin_of(agent.Arm.KAST, Path(made)))

    def test_only_the_plugin_differs_between_two_arms_of_claude(self):
        with unittest.mock.patch.object(provider.shutil, "which", lambda name: f"/x/{name}"):
            source, kast = (provider.launch(self.CLAUDE, Path("/w"), Path("/s"), Path("/t"), plugin) for plugin in (None, Path("/s/plugin")))
        self.assertEqual([*source.command, "--plugin-dir", "/s/plugin"], list(kast.command))
        self.assertEqual(source.environment, kast.environment)
        skill = agent.SKILL
        self.assertEqual("", agent.arm_text(agent.Arm.KAST, Suite.UNTESTED, skill, provider.delivery(provider.Provider.CLAUDE)))
        self.assertNotIn((skill / "SKILL.md").read_text(encoding="utf-8"),
                         agent.arm_text(agent.Arm.GUIDED, Suite.UNTESTED, skill, provider.delivery(provider.Provider.CLAUDE)))

    def test_a_session_that_did_not_get_its_plugin_is_no_answer(self):
        def trace(skills, outcome, output):
            events = ({"type": "system", "subtype": "hook_response", "outcome": outcome, "output": output},
                      {"type": "system", "subtype": "init", "skills": skills})
            return [agent.Stamped(1.0, json.dumps(event)) for event in events]

        text = json.dumps({"hookSpecificOutput": {"additionalContext": "Kast answers"}})
        whole, bare = trace(["run", "kast:kast"], "success", text), trace(["run"], "success", "")
        provider.check_delivery(self.CLAUDE, whole, True)
        provider.check_delivery(self.CLAUDE, bare, False)
        provider.check_delivery(self.SOL, [], True)
        for given, with_kast in ((bare, True), (whole, False), (trace(["run"], "success", text), True), (trace(["kast:kast"], "success", ""), True),
                                 (trace(["kast:kast"], "error", text), True), ([], True)):
            with self.subTest(given), self.assertRaisesRegex(agent.NoAnswer, "WRONG_DELIVERY"):
                provider.check_delivery(self.CLAUDE, given, with_kast)

    def test_calls_beside_each_other_count_once(self):
        self.assertEqual(6.0, provider.covered([(1.0, 4.0), (2.0, 3.0), (3.0, 5.0), (8.0, 10.0)]))

    def test_the_process_gives_stamped_lines_and_a_time_limit_keeps_them(self):
        environment = {"PATH": agent.os.environ["PATH"]}
        trace, _, code, errors = agent._observe(["sh", "-c", "cat; echo wrong >&2; exit 3"], environment, "a\nb\n", Path("/"))
        self.assertEqual((["a", "b"], 3, "wrong\n"), ([line.text for line in trace], code, errors))
        with unittest.mock.patch.object(agent, "TIME_LIMIT_SECONDS", 0.5):
            trace, seconds, code, _ = agent._observe(["sh", "-c", "echo first; sleep 30"], environment, "", Path("/"))
        self.assertEqual((["first"], None), ([line.text for line in trace], code))
        self.assertLess(seconds, 10)

    CLAUDE = provider.Subject(provider.Provider.CLAUDE, "any", "low")
    SOL = provider.Subject(provider.Provider.CODEX, "gpt-6.2-sol", "low")

    def codex(self, *events):
        return agent.read_trace(self.SOL, [agent.Stamped(2.0 * n, json.dumps(e)) for n, e in enumerate(events, 1)], 14.0)

    def test_a_codex_trace_gives_the_reply_the_price_and_the_time_in_kast(self):
        def item(moment, name, kind, **rest):
            return {"type": f"item.{moment}", "item": {"id": name, "type": kind, **rest}}

        find, search = "/bin/bash -c 'kast find x'", "/bin/bash -c \"grep -rn 'kast find' .\""
        usage = {"input_tokens": 1_000_000, "cached_input_tokens": 600_000, "cache_write_input_tokens": 100_000, "output_tokens": 10_000}
        events = (
            item("started", "1", "command_execution", command=find), item("completed", "1", "command_execution", command=find),
            item("started", "2", "command_execution", command=search), item("completed", "2", "command_execution", command=search),
            item("completed", "0", "tool_call", tool="exec"), item("completed", "3", "reasoning", text="r"), {"type": "error", "message": "Reconnecting"}, item("completed", "4", "agent_message", text="done"),
        )
        session = self.codex(*events, {"type": "turn.completed", "usage": usage})
        self.assertEqual(("done", 2, 1, 2.0), (session.reply, session.tool_calls, session.kast_calls, session.kast_seconds))
        self.assertAlmostEqual(0.3 * 2.00 + 0.6 * 0.10 + 0.1 * 2.50 + 0.01 * 10.00, session.usd)
        for ending in ({"type": "turn.failed", "error": {"message": "no"}}, {"type": "turn.started"}):
            with self.assertRaisesRegex(agent.NoAnswer, "HARNESS_ERROR"):
                self.codex(*events, ending)

    def test_a_subject_needs_a_known_provider_and_a_codex_model_needs_a_price(self):
        for name, model, error in (("other", "m", "UNKNOWN_PROVIDER: other"), ("codex", "gpt-0", "UNKNOWN_PRICE: add gpt-0"), ("codex", "", "MISSING_ENV")):
            with unittest.mock.patch.dict(agent.os.environ, {"TOOL_SUITES_PROVIDER": name, "TOOL_SUITES_MODEL": model}), \
                    self.assertRaisesRegex(agent.SetupError, error):
                provider.Subject.chosen()

    def test_a_nested_codex_cannot_borrow_or_replace_the_current_login(self):
        with tempfile.TemporaryDirectory() as made:
            home, session = Path(made) / "home", Path(made) / "session"
            home.mkdir()
            session.mkdir()
            login = home / "auth.json"
            login.write_text("private login", encoding="utf-8")
            with unittest.mock.patch.dict(agent.os.environ, {"CODEX_HOME": str(home), "CODEX_API_KEY": " "}):
                self.assertIn(home, provider.own_state(Path("/home")))
                with self.assertRaisesRegex(agent.SetupError, "MISSING_CREDENTIAL: .*session"):
                    provider.launch(self.SOL, Path("/w"), session, session, None)
                self.assertEqual([], list(session.iterdir()))
                self.assertEqual("private login", login.read_text(encoding="utf-8"))

    def test_no_provider_gets_the_key_of_the_other(self):
        keys = {"CODEX_API_KEY": "o", "ANTHROPIC_API_KEY": "a", "GH_TOKEN": "g"}
        with tempfile.TemporaryDirectory() as made, unittest.mock.patch.object(provider.shutil, "which", lambda name: f"/x/{name}"), \
                unittest.mock.patch.dict(agent.os.environ, keys):
            for subject, held in ((self.CLAUDE, {"ANTHROPIC_API_KEY"}), (self.SOL, {"CODEX_API_KEY"})):
                self.assertEqual(held, keys.keys() & provider.launch(subject, Path("/w"), Path(made), Path(made), None).environment.keys())

    def test_the_trace_gives_the_reply_and_counts_kast(self):
        def use(command, name):
            return {"type": "assistant", "message": {"content": [{"type": "tool_use", "id": name, "name": "Bash", "input": {"command": command}}]}}

        def done(name):
            return {"type": "user", "message": {"content": [{"type": "tool_result", "tool_use_id": name}]}}

        usage = dict.fromkeys(("input_tokens", "output_tokens", "cache_read_input_tokens", "cache_creation_input_tokens"), 1)
        result = {"type": "result", "result": "done", "total_cost_usd": 0.1, "num_turns": 3, "usage": usage}
        search = {"type": "assistant", "message": {"content": [{"type": "tool_use", "id": "s", "input": {"pattern": "kast", "path": "."}}]}}
        load = {"type": "assistant", "message": {"content": [{"type": "tool_use", "id": "o", "name": "Skill", "input": {"skill": "kast:kast"}}]}}
        events = (use("kast find x", "k"), done("k"), use("ls /tmp/kast-1", "l"), done("l"), search, done("s"), load, done("o"), result)
        session = agent.read_trace(self.CLAUDE, [agent.Stamped(2.0 * n, json.dumps(e)) for n, e in enumerate(events, 1)], 18.0)
        self.assertEqual(("done", 4, 1, 1, 2.0),
                         (session.reply, session.tool_calls, session.kast_calls, session.skill_loads, session.kast_seconds))
        with self.assertRaisesRegex(agent.NoAnswer, "HARNESS_ERROR"):
            agent.read_trace(self.CLAUDE, [agent.Stamped(1.0, json.dumps(result | {"is_error": True}))], 2.0)


class DirectTest(unittest.TestCase):
    def test_each_overload_of_the_library_cases_has_a_key(self):
        self.assertEqual({q.id: {f.label for f in q.functions} for q in freezer.LIBRARY_QUESTIONS}, {name: set(keys) for name, keys in direct.KEYS.items()})

    def test_the_line_is_the_one_of_the_keyword_and_offsets_count_utf_16(self):
        text = "// \U0001f600 fun\n@Fun\nprivate fun <T>\n    T.name() = 1\n"
        with tempfile.TemporaryDirectory() as made:
            Path(made, "A.kt").write_text(text, encoding="utf-8")
            offset = len(text[: text.index("name")].encode("utf-16-le")) // 2
            self.assertEqual("A.kt:3", direct.fun_line(Path(made), {"file": "A.kt", "name_offset": offset}))

    def test_a_right_list_that_kast_calls_partial_is_exact_and_not_complete(self):
        answered = direct.Answered(("COMPLETE", "PARTIAL"), 1.0, {"a": CASE.expected["a"]}, ())
        row = direct.compare(CASE, agent.Arm.KAST, answered)
        self.assertEqual((False, True), (row["complete"], row["exact"]))
        row = direct.compare(CASE, agent.Arm.KAST, dataclasses.replace(answered, states=("COMPLETE",), lists={"b": frozenset({"x.kt:9"})}))
        self.assertEqual((True, False, {"a": ["x.kt:1", "x.kt:2"]}, {"b": ["x.kt:9"]}), (row["complete"], row["exact"], row["missed"], row["extra"]))


class ExistingSessionTest(unittest.TestCase):
    def test_source_needs_no_provider_and_exposes_only_question_inputs_and_scratch_space(self):
        case = next(case for case in suites.load() if case.inputs)
        with tempfile.TemporaryDirectory() as made, unittest.mock.patch.dict(agent.os.environ, {}, clear=True):
            out = Path(made).resolve() / "task"
            command = ["session", case.id, "source", "--out", str(out)]
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, runner.main(command))
                self.assertEqual(2, runner.main(command))
            self.assertEqual({"question.txt", "inputs", "tmp"}, {p.name for p in out.iterdir()})
            self.assertEqual([], list((out / "tmp").iterdir()))
            self.assertEqual(case.inputs, {p.name: p.read_text(encoding="utf-8") for p in (out / "inputs").iterdir()})
            expected = case.prompt.replace("INPUTS", str(out / "inputs"))
            self.assertEqual(f"{expected}\nThe temporary directory is {out / 'tmp'}. You can write nowhere else.\n",
                             (out / "question.txt").read_text(encoding="utf-8"))

    def test_each_kast_session_requires_the_tool_before_writing_a_task(self):
        case = suites.load()[0]
        with tempfile.TemporaryDirectory() as made, unittest.mock.patch.dict(agent.os.environ, {"PATH": made}, clear=True):
            out = Path(made) / "task"
            for arm in ("kast", "kast-before", "guided"):
                with self.subTest(arm), contextlib.redirect_stdout(io.StringIO()) as said:
                    self.assertEqual(2, runner.main(["session", case.id, arm, "--out", str(out)]))
                    self.assertIn("MISSING_TOOL: kast", said.getvalue())
                    self.assertFalse(out.exists())

    def test_grading_refuses_a_reply_link_to_a_file_outside_the_session(self):
        case = suites.load()[0]
        with tempfile.TemporaryDirectory() as made, contextlib.redirect_stdout(io.StringIO()) as said:
            reply_file = Path(made) / "answer.json"
            reply_file.symlink_to(suites.CASES)
            self.assertEqual(2, runner.main(["grade", case.id, str(reply_file)]))
            self.assertIn("INVALID_REPLY", said.getvalue())

    def test_the_existing_session_is_graded_without_a_provider_or_a_paid_result(self):
        case = next(case for case in suites.load() if case.size)
        with tempfile.TemporaryDirectory() as made, unittest.mock.patch.dict(agent.os.environ, {}, clear=True):
            answer = Path(made) / "reply"
            for correct, code, verdict in ((True, 0, "TRUSTED"), (False, 1, "MISLEADING")):
                items = {label: sorted(values) if correct else [] for label, values in case.expected.items()}
                answer.write_text(json.dumps(dict(items, complete=True)), encoding="utf-8")
                with contextlib.redirect_stdout(io.StringIO()) as said:
                    self.assertEqual(code, runner.main(["grade", case.id, str(answer)]))
                self.assertIn(verdict, said.getvalue())
                self.assertEqual([answer], list(Path(made).iterdir()))


class RunTest(unittest.TestCase):
    def test_the_plan_has_each_session_once_and_alternates_the_first_arm(self):
        blocks = runner.plan(suites.load(), 1)
        self.assertEqual([8, 42, 8], [len(sessions) for sessions in blocks.values()])
        names = [planned.name for sessions in blocks.values() for planned in sessions]
        self.assertEqual(len(names), len(set(names)))
        self.assertEqual({agent.Arm.BEFORE}, {planned.arm for block in ("before-1", "before-2") for planned in blocks[block]})
        pairs = blocks["pairs"]
        for one, two in zip(pairs[::2], pairs[1::2], strict=True):
            self.assertEqual((one.case, {agent.Arm.SOURCE, agent.Arm.KAST}), (two.case, {one.arm, two.arm}))
        self.assertIn(sum(planned.arm is agent.Arm.SOURCE for planned in pairs[::2]), (10, 11))
        self.assertEqual(blocks, runner.plan(suites.load(), 1))
        self.assertNotEqual(blocks, runner.plan(suites.load(), 2))

    def start(self, out, limit, cost=1.0, broken=()):
        """Run three sessions with a provider that answers each one, or fails for the names in `broken`."""
        asked = []

        def ask(planned, target):
            asked.append(planned.name)
            response = {"error": "HARNESS_ERROR"} if planned.name in broken else {"output": "none", "cost": cost, "metadata": {"seconds": 5.0}}
            row = {"vars": {"case": planned.case.id}, "provider": {"label": planned.arm.value}, "response": response}
            target.write_text(json.dumps({"results": {"results": [row]}}), encoding="utf-8")

        with unittest.mock.patch.object(runner, "ask", ask), contextlib.redirect_stdout(io.StringIO()) as said:
            code = runner.run(self.sessions, out, limit)
        return code, asked, said.getvalue()

    def setUp(self):
        self.sessions = runner.plan(suites.load(), 1)["pairs"][:3]

    def test_a_block_continues_after_a_broken_session_and_keeps_it(self):
        names = [planned.name for planned in self.sessions]
        with tempfile.TemporaryDirectory() as made:
            out = Path(made)
            code, asked, said = self.start(out, 40.0, broken=(names[1],))
            self.assertEqual((1, names[:2]), (code, asked))
            self.assertIn("BROKEN_SESSION", said)
            self.assertEqual((0, names[1:]), self.start(out, 40.0)[:2])
            self.assertEqual((0, []), self.start(out, 40.0)[:2])
            self.assertEqual(1, len(list(out.glob(f"{names[1]}.broken-*"))))
            self.assertEqual(3.0 + runner.UNKNOWN_USD, runner.spent(out))

    def test_a_directory_takes_the_sessions_of_one_run_only(self):
        now = {"kast": "0.0.1", "model": "m"}
        with tempfile.TemporaryDirectory() as made:
            out = Path(made)
            runner.bind(out, now)
            runner.bind(out, dict(now))
            with self.assertRaisesRegex(agent.SetupError, "RUN_CHANGED: .* kast: 0.0.1 before, 0.0.2 now$"):
                runner.bind(out, now | {"kast": "0.0.2"})
            (out / "run.json").unlink()
            (out / "a.kast.result.json").write_text("{}", encoding="utf-8")
            with self.assertRaisesRegex(agent.SetupError, "RUN_UNKNOWN"):
                runner.bind(out, now)

    def test_warming_accepts_a_partial_answer_and_refuses_a_failure(self):
        kast = agent.Kast(Path("kast"), Path("installation"), Path("store"))
        sessions = [planned for planned in runner.plan(suites.load(), 1)["pairs"] if planned.case.workspace is suites.Workspace.HTTP4K][:1]
        for code, ready in ((0, True), (10, True), (2, False)):
            answered = subprocess.CompletedProcess([], code, stdout="{}", stderr="")
            with self.subTest(code=code), unittest.mock.patch.object(runner, "checkout", lambda _: Path(".")), \
                    unittest.mock.patch.object(runner.subprocess, "run", lambda *_, **__: answered):
                if ready:
                    self.assertEqual({"http4k"}, set(runner.warm(sessions, kast)))
                else:
                    with self.assertRaisesRegex(agent.SetupError, "KAST_NOT_READY: http4k"):
                        runner.warm(sessions, kast)

    def test_the_limit_stops_the_run_before_the_next_session(self):
        with tempfile.TemporaryDirectory() as made:
            code, asked, said = self.start(Path(made), 2.0)
        self.assertEqual((3, 2), (code, len(asked)))
        self.assertIn("SPENDING_LIMIT: $2.00 of $2.00 is spent, and 1 sessions", said)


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
