package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.distribution.contract.ContainerFailure
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ManagedWorkspaceRejectionTest {
    /** The independent expected wire shape: every field is explicit, including nulls. */
    @Serializable
    private data class ExpectedRejection(
        val failure: String,
        val recovery: String?,
        val conflict: String?,
        val status: String,
        val boundary: String,
    )

    @Serializable
    private data class ExpectedGradleHome(
        val failure: String,
        val recovery: String,
        val conflict: Conflict,
        val status: String,
        val boundary: String,
    ) {
        @Serializable
        data class Conflict(
            val type: String,
            val recorded: String,
            val requested: String,
            val source: String,
            val location: String,
            val workspace: String,
            val key: String,
        )
    }

    private val json = Json { encodeDefaults = true }

    private fun encoded(reason: ContainerFailure): JsonElement =
        Json.parseToJsonElement(
            managedWorkspaceRejected(DaemonOperationFailure.ManagedWorkspace(reason)).document.value
        )

    private fun expected(failure: String, recovery: String?): JsonElement =
        json.encodeToJsonElement(
            ExpectedRejection.serializer(),
            ExpectedRejection(failure, recovery, null, "REJECTED", "MANAGED_WORKSPACE"),
        )

    @Test
    fun `a missing Gradle home names the directory to create`() {
        assertEquals(
            expected(
                "INVALID_GRADLE_HOME",
                "Create the directory GRADLE_USER_HOME names, or unset GRADLE_USER_HOME.",
            ),
            encoded(ContainerFailure.INVALID_GRADLE_HOME),
        )
    }

    @Test
    fun `an unavailable runtime names the repair and other failures name no recovery`() {
        assertEquals(
            expected("RUNTIME_UNAVAILABLE", "kast upgrade --repair"),
            encoded(ContainerFailure.RUNTIME_UNAVAILABLE),
        )
        assertEquals(expected("FILESYSTEM_UNAVAILABLE", null), encoded(ContainerFailure.FILESYSTEM_UNAVAILABLE))
    }

    @Test
    fun `another Gradle home names the recorded one and never suggests a restart`() {
        val rejected =
            managedWorkspaceRejected(
                DaemonOperationFailure.ManagedWorkspace(
                    WorkspaceConfigurationConflict.GradleHome(
                        "/kast/gradle",
                        "/home/me/.gradle",
                        ConfigurationSource.PROCESS_ENVIRONMENT,
                        "PROCESS_ENVIRONMENT",
                        "/work/app",
                    )
                )
            )

        assertEquals(
            ExpectedGradleHome(
                "CONFIGURATION_CONFLICT",
                "Remove the explicit GRADLE_USER_HOME setting at PROCESS_ENVIRONMENT or set it to /kast/gradle to " +
                    "reuse this workspace.",
                ExpectedGradleHome.Conflict(
                    "GRADLE_HOME",
                    "/kast/gradle",
                    "/home/me/.gradle",
                    "PROCESS_ENVIRONMENT",
                    "PROCESS_ENVIRONMENT",
                    "/work/app",
                    "GRADLE_USER_HOME",
                ),
                "REJECTED",
                "MANAGED_WORKSPACE",
            ),
            Json.decodeFromString<ExpectedGradleHome>(rejected.document.value),
        )
    }
}
