package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejectionReason
import io.github.amichne.kast.protocol.contract.GradleJvmSource
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeLifecycleStage
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.WorkspaceInspectionReadinessReason
import io.github.amichne.kast.protocol.contract.WorkspacePreparationDeadlineOwner
import io.github.amichne.kast.protocol.contract.WorkspacePreparationTiming
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WorkspacePreparationDocumentTest {
    @Test
    fun `JVM selection failure reaches demand and the retained preparation without a semantic request`() = runTest {
        val root = canonicalRootFixture(Path.of("/workspace"))
        val detail =
            GradleJvmRejection(GradleJvmRejectionReason.DECLARED_JAVA_UNSUPPORTED, GradleJvmSource.GRADLE_PROPERTY)
        val reason = IdeLifecycleFailure.GRADLE_JVM_UNAVAILABLE
        val preparations = WorkspacePreparations(this, { IdeLifecycleResult.Blocked(reason, gradleJvm = detail) })
        val demand =
            PreparedWorkspaceDemand(
                preparations,
                { error("unexpected inspection") },
                { _, _ -> error("unexpected semantic request") },
            )
        val result = demand.query(root, HostOperation.Status) as WorkspaceDemandResult.Rejected
        val failure = result.failure as WorkspaceDemandFailure.Operation
        assertEquals(WorkspaceDemandCause.Lifecycle(reason, detail), failure.cause)
        val retained = (preparations.observe(failure.id) as Refinement.Refined).value
        assertEquals(WorkspacePreparationState.Blocked(reason, detail), retained.document().outcome)
        assertEquals(WorkspacePreparationActivityOutcome.Blocked(reason, detail), retained.activity().outcome)
        preparations.close()
    }

    @Test
    fun `import failure keeps its evidence in the reply and only its cause in the activity`() = runTest {
        val root = canonicalRootFixture(Path.of("/workspace"))
        val detail =
            GradleImportRejection(
                GradleImportFailureCause.BUILD_FAILED,
                "/state/log/idea.log",
                message = "no directory",
            )
        val reason = IdeLifecycleFailure.IMPORT_FAILED
        val preparations = WorkspacePreparations(this, { IdeLifecycleResult.Blocked(reason, gradleImport = detail) })
        val demand =
            PreparedWorkspaceDemand(
                preparations,
                { error("unexpected inspection") },
                { _, _ -> error("unexpected semantic request") },
            )
        val result = demand.query(root, HostOperation.Status) as WorkspaceDemandResult.Rejected
        val failure = result.failure as WorkspaceDemandFailure.Operation
        assertEquals(WorkspaceDemandCause.Lifecycle(reason, gradleImport = detail), failure.cause)
        val retained = (preparations.observe(failure.id) as Refinement.Refined).value
        assertEquals(WorkspacePreparationState.Blocked(reason, gradleImport = detail), retained.document().outcome)
        val activity = json.encodeToJsonElement(WorkspacePreparationActivity.serializer(), retained.activity())
        val outcome = activity.jsonObject.getValue("outcome").jsonObject
        assertEquals(setOf("type", "reason", "gradleImportCause"), outcome.keys)
        assertEquals("BUILD_FAILED", outcome.getValue("gradleImportCause").jsonPrimitive.content)
        preparations.close()
    }

    @Test
    fun `deadline activity retains stage elapsed limit and limiting owner in encoded output`() {
        val timing =
            io.github.amichne.kast.protocol.contract.WorkspacePreparationTiming(
                io.github.amichne.kast.protocol.contract.IdeLifecycleStage.IMPORTING,
                1000,
                1000,
                0,
                io.github.amichne.kast.protocol.contract.WorkspacePreparationDeadlineOwner.NATIVE_PREPARATION,
            )
        val activity =
            WorkspacePreparationActivity(
                requestId,
                WorkspacePreparationActivityOutcome.Blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED),
                preparation = timing,
            )
        val encoded = json.encodeToJsonElement(WorkspacePreparationActivity.serializer(), activity).jsonObject
        val preparation = encoded.getValue("preparation").jsonObject
        assertEquals(
            setOf("stage", "elapsedMillis", "limitMillis", "remainingMillis", "limitingOwner", "waitMode"),
            preparation.keys,
        )
        assertEquals("IMPORTING", preparation.getValue("stage").jsonPrimitive.content)
        assertEquals("1000", preparation.getValue("elapsedMillis").jsonPrimitive.content)
        assertEquals("1000", preparation.getValue("limitMillis").jsonPrimitive.content)
        assertEquals("0", preparation.getValue("remainingMillis").jsonPrimitive.content)
        assertEquals("NATIVE_PREPARATION", preparation.getValue("limitingOwner").jsonPrimitive.content)
    }

    @Test
    fun `a preparation that ran out of time tells the caller what it waited for`() {
        val blocked =
            WorkspacePreparationOutcome.Blocked(
                IdeLifecycleFailure.DEADLINE_EXCEEDED,
                preparation =
                    WorkspacePreparationTiming(
                        stage = IdeLifecycleStage.IMPORTING,
                        elapsedMillis = 1000,
                        limitMillis = 1000,
                        remainingMillis = 0,
                        limitingOwner = WorkspacePreparationDeadlineOwner.NATIVE_PREPARATION,
                        waitingFor = WorkspaceInspectionReadinessReason.INDEXING,
                    ),
            )
        assertEquals(
            WorkspaceDemandCause.Lifecycle(
                IdeLifecycleFailure.DEADLINE_EXCEEDED,
                waitingFor = WorkspaceInspectionReadinessReason.INDEXING,
            ),
            blocked.demandCause(),
        )
    }

    private val requestId = "00000000-0000-0000-0000-000000000001"
    private val json = Json { encodeDefaults = true }

    @Test
    fun `reuse evidence contains the retained Host and project identity`() {
        val event =
            WorkspacePreparationActivity(requestId, WorkspacePreparationActivityOutcome.Reused("host", "project"))
        val value = json.encodeToJsonElement(WorkspacePreparationActivity.serializer(), event).jsonObject
        val outcome = value.getValue("outcome").jsonObject
        assertEquals(setOf("type", "host", "project"), outcome.keys)
        assertEquals("reused", outcome.getValue("type").jsonPrimitive.content)
        assertEquals("host", outcome.getValue("host").jsonPrimitive.content)
        assertEquals("project", outcome.getValue("project").jsonPrimitive.content)
    }

    @Test
    fun `preparation document encodes each closed outcome with its discriminator`() {
        val cases =
            listOf(
                WorkspacePreparationState.Pending(IdeLifecycleStage.IMPORTING) to ("pending" to "stage"),
                WorkspacePreparationState.Completed(
                    IdeProjectTarget(
                        "00000000-0000-0000-0000-000000000002",
                        "00000000-0000-0000-0000-000000000003",
                        "/workspace",
                    )
                ) to ("completed" to "target"),
                WorkspacePreparationState.Rejected(WorkspacePreparationFailure.DEADLINE_EXCEEDED) to
                    ("rejected" to "failure"),
                WorkspacePreparationState.Blocked(IdeLifecycleFailure.TRUST_REQUIRED) to ("blocked" to "reason"),
            )
        for ((state, expected) in cases) {
            val document = WorkspacePreparationDocument(requestId, "/workspace", state)
            val encoded = json.encodeToJsonElement(WorkspacePreparationDocument.serializer(), document).jsonObject
            assertEquals(setOf("requestId", "root", "outcome"), encoded.keys)
            assertEquals(requestId, encoded.getValue("requestId").jsonPrimitive.content)
            assertEquals("/workspace", encoded.getValue("root").jsonPrimitive.content)
            val outcome = encoded.getValue("outcome").jsonObject
            assertEquals(setOf("type", expected.second), outcome.keys)
            assertEquals(expected.first, outcome.getValue("type").jsonPrimitive.content)
        }
    }

    @Test
    fun `activity encodes bounded failure evidence without source or workspace paths`() {
        val activity =
            WorkspacePreparationActivity(
                requestId,
                WorkspacePreparationActivityOutcome.Blocked(IdeLifecycleFailure.TRUST_REQUIRED),
            )
        val encoded = json.encodeToJsonElement(WorkspacePreparationActivity.serializer(), activity).jsonObject
        assertEquals(setOf("requestId", "outcome", "event"), encoded.keys)
        assertEquals("workspace-preparation", encoded.getValue("event").jsonPrimitive.content)
        val outcome = encoded.getValue("outcome").jsonObject
        assertEquals(setOf("type", "reason"), outcome.keys)
        assertEquals("blocked", outcome.getValue("type").jsonPrimitive.content)
        assertEquals("TRUST_REQUIRED", outcome.getValue("reason").jsonPrimitive.content)
        val incompatible =
            json
                .encodeToString(WorkspacePreparationActivity.serializer(), activity)
                .replace("TRUST_REQUIRED", "UNKNOWN")
        assertThrows(SerializationException::class.java) {
            val _ = json.decodeFromString<WorkspacePreparationActivity>(incompatible)
        }
    }

    @Test
    fun `availability recovery activity preserves original request identity in its typed outcome`() {
        for (outcome in
            listOf(
                WorkspacePreparationActivityOutcome.CheckingHost(requestId) to "checking_host",
                WorkspacePreparationActivityOutcome.RetryingHost(requestId) to "retrying_host",
            )) {
            val activity = WorkspacePreparationActivity("00000000-0000-0000-0000-000000000002", outcome.first)
            val encoded = json.encodeToJsonElement(WorkspacePreparationActivity.serializer(), activity).jsonObject
            assertEquals(setOf("requestId", "outcome", "event"), encoded.keys)
            assertEquals("workspace-preparation", encoded.getValue("event").jsonPrimitive.content)
            val evidence = encoded.getValue("outcome").jsonObject
            assertEquals(setOf("type", "previousRequestId"), evidence.keys)
            assertEquals(outcome.second, evidence.getValue("type").jsonPrimitive.content)
            assertEquals(requestId, evidence.getValue("previousRequestId").jsonPrimitive.content)
        }
    }
}
