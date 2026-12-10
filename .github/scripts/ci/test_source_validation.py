#!/usr/bin/env python3
"""Independent source obligations reject absent proofs and incidental assembly."""
import csv
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import Mock, patch

import source_validation as source
import verification_plan
from source_validation import COMMAND, inspect_graph
from validation_scope import ALL_CHECKS, PRODUCT_MODULES, Reason, Selection

ROOT = Path(__file__).resolve().parents[3]


def expected_obligations():
    owners = re.findall(r'^\s*"(:[a-z-]+(?::[a-z-]+)?)",?$', (ROOT / "settings.gradle.kts").read_text(), re.MULTILINE)
    return {f"{owner}:{task}" for owner in owners for task in ("check", "scopedCheck", "test")} | {
        ":sourceValidationGate", ":check", ":build-logic:check", ":verifyJsonContracts", ":verifyKastArchitecture", ":verifyVerificationGraph",
        ":verifyConfigurationIngress", ":naturalTaskTest", ":answerTruthTest", ":componentReleaseTest",
        ":managedInstallationTest", ":developerPublicationTest",
        ":verifyDocumentationGlossary", ":documentationToolingTest", ":verifyDocumentationMarkdown",
        ":verifyKotlinSemanticCoverage", ":verifyKotlinSemanticInputs", ":verifyKotlinSemanticInventory",
        ":cli:udsTest", ":app-server:verifyPublicQueryGeneration",
        ":relation:intellij:semanticCoverageFixtureTest", ":runtime:hosted:semanticCoverageFixtureTest",
        ":symbol:intellij:semanticCoverageFixtureTest", ":relation:intellij:dependencyFixtureTest",
        ":runtime:hosted:dependencyFixtureTest", ":relation:intellij:nativeFixtureShard1",
        ":relation:intellij:nativeFixtureShard2", ":relation:intellij:nativeFixtureShard3",
        ":runtime:hosted:nativeFixtureShard1", ":runtime:hosted:nativeFixtureShard2",
        ":symbol:intellij:nativeFixtureTest",
        ":productGateVersionTest", ":installerFixtureTest",
        ":installationRecoveryTest",
        ":installationSystemPythonTest", ":localInstallationTest", ":installerRemovalTest",
        ":testCheckoutInstaller", ":installerEntrypointTest",
    }


def graph_output(tasks):
    return "\n".join(f"{task} SKIPPED" for task in sorted(tasks))


def graph_process(output, outcome=source.gradle_graph.Outcome.SUCCEEDED, code=0):
    def run(_command, _root, destination, _budget):
        (destination / "task-graph.log").write_text(output)
        return source.gradle_graph.Result(outcome, code, 10)

    return run


