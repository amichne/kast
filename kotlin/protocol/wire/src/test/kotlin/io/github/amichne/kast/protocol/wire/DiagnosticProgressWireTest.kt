package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.DiagnosticCheckQualification
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRejection
import io.github.amichne.kast.protocol.contract.DiagnosticCheckResult
import io.github.amichne.kast.protocol.contract.DiagnosticInventoryDocument
import io.github.amichne.kast.protocol.contract.DiagnosticKnownCountDocument
import io.github.amichne.kast.protocol.contract.DiagnosticProgressDocument
import io.github.amichne.kast.protocol.contract.DiagnosticProgressStage
import io.github.amichne.kast.protocol.contract.DiagnosticProgressStop
import io.github.amichne.kast.protocol.contract.ProtocolText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class DiagnosticProgressWireTest {
    @Test
    fun `enumeration progress serializes explicit unknown inventory and exact stop`() {
        val value = enumerationResult()
        val encoded =
            CanonicalReadSerializers.diagnosticCheckResult.encode(value, WireValueRole.RESULT)
                as WireValueEncoding.Encoded
        val document = encoded.value.jsonObject.getValue("progress").jsonObject
        assertEquals("ENUMERATION", document.getValue("stage").jsonPrimitive.content)
        assertEquals("ENUMERATION_FILE_LIMIT", document.getValue("stop").jsonPrimitive.content)
        assertEquals("0", document.getValue("known_diagnostic_count").jsonPrimitive.content)
        val inventory = document.getValue("inventory").jsonObject
        assertEquals(setOf("type"), inventory.keys)
        assertEquals("ENUMERATING", inventory.getValue("type").jsonPrimitive.content)
        // Without a measured budget, the wire states the absent report as an explicit null.
        assertEquals(kotlinx.serialization.json.JsonNull, document.getValue("execution_budget"))
    }

    @Test
    fun `qualified empty diagnostic page preserves its continuation`() {
        val value =
            DiagnosticCheckQualification.create(
                    DiagnosticKnownCountDocument.parse(0).refined(),
                    false,
                    emptyList(),
                    emptyList(),
                    ProtocolText.parse("diagnostic:v1:fixture").refined(),
                )
                .refined()
        val encoded =
            CanonicalReadSerializers.diagnosticCheckQualification.encode(value, WireValueRole.QUALIFICATION)
                as WireValueEncoding.Encoded
        assertEquals("diagnostic:v1:fixture", encoded.value.jsonObject.getValue("continuation").jsonPrimitive.content)
        assertEquals(
            WireDecoding.Decoded(value),
            CanonicalReadSerializers.diagnosticCheckQualification.decode(encoded.value, WireValueRole.QUALIFICATION),
        )
    }

    @Test
    fun `retention refusal preserves a closed cause and refuses a contradictory native successor`() {
        val cause = io.github.amichne.kast.protocol.contract.DiagnosticRetentionFailureDocument.CAPACITY_EXCEEDED
        val qualification =
            DiagnosticCheckQualification.create(
                    DiagnosticKnownCountDocument.parse(4).refined(),
                    true,
                    emptyList(),
                    emptyList(),
                    retentionFailure = cause,
                )
                .refined()
        val encoded =
            CanonicalReadSerializers.diagnosticCheckQualification.encode(qualification, WireValueRole.QUALIFICATION)
                as WireValueEncoding.Encoded
        assertEquals("CAPACITY_EXCEEDED", encoded.value.jsonObject.getValue("retention_failure").jsonPrimitive.content)
        assertFalse(encoded.value.jsonObject.containsKey("continuation"))
        assertEquals(
            WireDecoding.Decoded(qualification),
            CanonicalReadSerializers.diagnosticCheckQualification.decode(encoded.value, WireValueRole.QUALIFICATION),
        )
        assertEquals(
            Refinement.Rejected(
                io.github.amichne.kast.protocol.contract.DiagnosticCheckQualificationFailure
                    .CONTINUATION_RETENTION_CONFLICT
            ),
            DiagnosticCheckQualification.create(
                DiagnosticKnownCountDocument.parse(4).refined(),
                true,
                emptyList(),
                emptyList(),
                ProtocolText.parse("diagnostic:v1:native").refined(),
                cause,
            ),
        )
        val output = ProtocolText.parse("diagnostic-output:v1:00000000-0000-0000-0000-000000000001").refined()
        assertEquals(
            cause,
            DiagnosticCheckQualification.create(
                    DiagnosticKnownCountDocument.parse(4).refined(),
                    true,
                    emptyList(),
                    emptyList(),
                    output,
                    cause,
                )
                .refined()
                .retentionFailure,
        )
    }

    @Test
    fun `every diagnostic rejection has its own exact finite wire name`() {
        for (reason in DiagnosticCheckRejection.entries) {
            val encoded =
                CanonicalReadSerializers.diagnosticCheckRejection.encode(reason, WireValueRole.REJECTION)
                    as WireValueEncoding.Encoded
            assertEquals(reason.name, encoded.value.jsonPrimitive.content)
            assertEquals(
                WireDecoding.Decoded(reason),
                CanonicalReadSerializers.diagnosticCheckRejection.decode(encoded.value, WireValueRole.REJECTION),
            )
        }
    }

    @Test
    fun `unknown progress stage rejects at wire boundary`() {
        val valid =
            CanonicalReadSerializers.diagnosticCheckResult.encode(enumerationResult(), WireValueRole.RESULT)
                as WireValueEncoding.Encoded
        val malformed = Json.parseToJsonElement(valid.value.toString().replaceFirst("\"ENUMERATION\"", "\"INVENTED\""))
        val decoded = CanonicalReadSerializers.diagnosticCheckResult.decode(malformed, WireValueRole.RESULT)
        assertEquals(WireDecoding.Rejected(WireFailure.InvalidPayload(WireValueRole.RESULT)), decoded)
    }

    private fun enumerationResult(): DiagnosticCheckResult {
        val progress =
            DiagnosticProgressDocument(
                DiagnosticProgressStage.ENUMERATION,
                DiagnosticInventoryDocument.Enumerating,
                emptyList(),
                stop = DiagnosticProgressStop.ENUMERATION_FILE_LIMIT,
                knownDiagnosticCount = DiagnosticKnownCountDocument.parse(0).refined(),
            )
        return DiagnosticCheckResult(
            BoundedProtocolList.create(emptyList<io.github.amichne.kast.protocol.contract.DiagnosticDocument>())
                .refined(),
            progress,
        )
    }

    private fun <T> Refinement<T, *>.refined(): T =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Invalid fixture: $failure")
        }
}
