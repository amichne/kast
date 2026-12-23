package io.github.amichne.kast.coordinator.schema

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CanonicalJsonTest {
    @Serializable private data class Example(val z: Int?, @SerialName("a\"") val text: String)

    @Serializable
    private data class SampleSchema(val type: String, val examples: List<Example>, val additionalProperties: Boolean)

    @Test
    fun `schema identity sorts nested keys while preserving array order, escaping and explicit nulls`() {
        val sample =
            SampleSchema(
                type = "object",
                examples = listOf(Example(null, "Kast\nτάξη\t\"\\"), Example(-27, "Ω")),
                additionalProperties = false,
            )
        val document = Json.encodeToJsonElement(SampleSchema.serializer(), sample).jsonObject
        val schema = (NetworkntJsonSchemaCompiler.compile(document) as Refinement.Refined).value

        // SHA-256 of the sorted, compact UTF-8 document, calculated independently of the Kotlin serializer.
        assertEquals("sha256:0a7438ee6f489f05f4f9f2e18574096c0c06aedbc5bc77f24a252c8b4b898c53", schema.digest.value)
    }
}
