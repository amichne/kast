package io.github.amichne.kast.runtime.hosted

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleImportFailureLocation
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejectionReason
import io.github.amichne.kast.protocol.contract.GradleJvmSource
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshResponse
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshRule
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshStage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HostedWorkspaceRefreshSchemaTest {
    private val schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(
                checkNotNull(javaClass.getResource("/ide-hosted/hosted-workspace-refresh.schema.json")).readText()
            )

    @Test
    fun `refresh responses retain every finite status and failure in the independently owned schema`() {
        val results =
            WorkspaceRefreshStage.entries.map { WorkspaceRefreshResult.Pending("fixture-request", it) } +
                WorkspaceRefreshFailure.entries.flatMap {
                    listOf(WorkspaceRefreshResult.Failed("fixture-request", it), WorkspaceRefreshResult.Rejected(it))
                } +
                listOf(
                    WorkspaceRefreshResult.Failed(
                        "expired",
                        WorkspaceRefreshFailure.DEADLINE_EXCEEDED,
                        io.github.amichne.kast.protocol.contract.WorkspacePreparationTiming(
                            io.github.amichne.kast.protocol.contract.IdeLifecycleStage.IMPORTING,
                            300,
                            300,
                            0,
                            io.github.amichne.kast.protocol.contract.WorkspacePreparationDeadlineOwner.REFRESH_WAITER,
                        ),
                    ),
                    WorkspaceRefreshResult.Complete("fixture-request"),
                    WorkspaceRefreshResult.Configured(WorkspaceRefreshRule.Off),
                )
        for (result in results) {
            val document =
                Json.encodeToString(
                    WorkspaceRefreshResponse("/fixture", "00000000-0000-0000-0000-000000000001", result)
                )
            assertTrue(schema.validate(document, InputFormat.JSON).isEmpty(), document)
        }
    }

    @Test
    fun `JVM evidence belongs only to the JVM rejection`() {
        val details =
            GradleJvmRejection(GradleJvmRejectionReason.DECLARED_HOME_INVALID, GradleJvmSource.GRADLE_PROPERTY)
        for (reason in WorkspaceRefreshFailure.entries) {
            val result = WorkspaceRefreshResult.Rejected(reason, details)
            val response = WorkspaceRefreshResponse("/fixture", "00000000-0000-0000-0000-000000000001", result)
            val errors = schema.validate(Json.encodeToString(response), InputFormat.JSON)
            assertTrue(errors.isEmpty() == (reason == WorkspaceRefreshFailure.GRADLE_JVM_UNAVAILABLE), reason.name)
        }
    }

    @Test
    fun `import evidence belongs only to the failed effect`() {
        for (cause in GradleImportFailureCause.entries) {
            val details =
                GradleImportRejection(cause, "/log/idea.log", GradleImportFailureLocation("build.gradle.kts", 3), "why")
            for (reason in WorkspaceRefreshFailure.entries) {
                val result = WorkspaceRefreshResult.Failed("fixture-request", reason, gradleImport = details)
                val response = WorkspaceRefreshResponse("/fixture", "00000000-0000-0000-0000-000000000001", result)
                val errors = schema.validate(Json.encodeToString(response), InputFormat.JSON)
                assertTrue(errors.isEmpty() == (reason == WorkspaceRefreshFailure.EFFECT_FAILED), "$cause $reason")
            }
        }
    }

    @Test
    fun `unknown discriminants fields causes and incompatible refresh variants are rejected`() {
        // Independent negative wire corpus; none of these documents may acquire lifecycle completion evidence.
        val corpus =
            checkNotNull(javaClass.getResource("/ide-hosted/workspace-refresh-invalid-responses.json")).readText()
        for (malformed in Json.parseToJsonElement(corpus).jsonArray) {
            assertTrue(schema.validate(malformed.toString(), InputFormat.JSON).isNotEmpty(), malformed.toString())
        }
    }
}
