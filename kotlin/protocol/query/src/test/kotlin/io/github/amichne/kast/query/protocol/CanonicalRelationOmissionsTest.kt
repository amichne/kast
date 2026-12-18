package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ConventionLinkLocationDocument
import io.github.amichne.kast.protocol.contract.ConventionSearchGapDocument
import io.github.amichne.kast.protocol.contract.ConventionTypeLinkRoleDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionLocationDocument
import io.github.amichne.kast.protocol.contract.UnsearchableConventionRoleDocument
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.ConventionTypeLinkRole
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationOmissionCause
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence
import io.github.amichne.kast.relation.contract.RelationOmissionMeasurement
import io.github.amichne.kast.relation.contract.RelationOmissionSample
import io.github.amichne.kast.relation.contract.RelationOmissionSamples
import io.github.amichne.kast.relation.contract.RelationProviderKind
import io.github.amichne.kast.relation.contract.UnsearchableConventionRole
import io.github.amichne.kast.symbol.contract.CanonicalWorkspaceFilePath
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CanonicalRelationOmissionsTest {
    @Test
    fun `the protocol omission keeps the convention type link and its declaration location`() {
        val cause =
            RelationOmissionCause.ConventionSearch(
                ConventionSearchGap.TypeLink(ConventionTypeLinkRole.GET_VALUE, RelationOmissionSample.Located(link()))
            )

        val document = checkNotNull(incomplete(cause).protocolDocument())

        val location = document.cause.typeLinkLocation()
        assertEquals("/workspace/src/lens/path.kt", location.file.value)
        assertEquals(2410 to 2418, location.range.startInclusive.value to location.range.endExclusive.value)
        assertEquals(
            ConventionTypeLinkRoleDocument.GET_VALUE,
            ((document.cause as RelationOmissionCauseDocument.ConventionSearch).gap
                    as ConventionSearchGapDocument.TypeLink)
                .role,
        )
    }

    @Test
    fun `the protocol omission keeps the role that has no native provider and an unattributed cause`() {
        val noProvider =
            RelationOmissionCause.ConventionSearch(ConventionSearchGap.NoProvider(UnsearchableConventionRole.SET))

        assertEquals(
            RelationOmissionCauseDocument.ConventionSearch(
                ConventionSearchGapDocument.NoProvider(UnsearchableConventionRoleDocument.SET)
            ),
            checkNotNull(incomplete(noProvider).protocolDocument()).cause,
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

    private fun RelationOmissionCauseDocument.typeLinkLocation(): RelationOmissionLocationDocument =
        (((this as RelationOmissionCauseDocument.ConventionSearch).gap as ConventionSearchGapDocument.TypeLink).location
                as ConventionLinkLocationDocument.Located)
            .location

    private fun link(): RelationOccurrence {
        val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
        val file =
            SymbolDiscoveryFileIdentity.Workspace(
                (CanonicalWorkspaceFilePath.fromCanonicalPath(root, Path.of("/workspace/src/lens/path.kt"))
                        as Refinement.Refined)
                    .value
            )
        return (RelationOccurrence.fromBoundary(file, 2410, 2418) as Refinement.Refined).value
    }
}