class SourceValidationTest(unittest.TestCase):
    def setUp(self):
        enabled = patch.dict(os.environ, {"KAST_SEMANTIC_FIXTURES": "true"})
        enabled.start()
        self.addCleanup(enabled.stop)

    def test_semantic_fixtures_default_to_disabled_and_accept_explicit_opt_in(self):
        expected = (
            ":relation:intellij:semanticCoverageFixtureTest",
            ":runtime:hosted:semanticCoverageFixtureTest",
            ":symbol:intellij:semanticCoverageFixtureTest",
            ":verifyKotlinSemanticCoverage",
            ":verifyKotlinSemanticInventory",
            ":verifySelectedKotlinSemanticCoverage",
        )
        with patch.dict(os.environ, {}, clear=True):
            self.assertEqual(expected, source.skipped_semantic_tasks(ROOT))
        with patch.dict(os.environ, {"KAST_SEMANTIC_FIXTURES": "false"}):
            self.assertEqual(expected, source.skipped_semantic_tasks(ROOT))
        self.assertEqual((), source.skipped_semantic_tasks(ROOT))
        for value in ("", "False", "TRUE", "0", "typo"):
            with self.subTest(value=value), patch.dict(os.environ, {"KAST_SEMANTIC_FIXTURES": value}):
                with self.assertRaisesRegex(ValueError, "must be true or false"):
                    source.skipped_semantic_tasks(ROOT)

    def test_disabled_fixtures_keep_other_obligations_and_record_skips(self):
        with patch.dict(os.environ, {"KAST_SEMANTIC_FIXTURES": "false"}):
            skipped = source.skipped_semantic_tasks(ROOT)
            required = expected_obligations() - set(skipped)
            with (
                tempfile.TemporaryDirectory() as temporary,
                patch.dict(os.environ, {"JAVA_HOME": "/source-jdk"}),
                patch.object(source, "source_identity", return_value=("a" * 40, "b" * 40)),
                patch.object(source.gradle_graph, "run", side_effect=graph_process(graph_output(required))),
                patch.object(source.subprocess, "Popen") as executed,
                redirect_stdout(io.StringIO()),
            ):
                executed.return_value.stdout = io.StringIO("")
                executed.return_value.wait.return_value = 0
                destination = Path(temporary)
                evidence = source.run(ROOT, destination)
                report = json.loads((destination / "source-execution.json").read_text())
            self.assertEqual(source.Outcome.SOURCE_VALIDATED, evidence.outcome)
            self.assertEqual(list(skipped), report["skippedTasks"])
            self.assertEqual(3, report["schemaVersion"])
            self.assertIn(":verifyKotlinSemanticInputs", evidence.graph.tasks)
            self.assertIn(":relation:intellij:dependencyFixtureTest", evidence.graph.tasks)
            for task in skipped:
                with self.subTest(unexpected=task):
                    self.assertFalse(inspect_graph(graph_output(required | {task}), frozenset(required), skipped).accepted)
            for task in required:
                with self.subTest(missing=task):
                    self.assertFalse(inspect_graph(graph_output(required - {task}), frozenset(required)).accepted)

    def test_disabled_task_inventory_rejects_empty_duplicate_and_invalid_paths(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            inventory = root / "config/ci/semantic-fixture-tasks.txt"
            inventory.parent.mkdir(parents=True)
            for text in ("", ":owner:task\n:owner:task\n", "--exclude-task :owner:task\n"):
                with self.subTest(text=text), patch.dict(os.environ, {"KAST_SEMANTIC_FIXTURES": "false"}):
                    inventory.write_text(text)
                    with self.assertRaisesRegex(ValueError, "Invalid semantic fixture task inventory"):
                        source.skipped_semantic_tasks(root)

    def test_affected_entry_point_keeps_the_full_fallback_for_every_workflow_event(self):
        for event in ("pull_request", "push", "merge_group", "workflow_dispatch"):
            with (
                self.subTest(event=event),
                patch.object(sys, "argv", ["source_validation.py", "--affected", "--event", event,
                                           "--base", "b" * 40]),
                patch.dict(os.environ, {"CI_VERIFICATION_PLAN": ""}),
                patch.object(source, "source_identity", return_value=("a" * 40, "c" * 40)),
                patch.object(source, "select", return_value=Selection(ALL_CHECKS, Reason.FULL_EVENT)) as select,
                patch.object(source, "run", return_value=Mock(outcome=source.Outcome.SOURCE_VALIDATED,
                                                              exitCode=0)) as run,
                redirect_stdout(io.StringIO()),
                self.assertRaises(SystemExit) as result,
            ):
                source.main()
            self.assertEqual(0, result.exception.code)
            select.assert_called_once_with(event, "b" * 40, "a" * 40, affected=True)
            run.assert_called_once_with(ROOT, ROOT / "build/reports/ci/source", None,
                                        graph_budget=source.gradle_graph.Budget(600))

    def test_selected_command_keeps_complete_owner_population_and_manifest_fields(self):
        plan = verification_plan.plan(
            ROOT, frozenset(":" + path.replace("/", ":") for path in PRODUCT_MODULES),
            ("query/contract/src/main/kotlin/QueryRows.kt",),
            "a" * 40, "b" * 40, "c" * 40, "d" * 40, "pull_request",
        )
        self.assertIsInstance(plan, verification_plan.Plan)
        with tempfile.TemporaryDirectory() as temporary:
            destination = Path(temporary)
            command = source.selected_command(ROOT, destination, plan)
            with (destination / "selected-cases.tsv").open() as selected:
                actual = list(csv.DictReader(selected, delimiter="\t"))
        with (ROOT / verification_plan.MANIFEST).open() as manifest:
            expected = [row for row in csv.DictReader(manifest, delimiter="\t")
                        if row["verification_owner"] == ":runtime:hosted"]
        self.assertTrue(expected)
        self.assertEqual(expected, actual)
        self.assertIn("-PkastSemanticOwners=:runtime:hosted", command)
        self.assertIn(":verifySelectedKotlinSemanticCoverage", command)
        self.assertNotIn("sourceValidationGate", command)
        self.assertIn("--no-daemon", command)
        self.assertIn("-Dorg.gradle.isolated-projects.diagnostics=true", command)
        required = source.obligations(plan)
        self.assertIn(":cli:udsTest", required)
        self.assertNotIn(":symbol:intellij:semanticCoverageFixtureTest", required)
        self.assertNotIn(":relation:intellij:semanticCoverageFixtureTest", required)
        # An affected owner keeps its whole native fixture suite; an unaffected owner does not run it.
        self.assertIn(":runtime:hosted:nativeFixtureShard1", required)
        self.assertIn(":runtime:hosted:nativeFixtureShard2", required)
        self.assertNotIn(":relation:intellij:nativeFixtureShard1", required)
        self.assertNotIn(":symbol:intellij:nativeFixtureTest", required)

    def test_direct_file_consumers_keep_full_owner_obligations_and_cases(self):
        matrix = (
            ("cli/src/main/resources/query-delivery.schema.json",
             {":app-server:check", ":app-server:test", ":app-server:verifyPublicQueryGeneration"}, set()),
            ("cli/src/test/resources/hosted-read-failure-encodings.json",
             {":workspace:intellij-read:check", ":workspace:intellij-read:test"},
             {":symbol:intellij", ":relation:intellij", ":runtime:hosted"}),
        )
        with (ROOT / verification_plan.MANIFEST).open() as manifest:
            full_population = list(csv.DictReader(manifest, delimiter="\t"))
        for path, required, semantic_owners in matrix:
            with self.subTest(path=path):
                plan = verification_plan.plan(
                    ROOT, frozenset(":" + path.replace("/", ":") for path in PRODUCT_MODULES),
                    (path,), "a" * 40, "b" * 40, "c" * 40, "d" * 40, "pull_request",
                )
                self.assertIsInstance(plan, verification_plan.Plan)
                self.assertLessEqual(required, source.obligations(plan))
                with tempfile.TemporaryDirectory() as temporary:
                    destination = Path(temporary)
                    source.selected_command(ROOT, destination, plan)
                    selected_path = destination / "selected-cases.tsv"
                    if semantic_owners:
                        with selected_path.open() as selected:
                            actual = list(csv.DictReader(selected, delimiter="\t"))
                    else:
                        self.assertFalse(selected_path.exists())
                        actual = []
                expected = [row for row in full_population
                            if row["verification_owner"] in semantic_owners]
                self.assertEqual(expected, actual)

    def test_process_failure_and_source_change_never_emit_success(self):
        identity = ("a" * 40, "b" * 40)
        for status, after, expected in (
            (0, identity, source.Outcome.SOURCE_VALIDATED),
            (1, identity, source.Outcome.PROCESS_FAILED),
            (0, ("c" * 40, "d" * 40), source.Outcome.SOURCE_CHANGED),
            (0, subprocess.CalledProcessError(1, "admit-source"), source.Outcome.SOURCE_CHANGED),
        ):
            with self.subTest(expected=expected), tempfile.TemporaryDirectory() as temporary:
                destination = Path(temporary)
                process = Mock(stdout=io.StringIO("Dependency fixture compiler invocation: :owner:fixture\n"))
                process.wait.return_value = status
                with (
                    patch.dict(os.environ, {"JAVA_HOME": "/source-jdk"}),
                    patch.object(source, "source_identity", side_effect=[identity, after]) as admitted,
                    patch.object(source.gradle_graph, "run", side_effect=graph_process(graph_output(expected_obligations()))),
                    patch.object(source.subprocess, "Popen", return_value=process) as executed,
                    redirect_stdout(io.StringIO()),
                ):
                    evidence = source.run(ROOT, destination)
                self.assertEqual(expected, evidence.outcome)
                self.assertEqual(1, evidence.compilerInvocations)
                self.assertEqual(expected is source.Outcome.SOURCE_VALIDATED, evidence.exitCode == 0)
                self.assertEqual(2, admitted.call_count)
                executed.assert_called_once_with(COMMAND, cwd=ROOT, text=True,
                                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
                process.wait.assert_called_once_with()
                self.assertEqual(expected.value, json.loads((destination / "source-execution.json").read_text())["outcome"])

    def test_graph_progress_reaches_its_artifact_before_the_child_exits(self):
        with tempfile.TemporaryDirectory() as temporary:
            destination = Path(temporary)
            graph_log = destination / "task-graph.log"
            child = (
                "from pathlib import Path; import sys; "
                "print('graph progress', flush=True); "
                f"assert Path({str(graph_log)!r}).read_text() == 'graph progress\\n'; "
                "sys.exit(7)"
            )
            with (
                patch.dict(os.environ, {"JAVA_HOME": "/source-jdk"}),
                patch.object(source, "source_identity", return_value=("a" * 40, "b" * 40)),
                patch.object(source, "COMMAND", (sys.executable, "-c", child)),
                redirect_stdout(io.StringIO()) as console,
            ):
                evidence = source.run(ROOT, destination)
            self.assertEqual(7, evidence.exitCode)
            self.assertEqual(source.Outcome.GRAPH_REJECTED, evidence.outcome)
            self.assertEqual("graph progress\n", graph_log.read_text())
            self.assertIn("graph progress\n", console.getvalue())
            self.assertFalse((destination / "gradle.log").exists())

    def test_rejected_graph_never_starts_source_execution(self):
        with (
            patch.dict(os.environ, {"JAVA_HOME": "/source-jdk"}),
            tempfile.TemporaryDirectory() as temporary,
            patch.object(source, "source_identity", return_value=("a" * 40, "b" * 40)),
            patch.object(source.gradle_graph, "run", side_effect=graph_process("BUILD SUCCESSFUL")),
            patch.object(source.subprocess, "Popen") as executed,
        ):
            evidence = source.run(ROOT, Path(temporary))
        executed.assert_not_called()
        self.assertEqual(source.Outcome.GRAPH_REJECTED, evidence.outcome)
        self.assertNotEqual(0, evidence.exitCode)

    def test_interrupted_complete_graph_never_starts_source_execution(self):
        for status, code, expected in (
            (source.gradle_graph.Outcome.TIMED_OUT, 124, "GRAPH_TIMED_OUT"),
            (source.gradle_graph.Outcome.CANCELLED, 143, "GRAPH_CANCELLED"),
            (source.gradle_graph.Outcome.START_FAILED, 1, "PROCESS_FAILED"),
        ):
            with (
                self.subTest(status=status), tempfile.TemporaryDirectory() as temporary,
                patch.dict(os.environ, {"JAVA_HOME": "/source-jdk"}),
                patch.object(source, "source_identity", return_value=("a" * 40, "b" * 40)),
                patch.object(source.gradle_graph, "run", side_effect=graph_process(graph_output(expected_obligations()), status, code)),
                patch.object(source.subprocess, "Popen") as executed,
            ):
                destination = Path(temporary)
                evidence = source.run(ROOT, destination)
                report = json.loads((destination / "source-execution.json").read_text())
                self.assertFalse((destination / "gradle.log").exists())
            executed.assert_not_called()
            self.assertTrue(evidence.graph.accepted)
            self.assertEqual(expected, report["outcome"])
            self.assertEqual(code, report["exitCode"])
            self.assertEqual("a" * 40, report["sourceRevision"])
            self.assertEqual("b" * 40, report["sourceTree"])

    def test_graph_deadline_admission_precedes_source_and_preserves_override(self):
        for value in ("0", "-1", "3601", "nan", "1.5", "60"):
            with (
                self.subTest(value=value),
                patch.object(sys, "argv", ["source_validation.py", "--graph-timeout-seconds", value]),
                patch.object(source, "run", return_value=Mock(outcome=source.Outcome.GRAPH_TIMED_OUT, exitCode=124)) as run,
                self.assertRaises(SystemExit) as result,
                redirect_stdout(io.StringIO()),
            ):
                source.main()
            if value == "60":
                run.assert_called_once_with(ROOT, ROOT / "build/reports/ci/source", None,
                                            graph_budget=source.gradle_graph.Budget(60))
                self.assertEqual(124, result.exception.code)
            else:
                run.assert_not_called()
                self.assertNotEqual(0, result.exception.code)

    def test_rejected_graph_replaces_earlier_evidence(self):
        with (
            tempfile.TemporaryDirectory() as temporary,
            patch.dict(os.environ, {"JAVA_HOME": "/source-jdk"}),
            patch.object(source, "source_identity", return_value=("a" * 40, "b" * 40)),
            patch.object(source.gradle_graph, "run", side_effect=graph_process("BUILD SUCCESSFUL")),
            patch.object(source.subprocess, "Popen") as executed,
        ):
            destination = Path(temporary)
            (destination / "gradle.log").write_text("previous successful execution")
            (destination / "task-graph-execution.json").write_text("previous graph result")
            (destination / "task-graph-process.txt").write_text("previous process observation")
            (destination / "unrelated.log").write_text("keep this file")
            evidence = source.run(ROOT, destination)
            self.assertFalse((destination / "gradle.log").exists())
            self.assertFalse((destination / "task-graph-execution.json").exists())
            self.assertFalse((destination / "task-graph-process.txt").exists())
            self.assertEqual("keep this file", (destination / "unrelated.log").read_text())
            report = json.loads((destination / "source-execution.json").read_text())
        self.assertEqual("GRAPH_REJECTED", report["outcome"])
        self.assertEqual(sorted(expected_obligations()), report["graph"]["missing"])
        executed.assert_not_called()
        self.assertEqual(source.Outcome.GRAPH_REJECTED, evidence.outcome)
        self.assertNotEqual(0, evidence.exitCode)

    def native_run(self, graph, **selection):
        with (
            tempfile.TemporaryDirectory() as temporary,
            patch.dict(os.environ, {"JAVA_HOME": "/source-jdk"}),
            patch.object(source, "source_identity", return_value=("a" * 40, "b" * 40)),
            patch.object(source.gradle_graph, "run", side_effect=graph_process(graph)) as planned,
            patch.object(source.subprocess, "Popen") as executed,
            redirect_stdout(io.StringIO()),
        ):
            executed.return_value.stdout = io.StringIO("")
            executed.return_value.wait.return_value = 0
            destination = Path(temporary)
            evidence = source.run(ROOT, destination, **selection)
            report = json.loads((destination / "source-execution.json").read_text())
        return evidence, report, planned, executed

    def test_deferred_native_fixtures_leave_the_source_graph_and_are_recorded(self):
        deferred = source.NATIVE_FIXTURE_TASKS
        remaining = expected_obligations() - set(deferred)
        evidence, report, planned, executed = self.native_run(graph_output(remaining), deferred=deferred)
        self.assertEqual(source.Outcome.SOURCE_VALIDATED, evidence.outcome)
        self.assertEqual(list(deferred), report["deferredTasks"])
        command = executed.call_args.args[0]
        self.assertIn("sourceValidationGate", command)
        for task in deferred:
            with self.subTest(task=task):
                self.assertIn(task, command)
                self.assertEqual("-x", command[command.index(task) - 1])
        self.assertEqual(command, planned.call_args.args[0][:-1])

    def test_a_native_fixture_target_runs_only_that_suite(self):
        target = ":relation:intellij:nativeFixtureShard2"
        evidence, report, _planned, executed = self.native_run(graph_output({target}), target=target)
        self.assertEqual(source.Outcome.SOURCE_VALIDATED, evidence.outcome)
        command = executed.call_args.args[0]
        self.assertIn(target, command)
        self.assertNotIn("sourceValidationGate", command)
        self.assertEqual(source.COMMAND[:6], command[:6])
        self.assertEqual(source.COMMAND[7:], command[7:])
        self.assertEqual([], report["deferredTasks"])

    def test_an_unselected_native_fixture_target_starts_no_gradle(self):
        target = ":symbol:intellij:nativeFixtureTest"
        # An affected plan without the symbol owner omits its suite from the obligations.
        with patch.object(source, "SOURCE_REQUIRED", source.SOURCE_REQUIRED - {target}):
            evidence, report, planned, executed = self.native_run("", target=target)
        self.assertEqual(source.Outcome.NOT_REQUIRED, evidence.outcome)
        self.assertEqual(0, evidence.exitCode)
        self.assertEqual("NOT_REQUIRED", report["outcome"])
        planned.assert_not_called()
        executed.assert_not_called()

    def test_native_fixture_selection_rejects_other_tasks(self):
        for selection in ({"target": ":cli:test"}, {"deferred": (":cli:test",)},
                          {"target": source.NATIVE_FIXTURE_TASKS[0], "deferred": source.NATIVE_FIXTURE_TASKS}):
            with self.subTest(selection=selection), self.assertRaises(ValueError):
                source.run(ROOT, Path("/nonexistent"), **selection)

    def test_every_native_fixture_task_is_a_source_obligation(self):
        self.assertLessEqual(set(source.NATIVE_FIXTURE_TASKS), set(source.SOURCE_REQUIRED))

    def test_source_obligations_include_every_owner_and_specialized_check(self):
        self.assertTrue(inspect_graph(graph_output(expected_obligations())).accepted)
        for omitted in expected_obligations():
            with self.subTest(omitted=omitted):
                graph = inspect_graph(graph_output(expected_obligations() - {omitted}))
                self.assertFalse(graph.accepted)
                self.assertIn(omitted, graph.missing)

    def test_staging_and_release_assembly_reject(self):
        for task in (
            ":stageKastControlProduct",
            ":installedProductTest", ":assembleRelease", ":assembleKastControlDist",
            ":runtime:hosted:hostedPlugin", ":app-server:verifyReleaseRuntimeAdmission", ":generateHostReleaseRecord",
        ):
            with self.subTest(task=task):
                graph = inspect_graph(graph_output(expected_obligations() | {task}))
                self.assertFalse(graph.accepted)
                self.assertEqual((task,), graph.forbidden)

    def test_empty_or_incidental_output_never_admits_a_source_gate(self):
        for output in ("", "BUILD SUCCESSFUL", "requested :sourceValidationGate SKIPPED"):
            self.assertFalse(inspect_graph(output).accepted)

    def test_run_numbers_cannot_change_source_version_arguments(self):
        for number in ("1", "999999"):
            with patch.dict(os.environ, {"GITHUB_RUN_NUMBER": number}):
                self.assertIn("-Pversion=0.0.0", COMMAND)
                self.assertIn("-PcontrolVersion=0.0.0", COMMAND)
                self.assertIn("-PhostedPluginVersion=0.0.0", COMMAND)
                self.assertNotIn("assembleRelease", COMMAND)
                self.assertNotIn("productBuildGate", COMMAND)
                self.assertIn("--info", COMMAND)
                self.assertNotIn("--profile", COMMAND)
                self.assertIn("--no-daemon", COMMAND)
                self.assertIn("-Dorg.gradle.isolated-projects.diagnostics=true", COMMAND)


if __name__ == "__main__":
    unittest.main()
