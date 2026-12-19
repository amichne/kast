package io.github.amichne.kast.cli.projection

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.*
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeRecoverRejection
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
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import io.github.amichne.kast.protocol.wire.presentation.changeRecoverCliProjector
import io.github.amichne.kast.protocol.wire.presentation.diagnosticCheckCliProjector
import io.github.amichne.kast.protocol.wire.presentation.queryRunCliProjector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GeneratedCliProjectionTest {
    @Test
    fun `completed empty query reports exhausted scope`() {
        val result = QueryRunResult(fixtureQueryQuestion(), bounded(emptyList()), bounded(emptyList()))
        val outcome = OperationOutcome.Complete(evidence(CanonicalOperation.QUERY_RUN, result))
        val projected = queryRunCliProjector.project(outcome) as ProjectedOperationOutcome.Complete
        val document = Json.parseToJsonElement(projected.document.value).jsonObject
        assertTrue(document.getValue("items").jsonArray.isEmpty())
        assertTrue(document.getValue("coverage").jsonObject.getValue("exhaustive").jsonPrimitive.boolean)
    }

    @Test
    fun `symbol ref output is derived from the same exact token without changing overload identity`() {
        val tokens = listOf("exact:v3:first-overload", "exact:v3:second-overload")
        val result =
            QueryRunResult(
                fixtureQueryQuestion(),
                bounded(
                    tokens.map { token ->
                        QueryResultItemDocument.ExactSymbol(
                            QueryReferenceDocument.ExactSymbol(text(token)),
                            SymbolKindDocument.FUNCTION,
                            text("overloaded"),
                            null,
                            null,
                            bounded(emptyList()),
                            (io.github.amichne.kast.protocol.contract.SymbolIdDocument.parse("sym:" + "A".repeat(43))
                                    as Refinement.Refined)
                                .value,
                        )
                    }
                ),
                bounded(emptyList()),
            )
        val projected =
            queryRunCliProjector.project(OperationOutcome.Complete(evidence(CanonicalOperation.QUERY_RUN, result)))
                as ProjectedOperationOutcome.Complete
        val items = Json.parseToJsonElement(projected.document.value).jsonObject.getValue("items").jsonArray
        assertEquals(2, items.size)
        items.zip(tokens).forEach { (item, token) ->
            assertEquals(kotlinx.serialization.json.JsonPrimitive(token), item.jsonObject.getValue("ref"))
            assertTrue("symbol_ref" !in item.jsonObject)
            assertTrue("symbol_id" !in item.jsonObject)
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `generated qualified documents append qualification after payload`() {
        val diagnosticsProjected =
            diagnosticCheckCliProjector.project(
                OperationOutcome.Qualified(
                    evidence(
                        CanonicalOperation.DIAGNOSTIC_CHECK,
                        DiagnosticCheckResult(
                            bounded(
                                listOf(
                                    DiagnosticDocument(
                                        severity = DiagnosticSeverityDocument.WARNING,
                                        code = text("UNUSED_SYMBOL"),
                                        message = text("warning"),
                                        location =
                                            DiagnosticLocationDocument(
                                                candidateSelector = text("candidate:diagnostic"),
                                                file = text("src/A.kt"),
                                                range =
                                                    DiagnosticRangeDocument.create(
                                                            offset(4),
                                                            offset(4),
                                                        )
                                                        .refined(),
                                            ),
                                    )
                                )
                            )
                        ),
                    ),
                    diagnosticCoverageQualification(),
                )
            ) as ProjectedOperationOutcome.Qualified

        val diagnosticsDocument = Json.parseToJsonElement(diagnosticsProjected.document.value).jsonObject
        assertEquals("diagnostic.check", diagnosticsDocument.getValue("operation").jsonPrimitive.content)
        assertEquals("PARTIAL", diagnosticsDocument.getValue("status").jsonPrimitive.content)
        assertEquals("IDE_FILE_DIAGNOSTICS", diagnosticsDocument.getValue("analysis_kind").jsonPrimitive.content)
        assertEquals(1, diagnosticsDocument.getValue("diagnostics").jsonArray.size)
        assertEquals(
            "INDEXING",
            diagnosticsDocument
                .getValue("qualification")
                .jsonObject
                .getValue("limitations")
                .jsonArray
                .single()
                .jsonObject
                .getValue("reason")
                .jsonPrimitive
                .content,
        )
    }

    @Test
    fun `qualified diagnostic output retains structured proof`() {
        val diagnostics =
            diagnosticCheckCliProjector.project(
                OperationOutcome.Qualified(
                    evidence(CanonicalOperation.DIAGNOSTIC_CHECK, DiagnosticCheckResult(bounded(emptyList()))),
                    diagnosticResultLimitQualification(),
                )
            ) as ProjectedOperationOutcome.Qualified
        val qualification = diagnostics.qualification().jsonObject
        assertEquals(
            setOf("known_diagnostic_count", "result_limit_reached", "analyzed_files", "limitations"),
            qualification.keys,
        )
        assertEquals("0", qualification.getValue("known_diagnostic_count").jsonPrimitive.content)
        assertEquals("true", qualification.getValue("result_limit_reached").jsonPrimitive.content)
        assertEquals(
            listOf("src/A.kt"),
            qualification.getValue("analyzed_files").jsonArray.map { it.jsonPrimitive.content },
        )
        assertTrue(qualification.getValue("limitations").jsonArray.isEmpty())
    }

    @Test
    fun `generated rejection serializer retains operation-specific reason`() {
        val projected =
            changeRecoverCliProjector.project(OperationOutcome.Rejected(ChangeRecoverRejection.JOURNAL_UNAVAILABLE))
                as ProjectedOperationOutcome.Rejected

        assertEquals(
            "{\"operation\":\"change.recover\",\"status\":\"REJECTED\"," + "\"reason\":\"JOURNAL_UNAVAILABLE\"}",
            projected.document.value,
        )
    }

    private fun text(raw: String): ProtocolText = ProtocolText.parse(raw).refined()

    private fun offset(raw: Int): ProtocolOffset = ProtocolOffset.parse(raw).refined()

    private fun range(start: Int, end: Int): SourceRangeDocument =
        SourceRangeDocument.create(offset(start), offset(end)).refined()

    private fun <Value> bounded(values: List<Value>): BoundedProtocolList<Value> =
        BoundedProtocolList.create(values).refined()

    private fun <Value> evidence(
        operation: CanonicalOperation,
        value: Value,
    ): EvidenceEnvelope<Value> =
        EvidenceEnvelope(
            operation.id,
            readTestGeneration(1).refined(),
            value,
        )

    private fun diagnosticCoverageQualification(): DiagnosticCheckQualification =
        DiagnosticCheckQualification.create(
                DiagnosticKnownCountDocument.parse(1).refined(),
                resultLimitReached = false,
                analyzedFiles = emptyList(),
                limitations =
                    listOf(
                        DiagnosticLimitationDocument(
                            text("src/A.kt"),
                            DiagnosticLimitationReasonDocument.INDEXING,
                        )
                    ),
            )
            .refined()

    private fun diagnosticResultLimitQualification(): DiagnosticCheckQualification =
        DiagnosticCheckQualification.create(
                DiagnosticKnownCountDocument.parse(0).refined(),
                resultLimitReached = true,
                analyzedFiles = listOf(text("src/A.kt")),
                limitations = emptyList(),
            )
            .refined()

    private fun ProjectedOperationOutcome.Qualified.qualification() =
        Json.parseToJsonElement(document.value).jsonObject.getValue("qualification")

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }
}

private fun fixtureQueryQuestion(): io.github.amichne.kast.protocol.contract.QueryQuestionDocument {
    fun <Value, Failure> fixtureValue(value: io.github.amichne.kast.kernel.Refinement<Value, Failure>): Value =
        when (value) {
            is io.github.amichne.kast.kernel.Refinement.Refined -> value.value
            is io.github.amichne.kast.kernel.Refinement.Rejected -> error("Invalid question fixture: ${value.failure}")
        }
    return io.github.amichne.kast.protocol.contract.QueryQuestionDocument(
        io.github.amichne.kast.protocol.contract.QueryFromDocument.Location(
            fixtureValue(io.github.amichne.kast.protocol.contract.ProtocolText.parse("Fixture.kt")),
            fixtureValue(io.github.amichne.kast.protocol.contract.ProtocolOffset.parse(0)),
        ),
        fixtureValue(io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(emptyList())),
        io.github.amichne.kast.protocol.contract.QueryOutputDocument.Symbols(
            fixtureValue(
                io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(
                    listOf(io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument.NAME)
                )
            )
        ),
    )
}
