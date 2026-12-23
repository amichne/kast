package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.core.CanonicalWorkspaceDirectory
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamConnection
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamFrame
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamSend
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DaemonManagementExchangeTest {
    private val target =
        DaemonManagementTarget(
            installationId = "sha256:${"a".repeat(64)}",
            stateEpoch = "00000000-0000-0000-0000-000000000001",
            serviceGeneration = "00000000-0000-0000-0000-000000000002",
            configurationIdentity = "b".repeat(64),
        )

    @Test
    fun `lost replies and failed sends remain unobserved and are not retried`() = runBlocking {
        val cases =
            listOf(
                CoordinatorUpstreamSend.REJECTED to CoordinatorUpstreamFrame.Closed,
                CoordinatorUpstreamSend.SENT to CoordinatorUpstreamFrame.Closed,
                CoordinatorUpstreamSend.SENT to CoordinatorUpstreamFrame.Rejected,
            )
        cases.forEach { (sent, reply) ->
            var sends = 0
            var receives = 0
            var closes = 0
            val connection =
                object : CoordinatorUpstreamConnection {
                    override suspend fun send(message: String): CoordinatorUpstreamSend {
                        sends++
                        assertEquals(
                            DaemonManagementRequest.Sessions(target),
                            DaemonManagementProtocol.json.decodeFromString<DaemonManagementRequest>(message),
                        )
                        return sent
                    }

                    override suspend fun receive(): CoordinatorUpstreamFrame {
                        receives++
                        return reply
                    }

                    override suspend fun close() {
                        closes++
                    }
                }
            assertEquals(
                Refinement.Rejected(DaemonManagementRejection.Protocol(DaemonManagementFailure.OUTCOME_UNOBSERVED)),
                exchangeDaemonManagement(connection, DaemonManagementRequest.Sessions(target)),
            )
            assertEquals(1, sends)
            assertEquals(if (sent == CoordinatorUpstreamSend.SENT) 1 else 0, receives)
            assertEquals(0, closes, "the connection owner retains closing responsibility")
        }
    }

    @Test
    fun `admitted registration cannot follow a later path alias`(@TempDir directory: Path) {
        val path = Files.createDirectory(directory.resolve("workspace")).toRealPath()
        val admitted = checkNotNull(CanonicalWorkspaceDirectory.admit(path))
        val elsewhere = Files.createDirectory(directory.resolve("elsewhere")).toRealPath()
        Files.delete(path)
        Files.createSymbolicLink(path, elsewhere)
        val registry = directory.toRealPath().resolve("registry/workspaces.json")
        assertEquals(
            Refinement.Rejected(EnrollmentFailure.PATH_REJECTED),
            WorkspaceEnrollmentStore(registry).enroll(admitted),
        )
        assertFalse(Files.exists(registry))
    }
}
