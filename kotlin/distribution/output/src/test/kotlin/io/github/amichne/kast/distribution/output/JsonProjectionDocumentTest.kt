package io.github.amichne.kast.distribution.output

import io.github.amichne.kast.distribution.contract.configuration.CliOutputFailure
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsonProjectionDocumentTest {
    @Test
    fun `reencoding admits equal decimals and rejects changed numeric values signs and array shape`() {
        val decimal = (JsonProjectionDocument.parse("1.2300") as Refinement.Refined).value
        assertTrue(decimal.reencoded("1.23") is Refinement.Refined)
        for ((before, after) in
            listOf(
                "9223372036854775807" to "9223372036854776000",
                "-0.0" to "0.0",
                Json.encodeToString(listOf(listOf(1), emptyList())) to Json.encodeToString(listOf(1)),
                "null" to "false",
            )) {
            val original = (JsonProjectionDocument.parse(before) as Refinement.Refined).value
            assertEquals(Refinement.Rejected(CliOutputFailure.OUTPUT_VALUE_LOSS), original.reencoded(after))
        }
    }

    @Test
    fun `multiple or malformed JSON documents reject`() {
        val objectDocument = Json.encodeToString(ScalarHolder(1))
        for (document in
            listOf(
                "1\n2",
                "{}{}",
                "{",
                "",
                "invalid",
                "NaN",
                "01",
                objectDocument.replace("\"", ""),
                objectDocument.replace("1", "1,"),
            )) {
            assertEquals(
                Refinement.Rejected(CliOutputFailure.OUTPUT_ENCODING_REJECTED),
                JsonProjectionDocument.parse(document),
            )
        }
    }

    @Test
    fun `a strict document keeps its exact text`() {
        val document = Json.encodeToString(ScalarHolder(1))
        assertEquals(document, (JsonProjectionDocument.parse(document) as Refinement.Refined).value.text)
    }
}

@Serializable private data class ScalarHolder(val key: Int)
