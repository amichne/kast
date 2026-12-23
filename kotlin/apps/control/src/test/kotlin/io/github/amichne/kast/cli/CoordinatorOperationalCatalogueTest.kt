package io.github.amichne.kast.cli

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationMutability
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationScope
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationUnit
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CoordinatorOperationalCatalogueTest {
    @Test
    fun `inspection exposes coordinator tool connection and registry bounds`() {
        val expected =
            mapOf(
                "coordinator.tool.argument.maximum_bytes" to 2_147_479_550L,
                "coordinator.tool.result.maximum_bytes" to 2_147_479_550L,
                "coordinator.runtime.connections.maximum" to 32L,
                "coordinator.registry.maximum_workspaces" to 256L,
                "coordinator.registry.maximum_bytes" to 1_048_576L,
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
        assertEquals(ConfigurationUnit.BYTES, catalogue.getValue("coordinator.registry.maximum_bytes").unit)
        assertEquals(ConfigurationUnit.MILLISECONDS, catalogue.getValue("coordinator.service.startup").unit)
        assertEquals(ConfigurationUnit.COUNT, catalogue.getValue("coordinator.runtime.connections.maximum").unit)
        assertEquals(
            ConfigurationScope.INSTALLATION,
            catalogue.getValue("coordinator.registry.maximum_workspaces").scope,
        )
    }
}
