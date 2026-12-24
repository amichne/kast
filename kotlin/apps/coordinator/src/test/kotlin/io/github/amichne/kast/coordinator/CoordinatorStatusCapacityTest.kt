package io.github.amichne.kast.coordinator

import io.github.amichne.kast.kernel.Refinement
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoordinatorStatusCapacityTest {
    @Test
    fun `one extra worker exceeds admitted status capacity`() {
        val document =
            status(
                installation = "sha256:" + "0".repeat(64),
                epoch = UUID(0, 1).toString(),
                generation = UUID(0, 2).toString(),
                configuration = "0".repeat(64),
                count = 1,
            )
        assertTrue(CoordinatorStatusSnapshot.admit(document) is Refinement.Rejected)
    }

    private fun status(
        installation: String,
        epoch: String,
        generation: String,
        configuration: String,
        count: Int,
    ): JsonObject =
        Json.encodeToJsonElement(
                StatusFixture(
                    status = "READY",
                    installationId = installation,
                    stateEpoch = epoch,
                    serviceGeneration = generation,
                    configurationIdentity = configuration,
                    reservedMiB = count.toLong(),
                    starting = 0,
                    workers =
                        List(count) {
                            CoordinatorWorkerDocument(
                                workspaceId = "1".repeat(64),
                                reservationId = UUID(0, 1).toString(),
                                phase = "READY",
                                reservedMiB = 1,
                            )
                        },
                )
            )
            .jsonObject

    @kotlinx.serialization.Serializable
    private data class StatusFixture(
        val status: String,
        val installationId: String,
        val stateEpoch: String,
        val serviceGeneration: String,
        val configurationIdentity: String,
        val reservedMiB: Long,
        val starting: Int,
        val workers: List<CoordinatorWorkerDocument>,
    )
}
