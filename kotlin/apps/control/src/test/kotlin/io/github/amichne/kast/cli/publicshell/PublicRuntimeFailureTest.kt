package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.CliFailureCause
import io.github.amichne.kast.cli.boundaryExit
import io.github.amichne.kast.cli.projection.CliBoundaryDocuments
import io.github.amichne.kast.coordinator.DaemonOperationClientFailure
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.PersistentCoordinatorServiceFailure
import io.github.amichne.kast.coordinator.SemanticCoordinatorStartupFailure
import io.github.amichne.kast.coordinator.ide.HostFailure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PublicRuntimeFailureTest {
    @Test
    fun `typed transport and protocol failures remain distinct from absent installation`() {
        assertEquals(
            5,
            classifyPublicRuntimeFailure(
                    DaemonOperationClientRejection.Transport(DaemonOperationClientFailure.UNAVAILABLE)
                )
                .code,
        )
        assertEquals(
            6,
            classifyPublicRuntimeFailure(
                    DaemonOperationClientRejection.Transport(DaemonOperationClientFailure.RESPONSE_REJECTED)
                )
                .code,
        )
        assertEquals(
            4,
            classifyPublicRuntimeFailure(
                    DaemonOperationClientRejection.Transport(DaemonOperationClientFailure.KAST_EXECUTABLE_UNAVAILABLE)
                )
                .code,
        )
        assertEquals(
            5,
            classifyPublicRuntimeFailure(
                    DaemonOperationClientRejection.Startup(SemanticCoordinatorStartupFailure.StartupTimedOut)
                )
                .code,
        )
    }

    @Test
    fun `a coordinator ownership blocker gives bounded recovery without publishing private records`() {
        val preview =
            "Kast could not verify coordinator ownership. Leave the socket in place. Run `kast status`, then " +
                "`kast reset` to preview what a reset would stop and delete if the conflict persists."
        val causes =
            listOf(
                Triple(SemanticCoordinatorStartupFailure.SocketUnrecorded, "SOCKET_UNRECORDED", preview),
                Triple(
                    SemanticCoordinatorStartupFailure.SubmissionRejected(
                        PersistentCoordinatorServiceFailure.STALE_SOCKET_MISMATCH
                    ),
                    "SUBMISSION_STALE_SOCKET_MISMATCH",
                    preview,
                ),
                Triple(
                    SemanticCoordinatorStartupFailure.SubmissionRejected(
                        PersistentCoordinatorServiceFailure.STALE_SOCKET_BUSY
                    ),
                    "SUBMISSION_STALE_SOCKET_BUSY",
                    "The coordinator socket is in use. Wait for the owner to finish, then check `kast status`.",
                ),
            )
        for ((cause, suffix, action) in causes) {
            val failure = DaemonOperationClientRejection.Startup(cause)
            val document = CliBoundaryDocuments.startupRejected(failure)
            assertEquals(5, classifyPublicRuntimeFailure(failure).code)
            assertEquals(
                mapOf(
                    "status" to "REJECTED",
                    "boundary" to "RUNTIME",
                    "failure" to "DAEMON_OPERATION_STARTUP_$suffix",
                    "next" to action,
                ),
                Json.parseToJsonElement(document.value).jsonObject.mapValues { it.value.jsonPrimitive.content },
            )
        }
    }

    @Test
    fun `transport deadline never invents a semantic elapsed grant`() {
        val failure = DaemonOperationClientRejection.Server(DaemonOperationFailure.Host(HostFailure.DEADLINE_EXCEEDED))
        assertEquals(5, classifyPublicRuntimeFailure(failure).code)
        val exit =
            boundaryExit(CliBoundaryExitStatus.RUNTIME, "deadline").copy(cause = CliFailureCause.Runtime(failure))
        assertEquals(4, exit.code)
    }
}
