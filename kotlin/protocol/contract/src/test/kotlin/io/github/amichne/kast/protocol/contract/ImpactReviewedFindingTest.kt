package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImpactReviewedFindingTest {
    @Test
    fun `compact finding emits reviewed relations independently of a representation model`() {
        val values = ImpactFindingFixture()
        val reviewed = ImpactReviewedValueFixture()
        val plain = values.finding().copy(representation = ImpactFindingRepresentationDocument.NotModeled)
        val empty = Json.parseToJsonElement(Json.encodeToString(plain)).jsonObject
        assertEquals(emptyList<Nothing>(), empty.getValue("reviewed_relations").jsonArray.toList())
        val finding = plain.copy(reviewedRelations = reviewed.bounded(listOf(reviewed.transfer.binding)))
        val encoded = Json.parseToJsonElement(Json.encodeToString(finding)).jsonObject
        assertEquals(
            setOf(
                "path",
                "producer",
                "destination",
                "representation",
                "terminal",
                "boundary_obligations",
                "classification",
                "last_edge",
                "missing",
                "positions",
                "reviewed_relations",
            ),
            encoded.keys,
        )
        assertEquals(
            "NOT_MODELED",
            encoded.getValue("representation").jsonObject.getValue("type").jsonPrimitive.content,
        )
        val relation =
            encoded.getValue("reviewed_relations").jsonArray.single().jsonObject.getValue("authority").jsonObject
        assertEquals("KOTLIN_2_4_21_ITERABLE_MAP_V1", relation.getValue("rule").jsonPrimitive.content)
        assertEquals("NOT_ESTABLISHED", relation.getValue("actual_execution").jsonPrimitive.content)
        assertEquals("NOT_ESTABLISHED", relation.getValue("invocation_count").jsonPrimitive.content)
        assertTrue(ImpactWitnessDocument.Finding(finding).hasSourceBasis(reviewed.binding.basis))
        val foreign =
            reviewed.transfer.binding.copy(
                authority =
                    reviewed.binding.copy(
                        basis =
                            (reviewed.binding.basis as ImpactSemanticBasisDocument.Published).copy(
                                root = reviewed.text("/other")
                            )
                    )
            )
        assertFalse(
            ImpactWitnessDocument.Finding(finding.copy(reviewedRelations = reviewed.bounded(listOf(foreign))))
                .hasSourceBasis(reviewed.binding.basis)
        )
    }

    @Test
    fun `reviewed witnesses and representation histories expose separate provenance tags`() {
        val values = ImpactFindingFixture()
        val fixture = ImpactReviewedValueFixture()
        val witness: ImpactWitnessDocument =
            ImpactWitnessDocument.ReviewedTransfer(values.count(0), values.count(0), fixture.transfer)
        val history: ImpactRepresentationHistoryDocument =
            ImpactRepresentationHistoryDocument.ReviewedTransfer(fixture.transfer)
        val finding: ImpactFindingProvenanceDocument =
            ImpactFindingProvenanceDocument.ReviewedLibrary(fixture.transfer.binding)
        val encodedWitness = Json.parseToJsonElement(Json.encodeToString(witness)).jsonObject
        val encodedHistory = Json.parseToJsonElement(Json.encodeToString(history)).jsonObject
        val encodedFinding = Json.parseToJsonElement(Json.encodeToString(finding)).jsonObject
        assertEquals("REVIEWED_TRANSFER", encodedWitness.getValue("type").jsonPrimitive.content)
        assertEquals(setOf("type", "observation_ordinal", "transfer_ordinal", "transfer"), encodedWitness.keys)
        assertEquals("REVIEWED_TRANSFER", encodedHistory.getValue("type").jsonPrimitive.content)
        assertEquals(setOf("type", "transfer"), encodedHistory.keys)
        assertEquals("REVIEWED_LIBRARY", encodedFinding.getValue("type").jsonPrimitive.content)
        assertEquals(setOf("type", "binding"), encodedFinding.keys)
    }

    @Test
    fun `reviewed source evidence encodes exact artifact spans and rejects changed hashes`() {
        val fixture = ImpactReviewedValueFixture()
        val artifacts =
            org.junit.jupiter.api.Assertions.assertInstanceOf(
                ImpactReviewedCollectionArtifactsDocument::class.java,
                fixture.binding.artifacts,
            )
        val encoded =
            Json.parseToJsonElement(Json.encodeToString<ImpactReviewedArtifactsDocument>(artifacts)).jsonObject
        assertEquals(
            setOf(
                "binary_artifact_sha256",
                "source_artifact_sha256",
                "source_entry",
                "source_entry_sha256",
                "facade_sha256",
                "implementation_sha256",
                "sections",
                "helpers",
            ),
            encoded.keys,
        )
        assertEquals("commonMain/generated/_Collections.kt", encoded.getValue("source_entry").jsonPrimitive.content)
        assertEquals(
            "bd8250210584cb659847dce9cda660f8e9906e5def7fbebcea93dc6dcb6a88a3",
            encoded.getValue("binary_artifact_sha256").jsonPrimitive.content,
        )
        assertEquals(
            "1e29c0668b0aa555e7b154e5da2e8094e1b755cfee25737839195bbbdad8a4a2",
            encoded.getValue("source_artifact_sha256").jsonPrimitive.content,
        )
        assertMapSpans(encoded.getValue("sections").jsonObject)
        val changed =
            listOf(
                artifacts.copy(sourceEntrySha256 = fixture.text("f".repeat(64))),
                artifacts.copy(facadeSha256 = fixture.text("f".repeat(64))),
                artifacts.copy(implementationSha256 = fixture.text("f".repeat(64))),
                artifacts.copy(
                    sections =
                        (artifacts.sections as ImpactReviewedCollectionSectionsDocument.Map).copy(
                            mapLines = (artifacts.sections as ImpactReviewedCollectionSectionsDocument.Map).mapToLines
                        )
                ),
            )
        for (artifact in changed) assertFalse(
            fixture.binding.copy(artifacts = artifact).admits(fixture.binding.enclosing)
        )
    }

    private fun assertMapSpans(sections: kotlinx.serialization.json.JsonObject) {
        val map = sections.getValue("map_lines").jsonObject
        val mapTo = sections.getValue("map_to_lines").jsonObject
        assertEquals("1744", map.getValue("first").jsonPrimitive.content)
        assertEquals("1746", map.getValue("last").jsonPrimitive.content)
        assertEquals("1819", mapTo.getValue("first").jsonPrimitive.content)
        assertEquals("1823", mapTo.getValue("last").jsonPrimitive.content)
    }
}
