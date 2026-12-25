package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ConventionSearchGapDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationOmissionCause
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence
import io.github.amichne.kast.relation.contract.RelationOmissionMeasurement
import io.github.amichne.kast.relation.contract.RelationOmissionSamples
import io.github.amichne.kast.relation.contract.RelationProviderKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CanonicalRelationOmissionsTest {
    @Test
    fun `the protocol omission keeps a convention gap and an unattributed cause`() {
        val compiled =
            RelationOmissionCause.ConventionSearch(ConventionSearchGap.CompiledDeclaration)

        assertEquals(
            RelationOmissionCauseDocument.ConventionSearch(
                ConventionSearchGapDocument.CompiledDeclaration
            ),
            checkNotNull(incomplete(compiled).protocolDocument()).cause,
        )
        assertEquals(
            RelationOmissionCauseDocument.Unattributed,
            checkNotNull(incomplete(RelationOmissionCause.Unattributed).protocolDocument()).cause,
        )
    }

    private fun incomplete(cause: RelationOmissionCause): RelationOmissionEvidence =
        (RelationOmissionEvidence.fromObservedPage(
                RelationProviderKind.INTELLIJ_REFERENCES_V2,
                RelationLimitation.PROVIDER_INCOMPLETE,
                RelationOmissionMeasurement.UnmeasuredOnPage,
                RelationOmissionSamples.Empty,
                cause,
            ) as Refinement.Refined)
            .value
}
