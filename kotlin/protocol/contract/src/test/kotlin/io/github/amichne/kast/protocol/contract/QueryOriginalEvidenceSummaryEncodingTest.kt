package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class QueryOriginalEvidenceSummaryEncodingTest {
    private val json = Json { encodeDefaults = true }

    @Test
    fun `empty reason sets omit redundant arrays and preserve required counts`() {
        val summary = QueryOriginalEvidenceSummaryDocument(offset(0), offset(0), offset(7))
        val encoded = json.encodeToString(QueryOriginalEvidenceSummaryDocument.serializer(), summary)
        val fields = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(setOf("failure_count", "omission_count", "evidence_count"), fields.keys)
        assertEquals("0", fields.getValue("failure_count").jsonPrimitive.content)
        assertEquals("0", fields.getValue("omission_count").jsonPrimitive.content)
        assertEquals("7", fields.getValue("evidence_count").jsonPrimitive.content)
        assertEquals(summary, json.decodeFromString(QueryOriginalEvidenceSummaryDocument.serializer(), encoded))
    }

    @Test
    fun `nonempty finite reason sets preserve their enum values`() {
        val summary =
            QueryOriginalEvidenceSummaryDocument(
                offset(2),
                offset(0),
                offset(2),
                failureKinds = bounded(listOf(QueryEvidenceFailureKind.PREDICATE)),
                predicateReasons = bounded(listOf(QueryPredicateFailureDocument.PREDICATE_UNPROVEN)),
            )
        val encoded = json.encodeToString(QueryOriginalEvidenceSummaryDocument.serializer(), summary)
        val fields = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(
            setOf("failure_count", "omission_count", "evidence_count", "failure_kinds", "predicate_reasons"),
            fields.keys,
        )
        assertEquals(listOf("PREDICATE"), fields.getValue("failure_kinds").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(
            listOf("PREDICATE_UNPROVEN"),
            fields.getValue("predicate_reasons").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(summary, json.decodeFromString(QueryOriginalEvidenceSummaryDocument.serializer(), encoded))
    }

    @Test
    fun `omission samples list at most five locations in order and count the rest`() {
        val samples =
            (7 downTo 0).map { start ->
                QueryOmissionSampleDocument(
                    (ProtocolText.parse(if (start % 2 == 0) "b/B.kt" else "a/A.kt") as Refinement.Refined).value,
                    offset(start),
                    offset(start + 3),
                    RelationLimitationDocument.UNRESOLVED_TARGET,
                )
            }
        val summary =
            QueryOriginalEvidenceSummaryDocument(
                failureCount = offset(0),
                omissionCount = offset(8),
                evidenceCount = offset(8),
                omissionSamples = QueryOmissionSamplesDocument.of(samples + samples.first(), unsampled = 2L),
            )
        val encoded = json.encodeToString(QueryOriginalEvidenceSummaryDocument.serializer(), summary)
        val block = Json.parseToJsonElement(encoded).jsonObject.getValue("omission_samples").jsonObject
        assertEquals(setOf("limit", "listed", "remaining"), block.keys)
        assertEquals("5", block.getValue("limit").jsonPrimitive.content)
        assertEquals("5", block.getValue("remaining").jsonPrimitive.content)
        val listed = block.getValue("listed").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf("a/A.kt:1", "a/A.kt:3", "a/A.kt:5", "a/A.kt:7", "b/B.kt:0"),
            listed.map { it.getValue("file").jsonPrimitive.content + ":" + it.getValue("start").jsonPrimitive.content },
        )
        assertEquals(setOf("file", "start", "end", "reason"), listed.first().keys)
        assertEquals("UNRESOLVED_TARGET", listed.first().getValue("reason").jsonPrimitive.content)
        assertEquals(summary, json.decodeFromString(QueryOriginalEvidenceSummaryDocument.serializer(), encoded))
        assertThrows(IllegalArgumentException::class.java) {
            val _ =
                json.decodeFromString(
                    QueryOriginalEvidenceSummaryDocument.serializer(),
                    encoded.replace("\"limit\":5", "\"limit\":6"),
                )
        }
    }

    @Test
    fun `an unreadable library appears once with its module, and no field appears without one`() {
        val libraries =
            listOf("b.main" to "b.jar", "a.main" to "z.jar", "b.main" to "b.jar").map { (module, library) ->
                QueryUnreadableLibraryDocument(
                    module = text(module),
                    library = text(library),
                )
            }
        val none = QueryOriginalEvidenceSummaryDocument(offset(0), offset(1), offset(1))
        val summary = none.copy(unreadableLibraries = QueryOriginalEvidenceSummaryDocument.unreadable(libraries))
        val encoded =
            listOf(none, summary).map { document ->
                Json.parseToJsonElement(
                        json.encodeToString(QueryOriginalEvidenceSummaryDocument.serializer(), document)
                    )
                    .jsonObject["unreadable_libraries"]
                    ?.jsonArray
                    ?.map { library -> library.jsonObject.values.map { value -> value.jsonPrimitive.content } }
            }
        assertEquals(listOf(null, listOf(listOf("a.main", "z.jar"), listOf("b.main", "b.jar"))), encoded)
    }

    @Test
    fun `a summary without omission locations encodes no sample block`() {
        val summary = QueryOriginalEvidenceSummaryDocument(offset(0), offset(1), offset(1))
        val encoded = json.encodeToString(QueryOriginalEvidenceSummaryDocument.serializer(), summary)
        assertEquals(false, Json.parseToJsonElement(encoded).jsonObject.containsKey("omission_samples"))
    }

    @Test
    fun `an absent required count cannot become a proven zero`() {
        val summary = QueryOriginalEvidenceSummaryDocument(offset(0), offset(0), offset(7))
        val encoded = json.encodeToString(QueryOriginalEvidenceSummaryDocument.serializer(), summary)
        val missingCounts =
            listOf(
                encoded.replace("\"failure_count\":0,", ""),
                encoded.replace("\"omission_count\":0,", ""),
                encoded.replace(",\"evidence_count\":7", ""),
            )
        for (document in missingCounts) {
            assertNotEquals(encoded, document)
            assertThrows(SerializationException::class.java) {
                val _ = json.decodeFromString(QueryOriginalEvidenceSummaryDocument.serializer(), document)
            }
        }
    }

    @Test
    fun `unknown finite reason and null reason collection remain rejected`() {
        val summary =
            QueryOriginalEvidenceSummaryDocument(
                offset(1),
                offset(0),
                offset(1),
                predicateReasons = bounded(listOf(QueryPredicateFailureDocument.PREDICATE_UNPROVEN)),
            )
        val encoded = json.encodeToString(QueryOriginalEvidenceSummaryDocument.serializer(), summary)
        val invalidReasons =
            listOf(
                encoded.replace("PREDICATE_UNPROVEN", "UNKNOWN"),
                encoded.replace("\"predicate_reasons\":[\"PREDICATE_UNPROVEN\"]", "\"predicate_reasons\":null"),
            )
        for (document in invalidReasons) {
            assertNotEquals(encoded, document)
            assertThrows(SerializationException::class.java) {
                val _ = json.decodeFromString(QueryOriginalEvidenceSummaryDocument.serializer(), document)
            }
        }
    }
}

private fun text(raw: String): ProtocolText =
    when (val parsed = ProtocolText.parse(raw)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("$raw is no protocol text: $parsed")
    }

private fun offset(value: Int): ProtocolOffset = (ProtocolOffset.parse(value) as Refinement.Refined).value

private fun <T> bounded(values: List<T>): BoundedProtocolList<T> =
    (BoundedProtocolList.create(values) as Refinement.Refined).value
