package io.github.amichne.kast.coordinator

import io.github.amichne.kast.distribution.managed.endpoint.CoordinatorSocketEvidence
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A client can read the record of a service and look for its socket while that service starts. */
class SemanticPublicationInspectionTest {
    @Test
    fun `a service that records itself and binds its socket during an inspection is starting`() =
        assertStarting(CoordinatorSocketEvidence.UNRECORDED)

    @Test
    fun `a socket whose mode the starting service has yet to restrict does not reject it`() =
        assertStarting(CoordinatorSocketEvidence.UNVERIFIED)

    private fun assertStarting(socket: CoordinatorSocketEvidence) = withCoordinatorPayload { root, _ ->
        val command = semanticLaunchFixture(root)
        val record =
            CoordinatorServiceStateDocument.Starting(
                schemaVersion = COORDINATOR_SERVICE_STATE_SCHEMA_VERSION,
                serviceIdentity = semanticServiceIdentity(root),
                serviceInstanceId = UUID.randomUUID().toString(),
                coordinatorVersion = COORDINATOR_VERSION,
            )
        val state =
            SemanticPublicationState.inspectOwned(
                installation = root,
                path = command.readiness,
                executable = command.executable,
                observeSocket = {
                    writeServiceState(command.readiness, record)
                    socket
                },
            )
        assertEquals(SemanticPublicationState.Starting(record.serviceInstanceId), state)
    }
}
