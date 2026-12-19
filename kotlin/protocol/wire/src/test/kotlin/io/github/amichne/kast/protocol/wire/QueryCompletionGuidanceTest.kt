package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.ImpactRequiredObligationDocument
import io.github.amichne.kast.protocol.contract.ImpactWitnessSectionDocument
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCompletionCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionLimitationsDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionRetentionFailure
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryImpactRequiredObligationsDocument
import io.github.amichne.kast.protocol.contract.QueryImpactStopCountDocument
import io.github.amichne.kast.protocol.contract.QueryImpactStopDocument
import io.github.amichne.kast.protocol.contract.QueryInvestigationCompletionFailureDocument
import io.github.amichne.kast.protocol.contract.QueryInvocationStop
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.QueryTerminalReasonDocument
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class QueryCompletionGuidanceTest {
    @Test
    fun `retained evidence explains incomplete proof and preserves the next request for every output`() {
        val reference = QueryResultReference.parse("result:v1:00000000-0000-0000-0000-000000000001").value()
        for (output in
            listOf(
                QueryOutputDocument.Symbols(BoundedProtocolList.create(listOf(QuerySymbolFieldDocument.NAME)).value()),
                QueryOutputDocument.TraversalRecords,
                QueryOutputDocument.ValuePaths,
                QueryOutputDocument.ImpactWitness(ImpactWitnessSectionDocument.FINDINGS),
            )) {
            val rejection =
                QueryRunRejection.CompletionUnproven(
                    QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
                    QueryCompletionCauseDocument.IncompleteExecution,
                    QueryCompletionCoverageDocument.Complete,
                    QueryInvocationStop.WORK_LIMIT_REACHED,
                    QueryCompletionEvidenceDocument.Retained(
                        reference,
                        BoundedProtocolList.create<QueryResultItemDocument>(emptyList()).value(),
                        ProtocolOffset.parse(0).value(),
                        question(output),
                    ),
                )
            val projected =
                CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(rejection))
                    as ProjectedOperationOutcome.Rejected
            for (detail in ToolOutputDetail.entries) {
                val document = Json.parseToJsonElement(projected.document.present(detail).value).jsonObject
                assertEquals("REJECTED", document.getValue("status").jsonPrimitive.content)
                val completion = document.getValue("rejection").jsonObject.getValue("detail").jsonObject
                assertEquals(
                    "The query reached its work limit before completion. " +
                        "This does not establish that the requested data is absent.",
                    completion.getValue("explanation").jsonPrimitive.content,
                )
                val evidence = completion.getValue("evidence").jsonObject
                assertEquals(
                    "Retained output is available. " +
                        "Use next_query to read it without another semantic read. " +
                        "Report these rows as an incomplete answer. " +
                        "Inspect omission_samples in the original evidence summary for where rows can be missing.",
                    evidence.getValue("instruction").jsonPrimitive.content,
                )
                val next = evidence.getValue("next_query").jsonObject.getValue("request").jsonObject
                assertEquals("READ_RESULT", next.getValue("type").jsonPrimitive.content)
                assertEquals(reference.value, next.getValue("result").jsonPrimitive.content)
                assertFalse(evidence.containsKey("continuation"))
            }
        }
    }

    @Test
    fun `an unproven read with retained rows directs a read and one without them reports the failure`() {
        val reference = QueryResultReference.parse("result:v1:00000000-0000-0000-0000-000000000002").value()
        val symbols =
            QueryOutputDocument.Symbols(BoundedProtocolList.create(listOf(QuerySymbolFieldDocument.NAME)).value())
        val retained =
            QueryCompletionEvidenceDocument.Retained(
                reference,
                BoundedProtocolList.create<QueryResultItemDocument>(emptyList()).value(),
                ProtocolOffset.parse(0).value(),
                question(symbols),
            )
        val unavailable = QueryCompletionEvidenceDocument.Unavailable(QueryCompletionRetentionFailure.UNAVAILABLE)
        val expected = mapOf(retained to "READ_RETAINED_RESULT", unavailable to "REPORT_FAILURE")
        for ((evidence, action) in expected) {
            val rejection =
                QueryRunRejection.CompletionUnproven(
                    QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
                    QueryCompletionCauseDocument.OmittedEvidence,
                    QueryCompletionCoverageDocument.Complete,
                    QueryInvocationStop.TERMINAL_INCOMPLETE,
                    evidence,
                )
            val projected =
                CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(rejection))
                    as ProjectedOperationOutcome.Rejected
            val document = Json.parseToJsonElement(projected.document.value).jsonObject
            assertEquals(action, document.getValue("next_action").jsonPrimitive.content, evidence.toString())
        }
    }

    @Test
    fun `the header gives the stop, the coverage and the confirmed rows, and says absence is not proven`() {
        val reference = QueryResultReference.parse("result:v1:00000000-0000-0000-0000-000000000004").value()
        val cases =
            listOf(
                Triple(
                    partialCoverage(),
                    QueryCompletionEvidenceDocument.Retained(
                        reference,
                        BoundedProtocolList.create<QueryResultItemDocument>(emptyList()).value(),
                        ProtocolOffset.parse(7).value(),
                        question(QueryOutputDocument.TraversalRecords),
                    ),
                    "Stopped: WORK_LIMIT_REACHED. Coverage: PARTIAL. Confirmed rows: 7. Absence is not proven.",
                ),
                Triple(
                    QueryCompletionCoverageDocument.Complete,
                    QueryCompletionEvidenceDocument.Unavailable(QueryCompletionRetentionFailure.UNAVAILABLE),
                    "Stopped: WORK_LIMIT_REACHED. Coverage: COMPLETE. Confirmed rows: none retained. " +
                        "Absence is not proven.",
                ),
            )
        for ((coverage, evidence, text) in cases) {
            val detail = workLimitRejectionDetail(coverage, evidence)
            assertEquals("header", detail.keys.first())
            val header = detail.getValue("header").jsonObject
            assertEquals(setOf("stop", "coverage", "confirmed_rows", "absence", "text"), header.keys)
            assertEquals("WORK_LIMIT_REACHED", header.getValue("stop").jsonPrimitive.content)
            assertEquals("NOT_PROVEN", header.getValue("absence").jsonPrimitive.content)
            assertEquals(text, header.getValue("text").jsonPrimitive.content)
        }
    }

    private fun partialCoverage(): QueryCompletionCoverageDocument =
        QueryCompletionCoverageDocument.Qualified(
            ProtocolOffset.parse(7).value(),
            QueryCompletionLimitationsDocument.from(listOf(QueryLimitationDocument.entries.first())).value(),
            QueryQualifiedProgressDocument.TerminalIncomplete(QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE),
        )

    /** The CLI rejection detail of an unproven read that stopped at its work limit. */
    private fun workLimitRejectionDetail(
        coverage: QueryCompletionCoverageDocument,
        evidence: QueryCompletionEvidenceDocument,
    ): JsonObject {
        val rejection =
            QueryRunRejection.CompletionUnproven(
                QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
                QueryCompletionCauseDocument.IncompleteExecution,
                coverage,
                QueryInvocationStop.WORK_LIMIT_REACHED,
                evidence,
            )
        val projected =
            CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(rejection))
                as ProjectedOperationOutcome.Rejected
        return Json.parseToJsonElement(projected.document.value)
            .jsonObject
            .getValue("rejection")
            .jsonObject
            .getValue("detail")
            .jsonObject
    }

    @Test
    fun `unavailable retention never promises recoverable rows`() {
        val rejection =
            QueryRunRejection.CompletionUnproven(
                QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
                QueryCompletionCauseDocument.RetentionUnavailable(QueryCompletionRetentionFailure.CAPACITY_EXCEEDED),
                QueryCompletionCoverageDocument.Complete,
                QueryInvocationStop.RETENTION_FAILED,
                QueryCompletionEvidenceDocument.Unavailable(QueryCompletionRetentionFailure.CAPACITY_EXCEEDED),
            )
        val projected =
            CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(rejection))
                as ProjectedOperationOutcome.Rejected
        val document = Json.parseToJsonElement(projected.document.value).jsonObject
        val detail = document.getValue("rejection").jsonObject.getValue("detail").jsonObject
        assertEquals(
            "The query did not retain its output. " + "This does not establish that the requested data is absent.",
            detail.getValue("explanation").jsonPrimitive.content,
        )
        val evidence = detail.getValue("evidence").jsonObject
        assertEquals(
            "No retained result is available. " +
                "Inspect cause and the original coverage before you select a new query. " +
                "Do not retry the same request automatically.",
            evidence.getValue("instruction").jsonPrimitive.content,
        )
        assertFalse(evidence.containsKey("next_query"))
        assertEquals("CAPACITY_EXCEEDED", evidence.getValue("cause").jsonPrimitive.content)
    }

    @Test
    fun `native flow proof failure preserves its obligation instead of claiming a resource limit`() {
        val projected =
            CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(unresolvedNativeFlow()))
                as ProjectedOperationOutcome.Rejected
        val detail =
            Json.parseToJsonElement(projected.document.value)
                .jsonObject
                .getValue("rejection")
                .jsonObject
                .getValue("detail")
                .jsonObject
        assertEquals(
            "The value investigation has an unresolved proof obligation. " +
                "Inspect investigation_failure before you change resource limits. " +
                "This does not establish that the requested data is absent.",
            detail.getValue("explanation").jsonPrimitive.content,
        )
        val cause = detail.getValue("cause").jsonObject
        assertEquals("INVESTIGATION_UNPROVEN", cause.getValue("type").jsonPrimitive.content)
        val original = cause.getValue("investigation_failure").jsonObject
        assertEquals("REQUIRED_OBLIGATIONS_UNRESOLVED", original.getValue("type").jsonPrimitive.content)
        assertEquals(listOf("NATIVE_FLOW"), original.getValue("required").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(
            Json.parseToJsonElement(
                checkNotNull(javaClass.getResource("/impact-stop-guidance.expected.json")).readText()
            ),
            original.getValue("stops"),
        )
    }

    /** A run whose investigation stops once at an external call that leaves native flow unresolved. */
    private fun unresolvedNativeFlow(): QueryRunRejection =
        QueryRunRejection.CompletionUnproven(
            QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
            QueryCompletionCauseDocument.InvestigationUnproven(
                QueryInvestigationCompletionFailureDocument.ObligationsUnresolved(
                    QueryImpactRequiredObligationsDocument.from(listOf(ImpactRequiredObligationDocument.NATIVE_FLOW))
                        .value(),
                    BoundedProtocolList.create(
                            listOf(
                                QueryImpactStopCountDocument(
                                    QueryImpactStopDocument.UnresolvedFlow(ImpactFlowUnsupportedDocument.EXTERNAL_CALL),
                                    1,
                                )
                            )
                        )
                        .value(),
                )
            ),
            QueryCompletionCoverageDocument.Complete,
            QueryInvocationStop.TERMINAL_INCOMPLETE,
            QueryCompletionEvidenceDocument.Unavailable(QueryCompletionRetentionFailure.CAPACITY_EXCEEDED),
        )

    private fun question(output: QueryOutputDocument): QueryQuestionDocument =
        QueryQuestionDocument(
            QueryFromDocument.Location(
                ProtocolText.parse("Fixture.kt").value(),
                ProtocolOffset.parse(0).value(),
            ),
            BoundedProtocolList.create<QueryStepDocument>(emptyList()).value(),
            output,
        )

    private fun <V, F> Refinement<V, F>.value(): V =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Invalid fixture: $failure")
        }
}
