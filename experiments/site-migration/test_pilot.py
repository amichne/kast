import contextlib
import io
import json
import os
import shutil
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import episode_runner
import pilot
import support
from episode_runner import Arm
from pilot import Set
from site_oracle import TaskError
from test_episode_runner import PI_CREDENTIAL, PI_LINE

QUIET = PI_LINE.replace("kast uses --name old", "grep -rn old src")
# The stand-in Pi counts its starts. `fail` in its directory makes it end as Pi does at a provider's usage limit.
PI = """#!/bin/sh
here={bin}
[ "$1" = "--version" ] && {{ echo {version}; exit 0; }}
pwd >> "$here/starts"
if [ -f "$here/fail" ]; then echo '{failed}'; exit 0; fi
echo '{line}'
sed -i 's/val a = old()/val a = fresh()/' src/A.kt
command -v kast > /dev/null && echo '[{{"file": "src/A.kt", "line": 3, "status": "changed", "reason": ""}}]' > site-account.json
exit 0
"""
FAILED = json.dumps({"type": "message_end", "message": {"role": "assistant", "stopReason": "error", "usage": {
    "input": 0, "output": 0, "cacheRead": 0, "cacheWrite": 0}}})


class PilotTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.top = Path(self.directory.name).resolve()
        base = support.workspace(self.top / "origins" / "example" / "demo")
        real = pilot.HERE
        self.study = self.top / "experiments" / "site-migration"
        for name in [*pilot.FROZEN, *pilot.SHARED]:
            target = self.study / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(real / name, target)
        tasks = [{**support.task(base), "id": name, "java_version": "17"} for name in ("one", "two")]
        development = {**support.task(base), "id": "check", "java_version": "17"}
        (self.study / "tasks.json").write_text(json.dumps({"tasks": tasks, "development": [development]}))
        self.bin = self.top / "bin"
        self.bin.mkdir()
        self.protocol(harness="pi")
        self.tool("pi", PI.format(bin=self.bin, version="1.0", failed=FAILED, line=QUIET))
        self.kast(json.dumps({"installedBuild": {"value": {"mainRevision": "a" * 40, "buildRevision": "b" * 40}}}))
        (self.top / "jdk" / "bin").mkdir(parents=True)
        (self.top / "jdk" / "bin" / "java").write_text("")
        (self.top / "SKILL.md").write_text("SKILL TEXT")
        (self.top / "auth.json").write_text(PI_CREDENTIAL)
        self.state = self.top / "state"
        # Stand-ins and system directories only: an agent on the developer's own PATH must be out of reach of a test.
        for patch in (mock.patch.object(pilot, "HERE", self.study), mock.patch.dict(os.environ, {
                "PATH": os.pathsep.join([str(self.bin), "/usr/bin", "/bin"]), "JAVA_HOME_17": str(self.top / "jdk"),
                "SITE_MIGRATION_STATE": str(self.state), "KAST_SKILL_FILE": str(self.top / "SKILL.md"),
                "PI_AUTH_FILE": str(self.top / "auth.json")})):
            patch.start()
            self.addCleanup(patch.stop)
        pilot.freeze()

    def tearDown(self):
        self.directory.cleanup()

    def protocol(self, **parameters: str) -> None:
        document = json.loads((pilot.HERE / "protocol.json").read_text())
        document["parameters"].update({"model": "test-model", "thinking": "low", **parameters})
        (self.study / "protocol.json").write_text(json.dumps(document))

    def kast(self, status: str) -> None:
        self.tool("kast", f"#!/bin/sh\n[ \"$1\" = status ] && {{ echo '{status}'; exit 0; }}\necho 0.0.1\n")

    def tool(self, name: str, text: str) -> None:
        (self.bin / name).write_text(text)
        (self.bin / name).chmod(0o755)

    def pilot(self, *arguments: str) -> str:
        with contextlib.redirect_stdout(io.StringIO()) as out:
            pilot.main(arguments)
        return out.getvalue()

    def warm(self) -> str:
        return self.pilot("warm", "--repositories", str(self.top / "origins") + "/{repository}")

    def refused(self, *arguments: str) -> str:
        with self.assertRaises(TaskError) as raised:
            self.pilot(*arguments)
        return raised.exception.name

    def starts(self) -> int:
        return len((self.bin / "starts").read_text().splitlines()) if (self.bin / "starts").is_file() else 0

    def check(self) -> None:
        self.warm()
        self.pilot("run", "--set", "development")
        self.pilot("grade", "--set", "development")

    def test_the_whole_study_runs_and_a_second_start_adds_no_episode(self):
        self.check()
        self.assertEqual(2, self.starts())
        self.pilot("run", "--set", "pilot")
        self.assertEqual(6, self.starts())
        self.pilot("run", "--set", "pilot")
        self.assertEqual(6, self.starts())
        self.pilot("grade", "--set", "pilot")
        result = json.loads(self.pilot("report", "--set", "pilot"))
        self.assertEqual((2, [], [0, 0]), (result["analyzed_pairs"], result["voided_tasks"], result["differences"]))
        published = sorted(path.name for path in (self.study / "records" / "pilot" / "one.kast").iterdir())
        self.assertEqual(["episode.json", "grade.json", "patch.diff", "site-account.json"], published)
        self.assertEqual([], list(self.state.rglob("auth.json")))

    def test_warm_again_does_nothing_and_a_different_site_list_is_refused(self):
        self.assertEqual(3, len(self.warm().splitlines()))
        self.assertEqual("", self.warm())
        document = json.loads((self.study / "tasks.json").read_text())
        document["tasks"][0]["oracle"]["sites"] = support.SITES[1:]
        (self.study / "tasks.json").write_text(json.dumps(document))
        pilot.freeze()
        with self.assertRaises(TaskError) as raised, mock.patch.dict(os.environ, {"SITE_MIGRATION_STATE": str(self.top / "new-state")}):
            self.warm()
        self.assertEqual("ORACLE_DIFFERS", raised.exception.name)

    def test_the_pilot_needs_the_warm_builds_and_the_graded_harness_check(self):
        self.assertEqual("NOT_WARM", self.refused("run", "--set", "development"))
        self.assertEqual("HARNESS_CHECK_MISSING", self.refused("run", "--set", "pilot"))
        self.assertEqual("INCOMPLETE_SET", self.refused("report", "--set", "pilot"))

    def test_a_provider_failure_stops_the_run_and_the_same_command_resumes(self):
        self.check()
        (self.bin / "fail").write_text("")
        self.assertEqual("HARNESS_STOPPED", self.refused("run", "--set", "pilot"))
        self.assertEqual(3, self.starts())
        (self.bin / "fail").unlink()
        self.pilot("run", "--set", "pilot")
        self.assertEqual(7, self.starts())
        self.assertEqual(["one.source.1"], [path.name for path in (self.state / "interrupted").iterdir()])

    def test_a_start_that_ends_at_the_time_limit_with_no_response_is_not_an_episode(self):
        document = json.loads((self.study / "protocol.json").read_text())
        document["limits"]["time_seconds"] = 4
        (self.study / "protocol.json").write_text(json.dumps(document))
        pilot.freeze()
        self.check()
        working = (self.bin / "pi").read_text()
        self.tool("pi", "#!/bin/sh\n[ \"$1\" = --version ] && { echo 1.0; exit 0; }\nexec sleep 60\n")
        self.assertEqual("HARNESS_STOPPED", self.refused("run", "--set", "pilot"))
        self.tool("pi", working)
        self.assertEqual("", self.pilot("grade", "--set", "pilot"))
        self.pilot("run", "--set", "pilot")
        self.assertEqual(["one.source.1"], [path.name for path in (self.state / "interrupted").iterdir()])

    def test_an_episode_without_its_result_file_is_set_aside_and_runs_again(self):
        self.check()
        partial = self.state / "records" / "pilot" / "one.source"
        partial.mkdir(parents=True)
        (partial / "events.jsonl").write_text("half")
        self.pilot("run", "--set", "pilot")
        self.assertEqual("half", (self.state / "interrupted" / "one.source.1" / "events.jsonl").read_text())

    def test_a_changed_frozen_file_and_a_changed_tool_version_are_refused(self):
        self.check()
        self.tool("pi", PI.format(bin=self.bin, version="2.0", failed=FAILED, line=QUIET))
        self.assertEqual("RUN_CHANGED", self.refused("run", "--set", "development"))
        (self.study / "prompts" / "task.md").write_text("other")
        self.assertEqual("FROZEN_FILE_CHANGED", self.refused("run", "--set", "development"))

    def test_the_run_record_names_the_main_commit_of_the_kast_build(self):
        self.check()
        run = json.loads((self.state / "records" / "development" / "run.json").read_text())
        self.assertEqual(("0.0.1", "a" * 40, "b" * 40), (run["kast_version"], run["kast_main_commit"], run["kast_build_commit"]))
        self.kast(json.dumps({"installedBuild": {"value": {"mainRevision": "c" * 40, "buildRevision": "c" * 40}}}))
        self.assertEqual("RUN_CHANGED", self.refused("run", "--set", "development"))

    def test_an_unknown_kast_build_starts_no_episode(self):
        self.warm()
        for status in ('{"installedBuild": {"state": "UNAVAILABLE", "value": null}}', "not json", "[]"):
            with self.subTest(status):
                self.kast(status)
                self.assertEqual("KAST_BUILD_UNKNOWN", self.refused("run", "--set", "development"))
        self.assertEqual(0, self.starts())

    def test_a_harness_other_than_pi_starts_nothing(self):
        # This stand-in records each start, also one that only asks for a version.
        for name in ("claude", "pi", "kast"):
            self.tool(name, f"#!/bin/sh\necho {name} >> {self.bin}/starts\n")
        self.protocol(harness="claude-code")
        pilot.freeze()
        self.warm()
        self.assertEqual("HARNESS_NOT_PI", self.refused("run", "--set", "development"))
        self.assertEqual(0, self.starts())

    def test_a_state_directory_of_another_freeze_is_refused_by_each_command(self):
        self.check()
        with (self.study / "prompts" / "task.md").open("a") as prompt:
            prompt.write("One more rule.\n")
        pilot.freeze()
        started = self.starts()
        self.assertEqual("STATE_OF_ANOTHER_FREEZE", self.refused("warm"))
        for command in ("run", "grade", "report"):
            for chosen in ("development", "pilot"):
                with self.subTest(command=command, set=chosen):
                    self.assertEqual("STATE_OF_ANOTHER_FREEZE", self.refused(command, "--set", chosen))
        self.assertEqual(started, self.starts())

    def test_the_arms_alternate_and_only_the_kast_arm_finds_kast(self):
        document = json.loads((self.study / "tasks.json").read_text())
        self.assertEqual(["one.source", "one.kast", "two.kast", "two.source"], [e.name for e in pilot.order(document, Set.PILOT)])
        state = pilot.open_state(None)
        self.assertIsNone(shutil.which("kast", path=pilot.arm_path(state, Arm.SOURCE, episode_runner.Harness.PI)))
        self.assertIsNotNone(shutil.which("kast", path=pilot.arm_path(state, Arm.KAST, episode_runner.Harness.PI)))

    def test_each_toolchain_of_the_task_list_needs_its_jdk(self):
        document = json.loads((self.study / "tasks.json").read_text())
        (self.study / "tasks.json").write_text(json.dumps({**document, "toolchains": ["8"]}))
        pilot.freeze()
        with self.assertRaises(TaskError) as raised:
            self.warm()
        self.assertIn("JAVA_HOME_8", str(raised.exception))

    def test_each_missing_value_has_a_name(self):
        for variable, name in (("SITE_MIGRATION_STATE", "MISSING_ENV"), ("KAST_SKILL_FILE", "MISSING_ENV"),
                               ("PI_AUTH_FILE", "MISSING_ENV"), ("JAVA_HOME_17", "MISSING_ENV")):
            with self.subTest(variable=variable), mock.patch.dict(os.environ):
                del os.environ[variable]
                self.assertEqual(name, self.refused("run", "--set", "development"))
        (self.bin / "pi").unlink()
        self.assertEqual("MISSING_TOOL", self.refused("run", "--set", "development"))
        self.assertEqual("STATE_NAMES_KAST", self.refused("run", "--set", "development", "--state", str(self.top / "kast-state")))


class FreezeTest(unittest.TestCase):
    def test_no_file_of_the_study_differs_from_the_freeze(self):
        frozen = json.loads((pilot.HERE / "frozen.json").read_text())["files"]
        self.assertEqual({name: frozen.get(name) for name in pilot.FROZEN}, pilot.digests(pilot.FROZEN))


if __name__ == "__main__":
    unittest.main()
