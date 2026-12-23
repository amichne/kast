package io.github.amichne.kast.cli

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationMutability
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationScope
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationUnit
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CoordinatorOperationalCatalogueTest {
    @Test
    fun `inspection exposes coordinator admission queues persistence and qualification bounds`() {
        val expected =
            mapOf(
                "coordinator.calls.per_connection" to 8L,
                "coordinator.calls.per_provider" to 4L,
                "coordinator.catalog.maximum_descriptors" to 64L,
                "coordinator.catalog.maximum_bytes" to 1_048_576L,
                "coordinator.tool.argument.maximum_bytes" to 2_147_479_550L,
                "coordinator.tool.result.maximum_bytes" to 2_147_479_550L,
                "coordinator.workspace.queue.default" to 32L,
                "coordinator.workspace.queue.maximum" to 4_096L,
                "coordinator.workspace.queue.wait" to 10_000L,
                "coordinator.workspace.interaction" to 1_260_000L,
                "coordinator.workspace.events.maximum" to 128L,
                "coordinator.tasks.maximum" to 4_096L,
                "coordinator.runtime.connections.maximum" to 32L,
                "coordinator.codex.schema.default_bytes" to 16_777_216L,
                "coordinator.codex.schema.installed_bytes" to 33_554_432L,
                "coordinator.codex.schema.maximum_files" to 2_048L,
                "coordinator.codex.command.maximum_output_bytes" to 1_048_576L,
                "coordinator.process.maximum_input_bytes" to 2_147_483_646L,
                "coordinator.process.maximum_output_bytes" to 2_147_483_646L,
                "coordinator.gradle.maximum_output_bytes" to 524_288L,
                "coordinator.readiness.exchange" to 3_000L,
                "coordinator.observer.diff.maximum_bytes" to 524_288L,
                "coordinator.observer.change.maximum_files" to 64L,
                "coordinator.host.argument.maximum_count" to 256L,
                "coordinator.host.argument.maximum_bytes" to 65_536L,
                "coordinator.registry.maximum_workspaces" to 256L,
                "coordinator.registry.maximum_bytes" to 1_048_576L,
                "coordinator.invocations.maximum" to 4_096L,
            )
        val limits = InstalledConfigurationSchema.document.operationalLimits
        assertEquals(limits.size, limits.map { it.key }.distinct().size)
        val catalogue = limits.associateBy { it.key }
        for ((key, value) in expected) {
            val declaration = catalogue[key]
            assertNotNull(declaration, "Missing operational limit: $key")
            declaration!!
            assertEquals(value, declaration.value, key)
            assertEquals(":coordinator", declaration.owner, key)
            assertEquals(ConfigurationMutability.FIXED, declaration.mutability, key)
            assertTrue(declaration.sources.isEmpty(), key)
        }
        assertEquals(ConfigurationUnit.BYTES, catalogue.getValue("coordinator.catalog.maximum_bytes").unit)
        assertEquals(ConfigurationUnit.MILLISECONDS, catalogue.getValue("coordinator.workspace.queue.wait").unit)
        assertEquals(ConfigurationUnit.COUNT, catalogue.getValue("coordinator.workspace.queue.maximum").unit)
        assertEquals(ConfigurationScope.WORKSPACE, catalogue.getValue("coordinator.workspace.queue.default").scope)
        assertEquals(
            ConfigurationScope.INSTALLATION,
            catalogue.getValue("coordinator.registry.maximum_workspaces").scope,
        )
    }
}
