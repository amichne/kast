package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ConventionSearchGapDocument
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCompletionCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionLimitationsDocument
import io.github.amichne.kast.protocol.contract.QueryInvocationStop
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRelationOmissionDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.QueryTerminalReasonDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionLocationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionMeasurementDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.RelationProviderDocument
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** A refusal before the read keeps each gap on the wire and names the field that the next request sets. */
class QueryRefusedCompletionWireTest {
    private val rejection =
        QueryRunRejection.CompletionUnproven(
            QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
            QueryCompletionCauseDocument.OmittedEvidence,
            QueryCompletionCoverageDocument.Qualified(
                ProtocolOffset.parse(0).value(),
                QueryCompletionLimitationsDocument.from(listOf(QueryLimitationDocument.RELATION_INCOMPLETE)).value(),
                QueryQualifiedProgressDocument.TerminalIncomplete(
                    QueryTerminalReasonDocument.COMPLETENESS_KNOWN_PARTIAL
                ),
            ),
            QueryInvocationStop.TERMINAL_INCOMPLETE,
            QueryCompletionEvidenceDocument.Refused(BoundedProtocolList.create(listOf(conventionGap())).value()),
        )

    @Test
    fun `a refusal survives the wire with its gaps`() {
        val encoded =
            CanonicalQuerySerializers.rejection.encode(rejection, WireValueRole.REJECTION) as WireValueEncoding.Encoded
        assertEquals(
            rejection,
            (CanonicalQuerySerializers.rejection.decode(encoded.value, WireValueRole.REJECTION) as WireDecoding.Decoded)
                .value,
        )
        // A refusal names the gap that caused it, so a refusal without one cannot be built.
        assertThrows(IllegalArgumentException::class.java) {
            val _ =
                QueryCompletionEvidenceDocument.Refused(
                    BoundedProtocolList.create(emptyList<QueryRelationOmissionDocument>()).value()
                )
        }
    }

    @Test
    fun `the public refusal says no row was read, names the cause and names the next request`() {
        val projected =
            CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(rejection))
                as ProjectedOperationOutcome.Rejected
        for (detail in ToolOutputDetail.entries) {
            val document = Json.parseToJsonElement(projected.document.present(detail).value).jsonObject
            assertEquals("RERUN_ACCEPTING_PARTIAL", document.getValue("next_action").jsonPrimitive.content)
            val completion = document.getValue("rejection").jsonObject.getValue("detail").jsonObject
            val header = completion.getValue("header").jsonObject
            assertEquals(
                "NOT_READ",
                header.getValue("confirmed_rows").jsonObject.getValue("type").jsonPrimitive.content,
            )
            assertEquals("NOT_PROVEN", header.getValue("absence").jsonPrimitive.content)
            val evidence = completion.getValue("evidence").jsonObject
            assertEquals("REFUSED", evidence.getValue("type").jsonPrimitive.content)
            assertEquals(
                "PARTIAL",
                evidence.getValue("rerun_with").jsonObject.getValue("accepted_completeness").jsonPrimitive.content,
            )
            val cause = (evidence.getValue("omissions") as JsonArray).single().causeOf()
            assertEquals("CONVENTION_SEARCH", cause.getValue("type").jsonPrimitive.content)
        }
    }

    private fun JsonElement.causeOf(): JsonObject =
        jsonObject.getValue("evidence").jsonObject.getValue("cause").jsonObject

    private fun conventionGap() =
        QueryRelationOmissionDocument(
            QueryReferenceDocument.ExactSymbol(ProtocolText.parse("exact:v2:opaque").value()),
            RelationKindDocument.REFERENCES,
            RelationOmissionDocument.create(
                    RelationProviderDocument.INTELLIJ_REFERENCES_V2,
                    RelationLimitationDocument.PROVIDER_INCOMPLETE,
                    RelationOmissionMeasurementDocument.UnmeasuredOnPage,
                    RelationOmissionSamplesDocument.complete(
                            BoundedProtocolList.create(emptyList<RelationOmissionLocationDocument>()).value()
                        )
                        .value(),
                    RelationOmissionCauseDocument.ConventionSearch(ConventionSearchGapDocument.CompiledDeclaration),
                )
                .value(),
        )
}

private fun <Value, Failure> Refinement<Value, Failure>.value(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error(failure.toString())
    }
