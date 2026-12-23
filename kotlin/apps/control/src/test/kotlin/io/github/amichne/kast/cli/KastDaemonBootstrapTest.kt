package io.github.amichne.kast.cli

import io.github.amichne.kast.coordinator.CoordinatorServerFailure
import io.github.amichne.kast.coordinator.CoordinatorServerRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class KastDaemonBootstrapTest {
    @Test
    fun `private ingress rejects commands and incomplete managed environment before coordinator admission`() {
        val managed = mapOf("BROKER_SERVICE_IDENTITY" to "identity", "BROKER_READINESS_FILE" to "/owned/readiness")
        assertEquals(
            CoordinatorServerRun.Rejected(CoordinatorServerFailure.ARGUMENTS_REJECTED),
            runDaemonBootstrap(listOf("serve"), managed) { error("Must not admit coordinator") },
        )
        for (environment in
            listOf(emptyMap(), managed - "BROKER_SERVICE_IDENTITY", managed - "BROKER_READINESS_FILE")) {
            assertEquals(
                CoordinatorServerRun.Rejected(CoordinatorServerFailure.READINESS_REJECTED),
                runDaemonBootstrap(emptyList(), environment) { error("Must not admit coordinator") },
            )
        }
        assertEquals(
            CoordinatorServerRun.Rejected(CoordinatorServerFailure.CONFIGURATION_REJECTED),
            runDaemonBootstrap(emptyList(), managed + ("KAST_SAVED_CONFIGURATION_FAILURE" to "REJECTED")) {
                error("Must not admit coordinator")
            },
        )
    }

    @Test
    fun `managed ingress delegates once and preserves coordinator rejection`() {
        val expected = CoordinatorServerRun.Rejected(CoordinatorServerFailure.READINESS_REJECTED)
        var calls = 0
        assertSame(
            expected,
            runDaemonBootstrap(
                emptyList(),
                mapOf("BROKER_SERVICE_IDENTITY" to "unproven", "BROKER_READINESS_FILE" to "/owned/readiness"),
            ) {
                calls++
                expected
            },
        )
        assertEquals(1, calls)
    }
}
