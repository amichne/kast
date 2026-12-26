package io.github.amichne.kast.cli.rpc

import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.contract.ChangeRejection
import io.github.amichne.kast.protocol.contract.ChangeRunDocument
import io.github.amichne.kast.protocol.contract.ChangeRunError
import io.github.amichne.kast.protocol.contract.ChangeRunExplanation
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToolResultsTest {
    @Test
    fun `packaged result schemas retain every canonical semantic contract`() {
        for (identity in PublicToolIdentity.entries) {
            val name = identity.toolName
            assertEquals(ToolResultSchemas.generate(identity), ToolResults.semanticSchemaFor(identity), name)
            val document = Json.parseToJsonElement(resourceText("/tool-result-schemas/$name.json")).jsonObject
            assertEquals(setOf("contractVersion", "name", "schema"), document.keys)
            assertEquals(name, document.getValue("name").jsonPrimitive.content)
            assertEquals(ToolResultSchemas.generate(identity), document.getValue("schema"), name)
        }
    }

    @Test
    fun `admitted reads share a single queued compilation of their own validator`() {
        val queued = mutableListOf<Runnable>()
        val compiled = mutableListOf<PublicToolIdentity>()
        val validators =
            SemanticResultValidators(executor = { queued.add(it) }) { identity ->
                compiled.add(identity)
                SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(ToolResultSchemas.schemaFor(identity).toString())
            }
        val query = PublicToolIdentity.QUERY_SYMBOLS
        validators.prepare(query)
        validators.prepare(query)
        assertTrue(compiled.isEmpty())
        queued.single().run()
        assertSame(validators[query], validators[query])
        assertEquals(listOf(query), compiled)
    }

    @Test
    fun `result validation preserves a failed compilation instead of accepting an unchecked reply`() {
        val failure = IllegalStateException("Incompatible fixture schema")
        val validators = SemanticResultValidators(executor = { it.run() }) { throw failure }
        validators.prepare(PublicToolIdentity.QUERY_SYMBOLS)
        assertSame(
            failure,
            assertThrows(IllegalStateException::class.java) {
                val _ = validators[PublicToolIdentity.QUERY_SYMBOLS]
            },
        )
    }

    @Test
    fun `result lookup loads only its own schema and retains it for repeated requests`() {
        val available =
            mutableMapOf(
                "/tool-result-schemas.json" to resourceText("/tool-result-schemas.json"),
                "/tool-result-schemas/replace_body.json" to resourceText("/tool-result-schemas/replace_body.json"),
            )
        val resources = ToolResultSchemas.Resources { path -> checkNotNull(available.remove(path)) { path } }
        assertThrows(IllegalStateException::class.java) {
            val _ = resources.schemaFor("unbound_tool")
        }
        val expected = ToolResultSchemas.generate(PublicToolIdentity.REPLACE_BODY)
        assertEquals(expected, resources.schemaFor("replace_body"))
        assertEquals(expected, resources.schemaFor("replace_body"))
        assertTrue(available.isEmpty())
    }

    @Test
    fun `result lookup fails closed for missing incompatible or mismatched resources`() {
        val indexPath = "/tool-result-schemas.json"
        val schemaPath = "/tool-result-schemas/replace_body.json"
        val index = resourceText(indexPath)
        val schema = resourceText(schemaPath)
        val version =
            Json.parseToJsonElement(index).jsonObject.getValue("contractVersion").jsonPrimitive.content.toInt()
        val cases =
            listOf(
                mapOf(
                    indexPath to
                        index.replaceFirst("\"contractVersion\":$version", "\"contractVersion\":${version + 1}"),
                    schemaPath to schema,
                ),
                mapOf(indexPath to index.replace("\"query_symbols\"", "\"unbound_tool\""), schemaPath to schema),
                mapOf(
                    indexPath to index,
                    schemaPath to
                        schema.replaceFirst("\"contractVersion\":$version", "\"contractVersion\":${version + 1}"),
                ),
                mapOf(
                    indexPath to index,
                    schemaPath to schema.replaceFirst("\"name\":\"replace_body\"", "\"name\":\"add_declaration\""),
                ),
            )
        for (available in cases) {
            val resources = ToolResultSchemas.Resources { path -> available.getValue(path) }
            assertThrows(IllegalStateException::class.java) {
                val _ = resources.schemaFor("replace_body")
            }
        }
        val malformed = ToolResultSchemas.Resources { path -> if (path == indexPath) index else "{" }
        assertThrows(SerializationException::class.java) {
            val _ = malformed.schemaFor("replace_body")
        }
        val invalidRoot = ToolResultSchemas.Resources { path ->
            if (path == indexPath) index else schema.replaceFirst("\"anyOf\"", "\"unexpected\"")
        }
        assertThrows(SerializationException::class.java) {
            val _ = invalidRoot.schemaFor("replace_body")
        }
        for (available in listOf(emptyMap(), mapOf(indexPath to index))) {
            val resources = ToolResultSchemas.Resources { path -> available.getValue(path) }
            assertThrows(NoSuchElementException::class.java) {
                val _ = resources.schemaFor("replace_body")
            }
        }
    }

    private fun resourceText(path: String): String =
        checkNotNull(javaClass.getResourceAsStream(path)) { path }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    @Test
    fun `public query accepts exact source result without widening canonical query result`() {
        val fixture = io.github.amichne.kast.cli.LiveReadOutputSchemaTest()
        val basis =
            io.github.amichne.kast.kernel.EvidenceBasis.Published(
                (readTestGeneration(1) as io.github.amichne.kast.kernel.Refinement.Refined).value
            )
        val evidence =
            io.github.amichne.kast.kernel.EvidenceEnvelope(
                io.github.amichne.kast.protocol.contract.CanonicalOperation.SOURCE_READ.id,
                basis,
                fixture.sourceResult(basis),
            )
        val document =
            with(fixture) {
                io.github.amichne.kast.protocol.wire.presentation.CanonicalSourceReadCliDocuments.project(
                        io.github.amichne.kast.kernel.OperationOutcome.Complete(evidence)
                    )
                    .document()
            }
        assertTrue(ToolResults.validatesSemantic(PublicToolIdentity.QUERY_SYMBOLS, document))
        fixture.assertRejects(io.github.amichne.kast.protocol.contract.CanonicalOperation.QUERY_RUN, document)
    }

    @Test
    fun `result root preserves generated discriminator and finite rejection schema`() {
        val generated = generatedRequestSchema(ChangeRunDocument.serializer())
        val rooted = rootedResultSchema(generated)
        assertEquals(setOf("type", "anyOf", "discriminator"), rooted.keys)
        assertEquals(
            "status",
            rooted.getValue("discriminator").jsonObject.getValue("propertyName").jsonPrimitive.content,
        )
        assertEquals(generated.getValue("anyOf"), rooted.getValue("anyOf"))
        val statuses =
            rooted.getValue("anyOf").jsonArray.map {
                it.jsonObject
                    .getValue("properties")
                    .jsonObject
                    .getValue("status")
                    .jsonObject
                    .getValue("enum")
                    .jsonArray
                    .single()
                    .jsonPrimitive
                    .content
            }
        assertEquals(listOf("COMPLETE", "REJECTED"), statuses)
        val rejected =
            Json.encodeToJsonElement(
                    ChangeRunDocument.serializer(),
                    ChangeRunDocument.Rejected(
                        ChangeRunError(
                            ChangeRejection.PLANNING_REJECTED,
                            ChangeRunExplanation.Planning(ChangePlanRejection.BLOCK_BODY_REQUIRED),
                        )
                    ),
                )
                .jsonObject
        assertTrue(ToolResults.validatesSemantic(PublicToolIdentity.REPLACE_BODY, rejected))
        assertTrue(ToolResults.validatesSemantic(PublicToolIdentity.ADD_DECLARATION, rejected))
    }

    @Test
    fun `unknown schema discriminator fields remain rejected`() {
        val raw = generatedRequestSchema(ChangeRunDocument.serializer()).toString()
        val malformed =
            Json.parseToJsonElement(
                    raw.replace("\"propertyName\":\"status\"", "\"propertyName\":\"status\",\"unrecognized\":true")
                )
                .jsonObject
        assertThrows(SerializationException::class.java) {
            val _ = rootedResultSchema(malformed)
        }
    }
}
