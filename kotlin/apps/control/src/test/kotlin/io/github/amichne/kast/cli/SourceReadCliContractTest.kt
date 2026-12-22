package io.github.amichne.kast.cli

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ExactSymbolSelector
import io.github.amichne.kast.protocol.contract.SourceContainmentDocument
import io.github.amichne.kast.protocol.contract.SourceDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.SourceDeclarationVisibilityDocument
import io.github.amichne.kast.protocol.contract.SourceEnclosingRegionKindDocument
import io.github.amichne.kast.protocol.contract.SourceEntityFilterDocument
import io.github.amichne.kast.protocol.contract.SourceEntityLimitDocument
import io.github.amichne.kast.protocol.contract.SourceEntitySelectionDocument
import io.github.amichne.kast.protocol.contract.SourceLineCountDocument
import io.github.amichne.kast.protocol.contract.SourceReadAnchorDocument
import io.github.amichne.kast.protocol.contract.SourceReadFailureDetail
import io.github.amichne.kast.protocol.contract.SourceReadFormatDocument
import io.github.amichne.kast.protocol.contract.SourceReadPageDocument
import io.github.amichne.kast.protocol.contract.SourceReadRequest
import io.github.amichne.kast.protocol.contract.SourceReadSimpleRequest
import io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument
import io.github.amichne.kast.protocol.contract.SourceTextByteLimitDocument
import io.github.amichne.kast.protocol.contract.SourceTextRequestDocument
import io.github.amichne.kast.protocol.contract.SourceVisibilitySelectionDocument
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class SourceReadCliContractTest {
    @Test
    fun `one-field exact read refines to canonical source request`() {
        val token = "exact:v5:${"A".repeat(21)}Q"
        val exact = (ExactSymbolSelector.parse(token) as Refinement.Refined).value
        val document = Json.encodeToString(SourceReadSimpleRequest.serializer(), SourceReadSimpleRequest(exact))
        val parsed = decodeSourceRequest(document)
        assertEquals(SourceReadAnchorDocument.Symbol(protocolText(token)), parsed.anchor)
        assertEquals(SourceReadFormatDocument.COMPACT, parsed.format)
    }

    @Test
    fun `minimal source read resolves every canonical default`() {
        val token = selectorToken("exact", "v2")
        val expected =
            SourceReadRequest(
                SourceReadAnchorDocument.Symbol(protocolText(token)),
                SourceRegionSelectionDocument.Anchor,
                SourceEntitySelectionDocument.None,
                SourceTextRequestDocument.Complete,
                SourceEntityLimitDocument.parse(250).refinedValue(),
                SourceTextByteLimitDocument.parse(65_536).refinedValue(),
                SourceReadPageDocument.First,
            )

        assertEquals(expected, sourceRequest(expected))
    }

    @Test
    fun `source read composes structural filters window bounds and continuation`() {
        val token = selectorToken("source-selector-v1", null)
        val expected =
            SourceReadRequest(
                SourceReadAnchorDocument.Source(protocolText(token)),
                SourceRegionSelectionDocument.Enclosing(SourceEnclosingRegionKindDocument.CALLABLE_BODY),
                SourceEntitySelectionDocument.Matching(
                    SourceContainmentDocument.DESCENDANTS,
                    listOf(
                        SourceEntityFilterDocument.Declarations(
                            listOf(
                                SourceDeclarationKindDocument.FUNCTION,
                                SourceDeclarationKindDocument.PROPERTY,
                            ),
                            SourceVisibilitySelectionDocument.Exact(
                                listOf(
                                    SourceDeclarationVisibilityDocument.PUBLIC,
                                    SourceDeclarationVisibilityDocument.PRIVATE,
                                )
                            ),
                        ),
                        SourceEntityFilterDocument.Parameters,
                        SourceEntityFilterDocument.Calls,
                        SourceEntityFilterDocument.References,
                    ),
                ),
                SourceTextRequestDocument.Window(
                    SourceLineCountDocument.parse(3).refinedValue(),
                    SourceLineCountDocument.parse(5).refinedValue(),
                ),
                SourceEntityLimitDocument.parse(10).refinedValue(),
                SourceTextByteLimitDocument.parse(4_096).refinedValue(),
                SourceReadPageDocument.Continue(protocolText("source-read-continuation-v1|${"a".repeat(64)}")),
            )

        assertEquals(expected, sourceRequest(expected))
    }

    @Test
    fun `source read invalid combinations fail at usage refinement`() {
        val token = selectorToken("candidate", "v2")
        val invalid =
            listOf(
                """{"anchor":{"type":"CANDIDATE","selector":"$token"},"region":{"type":"ANCHOR"},"entities":{"type":"MATCHING","containment":"DIRECT","filters":[]},"text":{"type":"COMPLETE"},"entity_limit":10,"text_byte_limit":4096,"page":{"type":"FIRST"}}""",
                """{"anchor":{"type":"CANDIDATE","selector":"$token"},"region":{"type":"ANCHOR"},"entities":{"type":"NONE"},"text":{"type":"WINDOW","before_lines":-1,"after_lines":0},"entity_limit":10,"text_byte_limit":4096,"page":{"type":"FIRST"}}""",
                """{"anchor":{"type":"CANDIDATE","selector":"$token"},"region":{"type":"ANCHOR"},"entities":{"type":"MATCHING","containment":"DIRECT","filters":[{"type":"DECLARATION","kinds":["FUNCTION","FUNCTION"],"visibility":{"type":"ANY"}}]},"text":{"type":"COMPLETE"},"entity_limit":10,"text_byte_limit":4096,"page":{"type":"FIRST"}}""",
            )

        invalid.forEach { document ->
            assertInstanceOf(SourceReadFailureDetail.RequestRejected::class.java, sourceRequestFailure(document))
        }
        // A repeated declaration kind is rejected for its repetition, not as an unknown kind.
        val rejected = sourceRequestFailure(invalid.last()) as SourceReadFailureDetail.RequestRejected
        assertEquals(io.github.amichne.kast.protocol.contract.SourceRequestPath.DECLARATION_KINDS, rejected.field.path)
        assertEquals(io.github.amichne.kast.protocol.contract.SourceRequestRule.NONEMPTY_UNIQUE_VALUES, rejected.reason)
        assertInstanceOf(
            SourceReadFailureDetail.ReferenceRejected::class.java,
            sourceRequestFailure(
                """{"anchor":{"type":"CANDIDATE","selector":"unknown:selector"},"region":{"type":"ANCHOR"},"entities":{"type":"NONE"},"text":{"type":"COMPLETE"},"entity_limit":10,"text_byte_limit":4096,"page":{"type":"FIRST"}}"""
            ),
        )
    }

    private fun sourceRequest(request: SourceReadRequest): SourceReadRequest {
        val document = Json {
            encodeDefaults = true
            classDiscriminator = "type"
        }
            .encodeToString(SourceReadRequest.serializer(), request)
        return decodeSourceRequest(document)
    }

    private fun selectorToken(prefix: String, version: String?): String {
        val payload = "{}".toByteArray(StandardCharsets.UTF_8)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
        val digest =
            MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { byte ->
                (byte.toInt() and 0xff).toString(16).padStart(2, '0')
            }
        return listOfNotNull(prefix, version, encoded, digest).joinToString(":")
    }

    private fun protocolText(raw: String) =
        io.github.amichne.kast.protocol.contract.ProtocolText.parse(raw).refinedValue()

    private fun <Strong, Failure> Refinement<Strong, Failure>.refinedValue(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refined value, got $failure")
        }
}
