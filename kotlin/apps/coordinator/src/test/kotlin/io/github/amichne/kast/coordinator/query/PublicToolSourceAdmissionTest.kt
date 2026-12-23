package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicToolSourceAdmissionTest {
    @Test
    fun `source excerpt chooses a maximum line count independently of its body region`() {
        val raw = Json {
            encodeDefaults = true
        }
            .encodeToJsonElement(ExcerptReadInput(ExcerptReadAction("exact:v5:AAAAAAAAAAAAAAAAAAAAAA", ExcerptText(7))))
        val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, raw)
        assertTrue(admitted is Refinement.Refined, admitted.toString())
        val request = ((admitted as Refinement.Refined).value.canonical as PublicToolCanonical.Source).request
        val encoded =
            Json.encodeToJsonElement(
                    io.github.amichne.kast.protocol.contract.SourceReadRequest.serializer(),
                    request,
                )
                .jsonObject
        val text = encoded.getValue("text").jsonObject
        assertEquals("EXCERPT", text.getValue("type").jsonPrimitive.content)
        assertEquals("7", text.getValue("max_lines").jsonPrimitive.content)
        assertEquals(
            io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Body(
                io.github.amichne.kast.protocol.contract.SourceBodyKindDocument.CALLABLE
            ),
            request.region,
        )
    }

    @Test
    fun `exact declaration focus uses strict snapshot admission without changing its identity`() {
        val reference = text("exact:v5:AAAAAAAAAAAAAAAAAAAAAA")
        val raw =
            Json.encodeToJsonElement(
                PublicToolQuerySymbols(PublicToolReadSourceAction(reference, PublicToolRegion.CALLABLE_BODY))
            )
        val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, raw)
        assertTrue(admitted is Refinement.Refined, admitted.toString())
        val request = ((admitted as Refinement.Refined).value.canonical as PublicToolCanonical.Source).request
        val encoded =
            Json.encodeToJsonElement(
                    io.github.amichne.kast.protocol.contract.SourceReadRequest.serializer(),
                    request,
                )
                .jsonObject
        val anchor = encoded.getValue("anchor").jsonObject
        assertEquals("SYMBOL_SNAPSHOT", anchor.getValue("type").jsonPrimitive.content)
        assertEquals(reference.value, anchor.getValue("selector").jsonPrimitive.content)
        assertEquals(
            io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Body(
                io.github.amichne.kast.protocol.contract.SourceBodyKindDocument.CALLABLE
            ),
            request.region,
        )
    }

    @Test
    fun `every source region lowers to its existing canonical selection`() {
        val candidate = text("candidate:v5:AAAAAAAAAAAAAAAAAAAAAA")
        val expected =
            listOf(
                io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Anchor,
                io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Body(
                    io.github.amichne.kast.protocol.contract.SourceBodyKindDocument.CALLABLE
                ),
                io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Body(
                    io.github.amichne.kast.protocol.contract.SourceBodyKindDocument.CLASS
                ),
                io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.File,
                io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Enclosing(
                    io.github.amichne.kast.protocol.contract.SourceEnclosingRegionKindDocument.DECLARATION
                ),
                io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Enclosing(
                    io.github.amichne.kast.protocol.contract.SourceEnclosingRegionKindDocument.CALLABLE_BODY
                ),
                io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Enclosing(
                    io.github.amichne.kast.protocol.contract.SourceEnclosingRegionKindDocument.CLASS_BODY
                ),
            )
        assertEquals(expected.size, PublicToolRegion.entries.size)
        for ((index, region) in PublicToolRegion.entries.withIndex()) {
            val raw = Json.encodeToJsonElement(PublicToolQuerySymbols(PublicToolReadSourceAction(candidate, region)))
            val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, raw) as Refinement.Refined
            val request = (admitted.value.canonical as PublicToolCanonical.Source).request
            assertEquals(expected[index], request.region)
        }
    }

    @Test
    fun `source selector reentry preserves the token and nullable presentation defaults`() {
        // This fixture proves syntax admission only. Source admission still needs an issued snapshot.
        val selector = text("source-selector-v2:eA:2d711642b726b04401627ca9fbac32f5c8530fb1903cc4db02258717921a4881")
        for (presentation in
            listOf(
                null,
                PublicToolSourceTextNone,
                PublicToolSourceTextComplete,
                PublicToolSourceTextWindow(),
                PublicToolSourceTextExcerpt(),
            )) {
            val raw = Json {
                encodeDefaults = true
            }
                .encodeToJsonElement(PublicToolQuerySymbols(PublicToolReadSourceAction(selector, text = presentation)))
            val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, raw) as Refinement.Refined
            val request = (admitted.value.canonical as PublicToolCanonical.Source).request
            assertEquals(
                io.github.amichne.kast.protocol.contract.SourceReadAnchorDocument.Source(selector),
                request.anchor,
            )
            assertEquals(io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Anchor, request.region)
            when (presentation) {
                null,
                PublicToolSourceTextComplete ->
                    assertEquals(
                        io.github.amichne.kast.protocol.contract.SourceTextRequestDocument.Complete,
                        request.text,
                    )
                PublicToolSourceTextNone ->
                    assertEquals(io.github.amichne.kast.protocol.contract.SourceTextRequestDocument.None, request.text)
                is PublicToolSourceTextWindow -> {
                    val window =
                        request.text as io.github.amichne.kast.protocol.contract.SourceTextRequestDocument.Window
                    assertEquals(5, window.beforeLines.value)
                    assertEquals(5, window.afterLines.value)
                }
                is PublicToolSourceTextExcerpt ->
                    assertEquals(
                        40,
                        (request.text as io.github.amichne.kast.protocol.contract.SourceTextRequestDocument.Excerpt)
                            .maxLines
                            .value,
                    )
            }
        }
    }

    @Test
    fun `unknown regions coordinates and excess line counts reject before source admission`() {
        val invalid =
            listOf(
                "\"region\":\"NEAREST_GUESS\"",
                "\"startOffset\":20",
                "\"text\":{\"type\":\"WINDOW\",\"before_lines\":-1}",
                "\"text\":{\"type\":\"WINDOW\",\"after_lines\":1001}",
                "\"text\":{\"type\":\"EXCERPT\",\"max_lines\":0}",
                "\"text\":{\"type\":\"EXCERPT\",\"max_lines\":1001}",
                "\"text\":{\"type\":\"COMPLETE\",\"after_lines\":2}",
            )
        for (fields in invalid) {
            val raw =
                Json.parseToJsonElement(
                    """
                    {"request":{
                      "type":"READ_SOURCE",
                      "candidate_ref":"candidate:v5:AAAAAAAAAAAAAAAAAAAAAA",
                      $fields
                    }}
                    """
                        .trimIndent()
                )
            assertTrue(PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, raw) is Refinement.Rejected, fields)
        }
    }

    @Test
    fun `read source selects an enclosing body and independent text window without coordinates`() {
        val input =
            FocusedReadInput(
                FocusedReadAction(
                    candidateRef = "candidate:v5:AAAAAAAAAAAAAAAAAAAAAA",
                    region = "ENCLOSING_CALLABLE_BODY",
                    text = FocusedTextWindow(beforeLines = 2, afterLines = 3),
                )
            )
        val raw = Json { encodeDefaults = true }.encodeToJsonElement(input)
        val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, raw)
        assertTrue(admitted is Refinement.Refined, admitted.toString())
        val request = ((admitted as Refinement.Refined).value.canonical as PublicToolCanonical.Source).request
        assertEquals(
            io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Enclosing(
                io.github.amichne.kast.protocol.contract.SourceEnclosingRegionKindDocument.CALLABLE_BODY
            ),
            request.region,
        )
        val window = request.text as io.github.amichne.kast.protocol.contract.SourceTextRequestDocument.Window
        assertEquals(2, window.beforeLines.value)
        assertEquals(3, window.afterLines.value)
        assertEquals(io.github.amichne.kast.protocol.contract.SourceEntitySelectionDocument.None, request.entities)
    }

    @Test
    fun `read source retains exact candidate and delegates source anchor admission`() {
        val candidate = (ProtocolText.parse("candidate:v5:AAAAAAAAAAAAAAAAAAAAAA") as Refinement.Refined).value
        val input = PublicToolQuerySymbols(PublicToolReadSourceAction(candidate))
        val raw = Json.encodeToJsonElement(PublicToolQuerySymbols.serializer(), input)
        val admitted = (PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, raw) as Refinement.Refined).value
        val source = (admitted.canonical as PublicToolCanonical.Source).request
        assertEquals(
            io.github.amichne.kast.protocol.contract.SourceReadAnchorDocument.Candidate(candidate),
            source.anchor,
        )
        assertEquals(io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument.Anchor, source.region)
        assertEquals(io.github.amichne.kast.protocol.contract.SourceEntitySelectionDocument.None, source.entities)
        assertEquals(io.github.amichne.kast.protocol.contract.SourceTextRequestDocument.Complete, source.text)
        val badDigest = (ProtocolText.parse("candidate:v3:eA:" + "0".repeat(64)) as Refinement.Refined).value
        val malformed =
            Json.encodeToJsonElement(
                PublicToolQuerySymbols.serializer(),
                PublicToolQuerySymbols(PublicToolReadSourceAction(badDigest)),
            )
        assertTrue(
            PublicToolContract.schema(PublicToolIdentity.QUERY_SYMBOLS).admit(malformed)
                is io.github.amichne.kast.kernel.Validation.Validated
        )
        assertEquals(
            Refinement.Rejected(
                PublicToolInputFailure.SourceAnchor(
                    io.github.amichne.kast.protocol.contract.SourceReadAnchorDocumentFailure.PAYLOAD_DIGEST_MISMATCH
                )
            ),
            PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, malformed),
        )
    }

    private fun text(raw: String): ProtocolText = (ProtocolText.parse(raw) as Refinement.Refined).value
}

@Serializable private data class FocusedReadInput(val request: FocusedReadAction)

@Serializable
private data class FocusedReadAction(
    @SerialName("candidate_ref") val candidateRef: String,
    val region: String,
    val text: FocusedTextWindow,
    val type: String = "READ_SOURCE",
)

@Serializable
private data class FocusedTextWindow(
    @SerialName("before_lines") val beforeLines: Int,
    @SerialName("after_lines") val afterLines: Int,
    val type: String = "WINDOW",
)

@Serializable private data class ExcerptReadInput(val request: ExcerptReadAction)

@Serializable
private data class ExcerptReadAction(
    @SerialName("candidate_ref") val candidateRef: String,
    val text: ExcerptText,
    val region: String = "CALLABLE_BODY",
    val type: String = "READ_SOURCE",
)

@Serializable private data class ExcerptText(@SerialName("max_lines") val maxLines: Int, val type: String = "EXCERPT")
