package io.github.amichne.kast.cli

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Copilot registers the generated object root directly, retaining each discriminated alternative. */
class CopilotInputSchemaCompatibilityTest {
    private val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)

    @Test
    fun `replace body generated schema requires one exact target and block text`() {
        val schema = PublicToolContract.parameters(PublicToolIdentity.REPLACE_BODY)
        assertEquals("object", schema.getValue("type").toString().trim('"'))
        assertEquals(setOf("verbose", "exact_target", "body"), schema.getValue("properties").jsonObject.keys)
        val examples = PublicToolContract.examples(PublicToolIdentity.REPLACE_BODY)
        assertAdmits(schema, examples.examples.getValue("exact_target").value.toString())
        assertRejects(schema, examples.invalidExamples.getValue("missingBody").value.toString())
    }

    @Test
    fun `query action variants retain their union rather than an optional property bag`() {
        val schema = PublicToolContract.parameters(PublicToolIdentity.QUERY_SYMBOLS)
        val action = schema.getValue("$" + "defs").jsonObject.getValue("Action").jsonObject
        assertEquals(
            setOf(
                "#/${'$'}defs/RunAction",
                "#/${'$'}defs/ResumeAction",
                "#/${'$'}defs/ReadResultAction",
                "#/${'$'}defs/ReadSourceAction",
            ),
            action
                .getValue("anyOf")
                .jsonArray
                .map { it.jsonObject.getValue("${'$'}ref").jsonPrimitive.content }
                .toSet(),
        )
        assertRejects(
            schema,
            PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS)
                .invalidExamples
                .getValue("mixedAction")
                .value
                .toString(),
        )
    }

    private fun assertAdmits(schema: JsonObject, raw: String) {
        assertTrue(registry.getSchema(schema.toString()).validate(raw, InputFormat.JSON).isEmpty())
    }

    private fun assertRejects(schema: JsonObject, raw: String) {
        assertTrue(registry.getSchema(schema.toString()).validate(raw, InputFormat.JSON).isNotEmpty())
    }
}
