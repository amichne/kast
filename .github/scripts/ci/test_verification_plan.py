#!/usr/bin/env python3
"""The frozen owner matrix supplies expected obligations independently of the selector."""

import csv
import json
import tempfile
import unittest
from dataclasses import asdict
from pathlib import Path

import verification_plan as selection
from validation_scope import PRODUCT_MODULES as MODULES

ROOT = Path(__file__).resolve().parents[3]


class VerificationPlanTest(unittest.TestCase):
    def plan(self, *paths, root=ROOT):
        return selection.plan(
            root, MODULES, paths, "a" * 40, "b" * 40, "c" * 40, "d" * 40, "pull_request"
        )

    def assert_semantic_population(self, plan: selection.Plan, owners: set[str]) -> None:
        with (ROOT / "config/kotlin-semantic-coverage/cases.tsv").open() as manifest:
            expected = [row for row in csv.DictReader(manifest, delimiter="\t")
                        if row["verification_owner"] in owners]
        self.assertTrue(expected)
        self.assertEqual(tuple(sorted(row["case_id"] for row in expected)), plan.caseIds)
        self.assertEqual(tuple(sorted(row["test_result_id"] for row in expected)), plan.testResultIds)
        self.assertEqual(
            tuple(sorted({row["test_result_id"].split("#")[0] for row in expected})), plan.classes
        )

    def test_leaf_contract_adapter_and_shared_resource_consumers(self):
        matrix = (
            (
                "kotlin/engine/query/service/src/main/kotlin/PipelineCheckpoint.kt",
                {":query:service", ":query:protocol", ":runtime:hosted", ":cli"},
            ),
            (
                "kotlin/engine/query/contract/src/main/kotlin/QueryRows.kt",
                {":query:contract", ":query:service", ":query:protocol", ":runtime:hosted", ":cli"},
            ),
            (
                "kotlin/adapters/intellij/relation/src/main/kotlin/NativeValueImplementationDispatch.kt",
                {":relation:intellij", ":runtime:hosted", ":query:protocol", ":cli"},
            ),
        )
        for path, expected in matrix:
            with self.subTest(path=path):
                plan = self.plan(path)
                self.assertIsInstance(plan, selection.Plan)
                self.assertEqual(expected, set(plan.consumers))
                for owner in expected:
                    self.assertIn(owner + ":check", plan.tasks)
                    self.assertIn(owner + ":scopedCheck", plan.tasks)
                self.assertIn(":verifySelectedKotlinSemanticCoverage", plan.tasks)
                self.assert_semantic_population(plan, expected & {":runtime:hosted", ":relation:intellij"})
                self.assertNotIn(":installedProductTest", plan.tasks)
                self.assertNotIn(":stageKastControlProduct", plan.tasks)

    def test_public_query_guard_cli_source_keeps_app_server_generation_consumer(self):
        plan = self.plan("kotlin/apps/control/src/main/resources/query-delivery.schema.json")
        self.assertIsInstance(plan, selection.Plan)
        self.assertEqual({":app-server", ":cli"}, set(plan.consumers))
        self.assertIn(":app-server:check", plan.tasks)
        self.assertIn(":app-server:scopedCheck", plan.tasks)
        self.assertEqual((), plan.caseIds)
        self.assertNotIn(":verifySelectedKotlinSemanticCoverage", plan.tasks)

    def test_query_delivery_guard_tools_keep_full_validation_fallback(self):
        for path in (
            "packaging/internal/query/query_delivery_contract.py",
            "packaging/internal/query/generate-public-query.py",
            "packaging/tests/test-public-query-generation.py",
            "agent-tools/onboarding.template.md",
            "agent-tools/references/query-schema.json",
        ):
            with self.subTest(path=path):
                self.assertEqual(selection.Failure.UNKNOWN_OWNER, self.plan(path))
        self.assertEqual(
            selection.Failure.GRAPH_INPUT_CHANGED,
            self.plan("build-logic/src/main/kotlin/kast.public-query-contract.gradle.kts"),
        )

    def test_hosted_failure_fixture_keeps_intellij_encoder_consumer(self):
        plan = self.plan("kotlin/apps/control/src/test/resources/hosted-read-failure-encodings.json")
        self.assertIsInstance(plan, selection.Plan)
        self.assertIn(":cli", plan.owners)
        self.assertIn(":workspace:intellij-read", plan.consumers)
        self.assertIn(":workspace:intellij-read:check", plan.tasks)
        self.assertIn(":workspace:intellij-read:scopedCheck", plan.tasks)
        self.assertNotIn(":app-server:check", plan.tasks)

    def test_cross_project_fixtures_select_their_readers_and_only_the_exact_file(self):
        fixtures = {
            "kotlin/apps/control/src/test/resources/hosted-endpoint-failure-encodings.json": ":runtime:hosted",
            "kotlin/apps/control/src/test/resources/stabilization/Fixture.kt": ":relation:intellij",
            "kotlin/host/intellij/src/nativeTest/resources/semantic-effects/DependencyEffects.kt": ":relation:intellij",
        }
        for path, reader in fixtures.items():
            with self.subTest(path=path):
                self.assertTrue((ROOT / path).is_file())
                changed = self.plan(path)
                neighbor = self.plan(path + ".backup")
                self.assertIsInstance(changed, selection.Plan)
                self.assertIsInstance(neighbor, selection.Plan)
                self.assertIn(reader, changed.owners)
                self.assertIn(reader + ":scopedCheck", changed.tasks)
                self.assertNotIn(reader, neighbor.consumers)

    def test_root_tasks_follow_their_direct_catalog_and_release_inputs(self):
        shell = "kotlin/apps/control/src/main/kotlin/io/github/amichne/kast/cli/publicshell"
        broker = "kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver"
        fixtures = {
            f"{shell}/PublicFrontendCatalog.kt": ":frontendTest",
            f"{shell}/PublicShellExit.kt": ":frontendTest",
            f"{broker}/PublicInvocationProtocol.kt": ":frontendTest",
            f"{broker}/BrokerOperationalLimits.kt": ":frontendTest",
            "kotlin/protocol/contract/src/main/resources/ide-hosted/hosted-endpoint.schema.json": ":componentReleaseTest",
        }
        for path, task in fixtures.items():
            with self.subTest(path=path):
                self.assertTrue((ROOT / path).is_file())
                changed = self.plan(path)
                neighbor = self.plan(path + ".backup")
                self.assertIn(task, changed.tasks)
                self.assertNotIn(task, neighbor.tasks)
                self.assertEqual(neighbor.consumers, changed.consumers)
                self.assertEqual(neighbor.caseIds, changed.caseIds)
        combined = self.plan(*fixtures)
        self.assertTrue(set(fixtures.values()).issubset(combined.tasks))

    def test_file_consumers_do_not_expand_neighboring_inputs(self):
        for path in (
            "kotlin/apps/control/src/main/resources/query-delivery.schema.json.backup",
            "kotlin/apps/control/src/main/resources/unrelated.json",
            "kotlin/apps/control/src/test/resources/hosted-read-failure-encodings.json.backup",
            "kotlin/apps/control/src/test/resources/unrelated.json",
        ):
            with self.subTest(path=path):
                plan = self.plan(path)
                self.assertIsInstance(plan, selection.Plan)
                self.assertNotIn(":app-server", plan.consumers)
                self.assertNotIn(":workspace:intellij-read", plan.consumers)

    def test_kotlin_inputs_keep_source_guards_without_unrelated_prose_tooling(self):
        plan = self.plan("kotlin/engine/query/contract/src/main/kotlin/QueryRows.kt")
        self.assertIsInstance(plan, selection.Plan)
        self.assertLessEqual(
            {":verifyKastArchitecture", ":verifyJsonContracts", ":verifyConfigurationIngress",
             ":verifyVerificationGraph"},
            set(plan.tasks),
        )
        self.assertTrue(
            {":verifyDocumentationGlossary", ":verifyDocumentationMarkdown", ":documentationToolingTest"}
            .isdisjoint(plan.tasks)
        )
        for path in ("docs/internal/tooling/markdown/parse.ts", "docs/glossary.json", "README.md"):
            self.assertEqual(selection.Failure.UNKNOWN_OWNER, self.plan(path))

    def test_shared_fixture_keeps_direct_and_exported_fixture_consumers(self):
        plan = self.plan("kotlin/engine/workspace/contract/src/testFixtures/kotlin/WorkspaceFixture.kt")
        self.assertIsInstance(plan, selection.Plan)
        self.assertLessEqual(
            {":workspace:contract", ":query:protocol", ":runtime:hosted", ":app-server", ":cli"},
            set(plan.consumers),
        )
        self.assertNotIn(":kernel", plan.consumers)

    def test_both_endpoints_and_deleted_owner_contribute_obligations(self):
        plan = self.plan(
            "kotlin/engine/query/service/src/main/kotlin/Old.kt", "kotlin/engine/source/service/src/main/kotlin/New.kt"
        )
        self.assertIsInstance(plan, selection.Plan)
        self.assertEqual((":query:service", ":source:service"), plan.owners)
        self.assertIn(":source:service:check", plan.tasks)
        self.assertIn(":query:protocol:check", plan.tasks)
        for path in (
            "unknown/source.kt",
            "kotlin/engine/query/service/src/../build.gradle.kts",
            "kotlin/engine/query/service/new-input.json",
            "kotlin/engine/query/service/src/unregistered/kotlin/Unknown.kt",
            "kotlin/engine/query/service/testData/unknown.json",
        ):
            self.assertEqual(selection.Failure.UNKNOWN_OWNER, self.plan(path))

    def test_wrong_source_basis_omitted_class_case_or_task_rejects_receipt(self):
        plan = self.plan("kotlin/engine/query/contract/src/main/kotlin/QueryRows.kt")
        self.assertIsInstance(plan, selection.Plan)
        document = json.loads(json.dumps(asdict(plan)))
        self.assertEqual(plan, selection.admit(document, plan))
        for key in (
            "sourceRevision",
            "sourceTree",
            "baseRevision",
            "comparisonBasis",
            "graphDigest",
            "manifestDigest",
        ):
            self.assertEqual(
                selection.Failure.IDENTITY_MISMATCH,
                selection.admit(document | {key: "e" * 40}, plan),
            )
        for key in ("classes", "caseIds", "testResultIds", "tasks", "consumers", "owners"):
            for changed in (document[key][1:], document[key] + document[key][:1], []):
                self.assertEqual(
                    selection.Failure.IDENTITY_MISMATCH,
                    selection.admit(document | {key: changed}, plan),
                )
        self.assertEqual(
            selection.Failure.IDENTITY_MISMATCH,
            selection.admit(document | {"schemaVersion": True}, plan),
        )

    def test_changed_graph_input_cannot_authorize_omissions(self):
        source = "kotlin/engine/kernel/src/main/kotlin/io/github/amichne/kast/kernel/Example.kt"
        self.assertIsInstance(self.plan(source), selection.Plan)
        for path in (
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradle.properties",
            "mise.toml",
            "gradle/libs.versions.toml",
            "gradle/projects.tsv",
            "kotlin/apps/control/build.gradle.kts",
            "build-logic/src/main/kotlin/support/architecture/policy/KastCleanSlateModules.kt",
            "build-logic/settings.gradle.kts",
            "buildSrc/build.gradle.kts",
            selection.GRAPH,
        ):
            with self.subTest(path=path):
                self.assertEqual(selection.Failure.GRAPH_INPUT_CHANGED, self.plan(source, path))

    def test_graph_input_rule_covers_every_authored_build_input(self):
        # The authored inputs of `generateVerificationGraph` and its included builds, read from this checkout.
        authored = [
            *ROOT.glob("*/**/build.gradle.kts"),
            *(ROOT / name for name in ("build.gradle.kts", "settings.gradle.kts", "gradle.properties",
                                       "mise.toml", "gradle/libs.versions.toml", "gradle/projects.tsv")),
            *(path for directory in ("build-logic", "buildSrc") for path in (ROOT / directory).rglob("*")),
        ]
        paths = sorted(
            path.relative_to(ROOT).as_posix() for path in authored
            if path.is_file() and not any(part in {"build", ".gradle", "node_modules"} for part in path.relative_to(ROOT).parts)
        )
        self.assertIn("build-logic/src/main/kotlin/support/architecture/policy/HostedWorkspaceRefreshAuthority.kt", paths)
        self.assertEqual([], [path for path in paths if not selection.graph_input(path)])

    def test_recorded_graph_holds_topology_without_input_digests(self):
        document = json.loads((ROOT / selection.GRAPH).read_text())
        self.assertEqual({"schemaVersion", "evidence", "consumers"}, set(document))
        self.assertEqual(2, document["schemaVersion"])
        self.assertIsInstance(selection.graph(ROOT, MODULES), selection.ConsumerGraph)
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / selection.GRAPH).parent.mkdir(parents=True)
            for legacy in (document | {"schemaVersion": 1}, document | {"inputs": []}):
                with self.subTest(keys=sorted(legacy)):
                    (root / selection.GRAPH).write_text(json.dumps(legacy))
                    self.assertEqual(selection.Failure.INVALID_GRAPH, selection.graph(root, MODULES))


