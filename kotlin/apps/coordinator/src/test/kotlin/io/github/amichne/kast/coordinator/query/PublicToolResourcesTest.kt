package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class PublicToolResourcesTest {
    @Test
    fun `admission loads one contract and reuses it`() {
        val opened = mutableListOf<String>()
        val resources = resources(opened)
        val change = PublicToolIdentity.REPLACE_BODY
        assertSame(resources[change].schema, resources[change].schema)
        assertSame(resources[change].parameters, resources[change].parameters)
        assertEquals(listOf("replace_body.parameters.json"), opened)
    }

    @Test
    fun `tool grammars stay distinct and discovery loads only its requested sections`() {
        val opened = mutableListOf<String>()
        val resources = resources(opened)
        val query = resources[PublicToolIdentity.QUERY_SYMBOLS]
        val change = resources[PublicToolIdentity.ADD_DECLARATION]
        assertNotEquals(query.schema.digest, change.schema.digest)
        assertSame(change.examples, change.examples)
        assertSame(query.generationParameters, query.generationParameters)
        assertEquals(
            listOf(
                "query_symbols.parameters.json",
                "add_declaration.parameters.json",
                "add_declaration.examples.json",
                "query_symbols.openai-parameters.json",
            ),
            opened,
        )
    }

    private fun resources(opened: MutableList<String>) = PublicToolResources { path ->
        opened.add(path)
        checkNotNull(javaClass.getResourceAsStream(path)).bufferedReader().use { it.readText() }
    }
}
