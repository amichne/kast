package io.github.amichne.kast.appserver.query

import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class PublicToolResourcesTest {
    @Test
    fun `admission loads one contract and reuses it across catalogs for non-query tools`() {
        val opened = mutableListOf<String>()
        val resources = resources(opened)
        val change = PublicToolIdentity.REPLACE_BODY
        val schema = resources[change, PublicToolCatalog.COMMON].schema
        assertSame(schema, resources[change, PublicToolCatalog.COMPLETE].schema)
        assertSame(
            resources[change, PublicToolCatalog.COMMON].parameters,
            resources[change, PublicToolCatalog.COMPLETE].parameters,
        )
        assertEquals(listOf("replace_body.parameters.json"), opened)
    }

    @Test
    fun `query grammars stay distinct and discovery loads only its requested sections`() {
        val opened = mutableListOf<String>()
        val resources = resources(opened)
        val query = PublicToolIdentity.QUERY_SYMBOLS
        val common = resources[query, PublicToolCatalog.COMMON].schema
        assertEquals(listOf("query_symbols.common.parameters.json"), opened)
        assertNotEquals(common.digest, resources[query, PublicToolCatalog.COMPLETE].schema.digest)
        val change = PublicToolIdentity.ADD_DECLARATION
        val examples = resources[change, PublicToolCatalog.COMPLETE].examples
        assertSame(examples, resources[change, PublicToolCatalog.COMMON].examples)
        val generation = resources[query, PublicToolCatalog.COMMON].generationParameters
        assertSame(generation, resources[query, PublicToolCatalog.COMMON].generationParameters)
        assertEquals(
            listOf(
                "query_symbols.common.parameters.json",
                "query_symbols.parameters.json",
                "add_declaration.examples.json",
                "query_symbols.common.openai-parameters.json",
            ),
            opened,
        )
    }

    private fun resources(opened: MutableList<String>) = PublicToolResources { path ->
        opened.add(path)
        checkNotNull(javaClass.getResourceAsStream(path)).bufferedReader().use { it.readText() }
    }
}
