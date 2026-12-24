package io.github.amichne.kast.change.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class DiagnosticOnlyPlanCodecTest {
    @Test
    fun `a plan without a list of target uses is stored as version three and keeps its identity`() {
        val plan = detachedLivePlan(FixtureTargetUses.ABSENT)
        val encoded = LiveAddDeclarationPlanCodec.encode(plan)
        val serializer = LiveAddDeclarationPlanDocument.serializer(LiveVerificationScopeDocument.serializer())
        val document = Json.decodeFromString(serializer, encoded)
        assertEquals(3, document.schemaVersion)
        assertEquals(emptyList<DurableAddDeclarationRelationEvidence>(), document.evidence.relations)
        assertEquals(emptyList<ChangePlanningEvidenceProjection>(), document.evidence.traversals)
        assertEquals(1, document.evidence.diagnostics.size)
        val decoded = LiveAddDeclarationPlanCodec.decode(encoded).refined()
        assertEquals(plan.planId, decoded.planId)
        assertEquals(encoded, LiveAddDeclarationPlanCodec.encode(decoded))
        val withoutDiagnostics =
            Json.encodeToString(
                serializer,
                document.copy(evidence = document.evidence.copy(diagnostics = emptyList())),
            )
        assertEquals(
            LiveAddDeclarationPlanDecodeFailure.EVIDENCE_INCOMPLETE,
            assertInstanceOf<Refinement.Rejected<LiveAddDeclarationPlanDecodeFailure>>(
                    LiveAddDeclarationPlanCodec.decode(withoutDiagnostics)
                )
                .failure,
        )
    }
}

private fun <T, F> Refinement<T, F>.refined(): T = assertInstanceOf<Refinement.Refined<T>>(this).value
