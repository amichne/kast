package io.github.amichne.kast.evidence.read

import io.github.amichne.kast.kernel.EvidenceGenerationFailure
import io.github.amichne.kast.workspace.contract.SemanticReadRevisionKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

@OptIn(EvidenceCodec::class)
class PublishedRecordTest {
    @Serializable
    private class Input(
        val generation: Long? = null,
        val result: Int,
        val qualification: Int? = null,
        val live: String? = null,
    )

    private fun input(generation: Long? = null, qualification: Int? = null, live: String? = null) =
        Json.encodeToString(Input.serializer(), Input(generation, 0, qualification, live))

    private val json = Json { encodeDefaults = true }
    private val complete = CompleteFields.serializer(Int.serializer(), String.serializer())
    private val qualified = QualifiedFields.serializer(Int.serializer(), Int.serializer(), String.serializer())

    @Test
    fun `mixed evidence cannot yield a generation even when that generation alone would be valid`() {
        for (number in listOf(-1L, 0L, 17L, Long.MAX_VALUE)) {
            val document = input(number, live = "mixed")
            val partial = input(number, 1, "mixed")
            val raw = json.decodeFromString(complete, document)
            val qualifiedFields = json.decodeFromString(qualified, partial)
            assertEquals(DecodedBasis.ConflictingOrMissing, raw.readBasis())
            assertEquals(DecodedBasis.ConflictingOrMissing, qualifiedFields.readBasis())
            assertEquals(document, json.encodeToString(complete, raw))
            assertEquals(partial, json.encodeToString(qualified, qualifiedFields))
        }
        val negative = json.decodeFromString(complete, input(-1))
        assertEquals(DecodedBasis.InvalidGeneration(EvidenceGenerationFailure.NEGATIVE), negative.readBasis())
        val missing = json.decodeFromString(complete, input())
        assertEquals(DecodedBasis.ConflictingOrMissing, missing.readBasis())
        val live = json.decodeFromString(complete, input(live = "document"))
        assertEquals(DecodedBasis.Live("document"), live.readBasis())
    }

    @Test
    fun `redaction preserves the size of nested publication strings used for retention`() {
        for (number in listOf(0L, 9L, 10L, 123L, Long.MAX_VALUE)) {
            val document = input(number)
            val fields = json.decodeFromString(complete, document)
            val admitted = (fields.readBasis() as DecodedBasis.Published).generation
            val key = SemanticReadRevisionKey.published(admitted)
            assertEquals("EvidenceGeneration(value=$number)".length, admitted.toString().length)
            assertEquals("SemanticReadRevisionKey(value=$number)".length, key.toString().length)
            assertFalse(admitted.toString().any { it.isDigit() })
            assertFalse(key.toString().any { it.isDigit() })
            assertEquals(document, json.encodeToString(complete, fields))
        }
    }
}
