package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.DiagnosticCheckQualification
import io.github.amichne.kast.protocol.contract.DiagnosticCheckResult
import io.github.amichne.kast.protocol.contract.DiagnosticDocument
import io.github.amichne.kast.protocol.contract.DiagnosticKnownCountDocument
import io.github.amichne.kast.protocol.contract.DiagnosticLimitationDocument
import io.github.amichne.kast.protocol.contract.DiagnosticLimitationReasonDocument
import io.github.amichne.kast.protocol.contract.DiagnosticLocationDocument
import io.github.amichne.kast.protocol.contract.DiagnosticRangeDocument
import io.github.amichne.kast.protocol.contract.DiagnosticSeverityDocument
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CanonicalReadGeneratedSerializationTest {
    @Test
    fun `proof carrying qualifications round trip and malformed claims fail closed`() {
        val diagnostic =
            DiagnosticCheckQualification.create(
                    DiagnosticKnownCountDocument.parse(3).refinedValue(),
                    resultLimitReached = true,
                    analyzedFiles = listOf(text("src/A.kt")),
                    limitations =
                        listOf(
                            DiagnosticLimitationDocument(
                                text("src/B.kt"),
                                DiagnosticLimitationReasonDocument.INDEXING,
                            )
                        ),
                )
                .refinedValue()
        assertQualification(
            CanonicalReadSerializers.diagnosticCheckQualification,
            diagnostic,
            """{"known_diagnostic_count":3,"result_limit_reached":true,"analyzed_files":["src/A.kt"],"limitations":[{"file":"src/B.kt","reason":"INDEXING"}]}""",
            listOf(
                """{"known_diagnostic_count":0,"result_limit_reached":false,"analyzed_files":[],"limitations":[]}""",
                """{"known_diagnostic_count":3,"result_limit_reached":true,"analyzed_files":["src/A.kt"],"limitations":[{"file":"src/A.kt","reason":"INDEXING"}]}""",
            ),
        )
    }

    @Test
    fun `generated empty and list documents reject unknown missing and invalid content`() {
        val resultCodec = CanonicalReadSerializers.diagnosticCheckResult
        val result =
            DiagnosticCheckResult(
                BoundedProtocolList.create(
                        listOf(
                            DiagnosticDocument(
                                DiagnosticSeverityDocument.WARNING,
                                text("UNUSED"),
                                text("unused"),
                                DiagnosticLocationDocument(
                                    text("candidate:v2:diagnostic"),
                                    text("src/A.kt"),
                                    DiagnosticRangeDocument.create(offset(7), offset(7)).refinedValue(),
                                ),
                            )
                        )
                    )
                    .refinedValue()
            )
        val document =
            json(
                """{"diagnostics":[{"severity":"WARNING","code":"UNUSED","message":"unused","location":{"candidate_selector":"candidate:v2:diagnostic","file":"src/A.kt","range":{"start_inclusive":7,"end_exclusive":7}}}]}"""
            )
        assertEquals(WireValueEncoding.Encoded(document), resultCodec.encode(result, WireValueRole.RESULT))
        assertEquals(WireDecoding.Decoded(result), resultCodec.decode(document, WireValueRole.RESULT))
        listOf(
                """{}""",
                """{"diagnostics":[{"severity":"unknown","code":"UNUSED","message":"unused","location":{"file":"src/A.kt","range":{"start_inclusive":7,"end_exclusive":7}}}]}""",
                """{"diagnostics":[],"extra":true}""",
            )
            .forEach { malformed ->
                assertEquals(
                    WireDecoding.Rejected(WireFailure.InvalidPayload(WireValueRole.RESULT)),
                    resultCodec.decode(json(malformed), WireValueRole.RESULT),
                )
            }
    }

    @Test
    fun `missing module jdk causes keep distinct wire reasons`() {
        val expected =
            mapOf(
                DiagnosticLimitationReasonDocument.MODULE_JDK_UNDECLARED to "MODULE_JDK_UNDECLARED",
                DiagnosticLimitationReasonDocument.MODULE_JDK_UNREGISTERED to "MODULE_JDK_UNREGISTERED",
                DiagnosticLimitationReasonDocument.MODULE_JDK_NOT_JAVA to "MODULE_JDK_NOT_JAVA",
                DiagnosticLimitationReasonDocument.MODULE_JDK_WITHOUT_CLASSES to "MODULE_JDK_WITHOUT_CLASSES",
            )
        val codec = CanonicalReadSerializers.diagnosticCheckQualification
        expected.forEach { (reason, wire) ->
            val qualification =
                DiagnosticCheckQualification.create(
                        DiagnosticKnownCountDocument.parse(0).refinedValue(),
                        resultLimitReached = false,
                        analyzedFiles = emptyList(),
                        limitations = listOf(DiagnosticLimitationDocument(text("src/Outcome.kt"), reason)),
                    )
                    .refinedValue()

            val encoded = codec.encode(qualification, WireValueRole.QUALIFICATION) as WireValueEncoding.Encoded
            val limitation = encoded.value.jsonObject.getValue("limitations").jsonArray.single().jsonObject

            assertEquals("src/Outcome.kt", limitation.getValue("file").jsonPrimitive.content)
            assertEquals(wire, limitation.getValue("reason").jsonPrimitive.content)
            assertEquals(
                WireDecoding.Decoded(qualification),
                codec.decode(encoded.value, WireValueRole.QUALIFICATION),
            )
        }
    }

    private fun json(document: String): JsonElement = wireJson.parseToJsonElement(document)

    private fun <Qualification> assertQualification(
        codec: WireValueCodec<Qualification>,
        qualification: Qualification,
        encoded: String,
        malformed: List<String>,
    ) {
        val document = json(encoded)
        assertEquals(
            WireValueEncoding.Encoded(document),
            codec.encode(qualification, WireValueRole.QUALIFICATION),
        )
        assertEquals(
            WireDecoding.Decoded(qualification),
            codec.decode(document, WireValueRole.QUALIFICATION),
        )
        malformed.forEach { raw ->
            assertEquals(
                WireDecoding.Rejected(WireFailure.InvalidPayload(WireValueRole.QUALIFICATION)),
                codec.decode(json(raw), WireValueRole.QUALIFICATION),
            )
        }
    }

    private fun text(raw: String): ProtocolText = ProtocolText.parse(raw).refinedValue()

    private fun offset(raw: Int): ProtocolOffset = ProtocolOffset.parse(raw).refinedValue()

    private fun <Strong, Failure> Refinement<Strong, Failure>.refinedValue(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refined value, got $failure")
        }
}
