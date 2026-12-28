package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallReplacementChangeDocument
import io.github.amichne.kast.protocol.contract.CallReplacementDetailDocument
import io.github.amichne.kast.protocol.contract.CallReplacementNameDocument
import io.github.amichne.kast.protocol.contract.CallReplacementNameKindDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlacementDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import io.github.amichne.kast.protocol.contract.CallReplacementReadFailureDocument
import io.github.amichne.kast.protocol.contract.CallReplacementReasonDocument
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeProblemDocument
import io.github.amichne.kast.protocol.contract.CallReplacementResidueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementSiteDocument
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.DeclarationKeyCandidateDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.PresentedWorkspaceRoot
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryOmissionSampleDocument
import io.github.amichne.kast.protocol.contract.QueryOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.QueryUnimportedSourceRootsDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RuleWaiverTerms
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.contract.UnsupportedDeclarationShapeDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalCallReplacementPlanCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** The expected documents are written by hand in `call-replacement-plan/NAME.expected.json`. */
class CallReplacementPlanCliDocumentTest {
    private val root = PresentedWorkspaceRoot.fromCanonical("/workspace")
    private val old = key("v1:function:legacy.legacyFetch:(kotlin.String,kotlin.String?)")

    @Test
    fun `a plan gives each count and each site with a file below the workspace`() {
        val projected = CanonicalCallReplacementPlanCliDocuments.project(OperationOutcome.Complete(envelope(plan())))
        val document =
            assertInstanceOf(ProjectedOperationOutcome.Complete::class.java, projected).document.relativeTo(root)

        for (detail in ToolOutputDetail.entries) assertEquals(
            expected("complete"),
            Json.parseToJsonElement(document.present(detail).value),
            detail.name,
        )
    }

    @Test
    fun `each rejection keeps its typed cause`() {
        val documents =
            rejections().map { rejection ->
                val projected = CanonicalCallReplacementPlanCliDocuments.project(OperationOutcome.Rejected(rejection))
                Json.parseToJsonElement(
                        assertInstanceOf(ProjectedOperationOutcome.Rejected::class.java, projected)
                            .document
                            .relativeTo(root)
                            .value
                    )
                    .jsonObject
            }

        for (document in documents) {
            assertEquals(JsonPrimitive("call-replacement.plan"), document["operation"])
            assertEquals(JsonPrimitive("REJECTED"), document["status"])
        }
        assertEquals(expected("rejections").jsonArray.toList(), documents.map { it.getValue("cause") })
    }

    private fun plan(): CallReplacementPlanResult =
        CallReplacementPlanResult.of(
            summary = text("4 selected = 1 changed + 3 residue"),
            changes =
                list(
                    CallReplacementChangeDocument(
                        site = site(file = "src/App.kt", line = 4, start = 60, end = 83),
                        before = text("legacyFetch(\"a\", null)"),
                        after = text("api.fetch(api.FetchKey(\"a\"))"),
                        placement = CallReplacementPlacementDocument.OUTER,
                    )
                ),
            unchanged =
                list(
                    CallReplacementResidueDocument(
                        site = site(file = "src/App.kt", line = 5, start = 90, end = 112),
                        text = text("legacyFetch(\"b\", \"c\")"),
                        reason = CallReplacementReasonDocument.PRECONDITION_FALSE,
                        detail = CallReplacementDetailDocument.ARGUMENT_NOT_NULL_LITERAL,
                    ),
                    CallReplacementResidueDocument(
                        site = site(file = "build/generated/Made.kt", line = 1, start = 10, end = 33),
                        text = text("legacyFetch(\"d\", null)"),
                        reason = CallReplacementReasonDocument.GENERATED_SOURCE,
                        detail = CallReplacementDetailDocument.GENERATED_SOURCE_ROOT,
                    ),
                    CallReplacementResidueDocument(
                        site = site(file = "src/Batch.kt", line = 2, start = 20, end = 41),
                        text = text("legacyFetch(\"e\", null)"),
                        reason = CallReplacementReasonDocument.WAIVED,
                        detail = CallReplacementDetailDocument.RULE_WAIVER,
                        waiver = RuleWaiverTerms("team-orders", "The batch needs the old function.", "2027-03-31"),
                    ),
                ),
            nameOnly =
                list(
                    CallReplacementNameDocument(
                        CallReplacementNameKindDocument.IMPORT,
                        text("/workspace/src/App.kt"),
                        offset(7),
                    )
                ),
        )

    private fun rejections(): List<CallReplacementPlanRejection> =
        listOf(
            CallReplacementPlanRejection.Recipe(
                CallReplacementRecipeProblemDocument.ARGUMENT_DROPPED,
                old,
                text("fallback"),
            ),
            CallReplacementPlanRejection.Recipe(CallReplacementRecipeProblemDocument.SAME_FUNCTION, old),
            CallReplacementPlanRejection.DeclarationKey(
                key = old,
                reason = DeclarationKeyRejectionReason.AMBIGUOUS,
                candidates = list(DeclarationKeyCandidateDocument(old, text("/workspace/src/Legacy.kt"), offset(16))),
                omittedCandidates = 1,
            ),
            CallReplacementPlanRejection.DeclarationUnsupported(old, UnsupportedDeclarationShapeDocument.EXTENSION),
            CallReplacementPlanRejection.SelectionIncomplete(list(RelationLimitationDocument.RESULT_LIMIT_REACHED)),
            CallReplacementPlanRejection.SelectionIncomplete(
                list(RelationLimitationDocument.UNRESOLVED_TARGET),
                QueryOmissionSamplesDocument.of(
                    listOf(
                        QueryOmissionSampleDocument(
                            file = text("/workspace/src/App.kt"),
                            start = offset(90),
                            end = offset(103),
                            reason = RelationLimitationDocument.UNRESOLVED_TARGET,
                        )
                    ),
                    unsampled = 0L,
                ),
            ),
            CallReplacementPlanRejection.SourceRootsNotImported(
                QueryUnimportedSourceRootsDocument.of("/workspace", listOf("app/src/main/kotlin")).refined()
            ),
            CallReplacementPlanRejection.Read(CallReplacementReadFailureDocument.WORKSPACE_CHANGED),
        )

    private fun envelope(result: CallReplacementPlanResult) =
        EvidenceEnvelope(
            CanonicalOperation.CALL_REPLACEMENT_PLAN.id,
            EvidenceBasis.Published(readTestGeneration(1).refined()),
            result,
        )

    private fun expected(name: String): JsonElement =
        Json.parseToJsonElement(
            checkNotNull(javaClass.getResource("/call-replacement-plan/$name.expected.json")).readText()
        )

    private fun site(file: String, line: Int, start: Int, end: Int) =
        CallReplacementSiteDocument(
            file = text("/workspace/$file"),
            line = line,
            start = offset(start),
            end = offset(end),
        )

    private fun offset(value: Int) = ProtocolOffset.parse(value).refined()

    private fun key(raw: String) = DeclarationKeyDocument.parse(raw).refined()

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <Value> list(vararg values: Value) = BoundedProtocolList.create(values.toList()).refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }
}
