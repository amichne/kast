package io.github.amichne.kast.cli

import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.LocalDeclarationAddressCliDocument
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class CallbackSchemaReuseTest {
    @Test
    fun `reusable callback definitions preserve every serializer constraint and closed variant`() {
        val schema = installedServerOutputSchema(CanonicalOperation.QUERY_RUN)
        val definitions = schema.getValue("\$defs").jsonObject
        for ((name, serializer) in
            listOf(
                "callbackCompilerTarget" to
                    io.github.amichne.kast.protocol.wire.presentation.CanonicalCallbackSchemaDocuments.serializers
                        .getValue("callbackCompilerTarget"),
                "callbackBodyBinding" to
                    io.github.amichne.kast.protocol.wire.presentation.CanonicalCallbackSchemaDocuments.serializers
                        .getValue("callbackBodyBinding"),
                "callbackObservation" to CanonicalQueryCliDocuments.callbackObservationSerializer,
                "callableObservation" to CanonicalQueryCliDocuments.callableObservationSerializer,
                "localDeclarationAddress" to LocalDeclarationAddressCliDocument.serializer(),
            )) {
            assertEquivalent(generatedOutputSchema(serializer), definitions.getValue(name), definitions)
        }
    }

    @Test
    fun `closed operation schemas retain one canonical projection per process`() {
        for (operation in CanonicalOperation.entries) {
            assertSame(installedServerOutputSchema(operation), installedServerOutputSchema(operation))
            assertSame(installedSemanticResultSchema(operation), installedSemanticResultSchema(operation))
        }
        for (tool in io.github.amichne.kast.protocol.registry.PublicToolIdentity.entries) {
            assertSame(installedPublicToolOutputSchema(tool), installedPublicToolOutputSchema(tool))
            assertSame(installedPublicToolSemanticResultSchema(tool), installedPublicToolSemanticResultSchema(tool))
        }
    }

    private fun assertEquivalent(generated: JsonElement, actual: JsonElement, definitions: JsonObject) {
        val expected = PresentedBasisSchema.presented(generated)
        if (expected is JsonObject && "\$ref" in expected) {
            assertEquals(expected, actual)
            return
        }
        if (actual is JsonObject && "\$ref" in actual) {
            assertEquals(setOf("\$ref"), actual.keys)
            val reference = actual.getValue("\$ref").jsonPrimitive.content
            assertEquals(true, reference.startsWith("#/\$defs/"))
            assertEquivalent(expected, definitions.getValue(reference.removePrefix("#/\$defs/")), definitions)
            return
        }
        when (expected) {
            is JsonObject -> {
                actual as JsonObject
                assertEquals(expected.keys, actual.keys)
                expected.forEach { (key, child) -> assertEquivalent(child, actual.getValue(key), definitions) }
            }
            is JsonArray -> {
                actual as JsonArray
                assertEquals(expected.size, actual.size)
                expected.indices.forEach { assertEquivalent(expected[it], actual[it], definitions) }
            }
            is JsonPrimitive -> assertEquals(expected, actual)
        }
    }
}