class GeneratedGraphTest(unittest.TestCase):
    def setUp(self) -> None:
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        (self.root / selection.GRAPH).parent.mkdir(parents=True)
        (self.root / selection.GRAPH).write_bytes(b'{"recorded": 1}\n')
        self.report = self.root / "report.json"

    def test_a_differing_report_is_stale_and_names_the_regeneration_command(self):
        self.report.write_bytes(b'{"recorded": 2}\n')
        with self.assertRaises(SystemExit) as stopped:
            selection.main(["--check-generated", str(self.report)], self.root)
        self.assertEqual(
            "verification-plan: STALE_GRAPH; run `mise run generated --write verification-graph`, "
            "review the diff, and commit",
            stopped.exception.code,
        )
        self.assertEqual(b'{"recorded": 1}\n', (self.root / selection.GRAPH).read_bytes())

    def test_writing_records_the_report_byte_for_byte_and_then_checks_clean(self):
        self.report.write_bytes(b'{"recorded": 2}\n')
        selection.main(["--write-generated", str(self.report)], self.root)
        self.assertEqual(b'{"recorded": 2}\n', (self.root / selection.GRAPH).read_bytes())
        selection.main(["--check-generated", str(self.report)], self.root)

    def test_check_and_write_are_exclusive(self):
        with self.assertRaises(SystemExit):
            selection.main(["--check-generated", "a", "--write-generated", "b"], self.root)
        with self.assertRaises(SystemExit):
            selection.main([], self.root)
        self.assertEqual(b'{"recorded": 1}\n', (self.root / selection.GRAPH).read_bytes())


if __name__ == "__main__":
    unittest.main()
