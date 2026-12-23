package io.github.amichne.kast.cli

import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KastServiceMainTest {
    @Test
    fun `only the installation lifecycle actions are admitted`() {
        assertEquals(ServiceControlSelection.RETIRE_SEMANTIC, selectServiceControl(listOf("retire-semantic")))
        assertEquals(ServiceControlSelection.DISABLE, selectServiceControl(listOf("disable")))
        for (arguments in
            listOf(
                emptyList(),
                listOf("status"),
                listOf("bootstrap"),
                listOf("enable"),
                listOf("stop"),
                listOf("repair", "--destructive"),
                listOf("register", "/workspace"),
                listOf("host-admission"),
                listOf("disable", "--force"),
                listOf("app-server", "enable"),
            )) {
            assertEquals(ServiceControlSelection.REJECTED, selectServiceControl(arguments))
        }
    }

    @Test
    fun `private rejection shapes retain finite causes and required discriminator`() {
        val cases =
            listOf(
                ServiceControlFailureDocument.Arguments to "arguments",
                ServiceControlFailureDocument.SemanticCoordinator(
                    io.github.amichne.kast.coordinator.SemanticCoordinatorRetirement.EXIT_UNOBSERVED
                ) to "semantic_coordinator",
                ServiceControlFailureDocument.Headless(
                    io.github.amichne.kast.cli.installation.ManagedHeadlessShutdownFailure.HOST_NOT_SETTLED
                ) to "MANAGED_HEADLESS_SHUTDOWN_REJECTED",
            )
        for ((document, discriminator) in cases) {
            val encoded = serviceControlJson.encodeToJsonElement<ServiceControlFailureDocument>(document).jsonObject
            assertEquals(discriminator, encoded.getValue("type").jsonPrimitive.content)
            assertRejectionDetails(document, encoded)
        }
    }

    private fun assertRejectionDetails(
        document: ServiceControlFailureDocument,
        encoded: kotlinx.serialization.json.JsonObject,
    ) {
        when (document) {
            is ServiceControlFailureDocument.Headless -> {
                assertEquals(setOf("type", "failure"), encoded.keys)
                assertEquals("HOST_NOT_SETTLED", encoded.getValue("failure").jsonPrimitive.content)
            }
            is ServiceControlFailureDocument.SemanticCoordinator -> {
                assertEquals(setOf("type", "failure"), encoded.keys)
                assertEquals("EXIT_UNOBSERVED", encoded.getValue("failure").jsonPrimitive.content)
            }
            ServiceControlFailureDocument.Arguments -> assertEquals(setOf("type"), encoded.keys)
        }
    }
}
