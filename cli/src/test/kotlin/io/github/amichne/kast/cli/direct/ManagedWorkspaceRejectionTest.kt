package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.appserver.DaemonOperationFailure
import io.github.amichne.kast.distribution.contract.ContainerFailure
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

    private val json = Json { encodeDefaults = true }

    private fun encoded(reason: ContainerFailure): JsonElement =
        Json.parseToJsonElement(
            managedWorkspaceRejected(DaemonOperationFailure.ManagedWorkspace(reason)).document.value
        )

    private fun expected(failure: String, recovery: String?): JsonElement =
        json.encodeToJsonElement(
            ExpectedRejection.serializer(),
            ExpectedRejection(failure, recovery, null, "rejected", "managed_workspace"),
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
}
