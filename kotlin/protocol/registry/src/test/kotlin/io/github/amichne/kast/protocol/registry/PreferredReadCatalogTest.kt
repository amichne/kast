package io.github.amichne.kast.protocol.registry

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PreferredReadCatalogTest {
    @Test
    fun `every agent tool has one distinct name`() {
        val names = CanonicalAgentToolDefinitions.all.map { it.name }
        assertEquals(5, names.size)
        assertEquals(names.size, names.toSet().size)
    }
}
