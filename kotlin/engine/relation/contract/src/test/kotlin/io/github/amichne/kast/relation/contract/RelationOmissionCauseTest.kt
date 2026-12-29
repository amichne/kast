package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.LibraryName
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RelationOmissionCauseTest {
    @Test
    fun `an incomplete provider keeps the convention gap that qualified it`() {
        val cause = RelationOmissionCause.ConventionSearch(ConventionSearchGap.CompiledDeclaration)

        val evidence = observed(RelationLimitation.PROVIDER_INCOMPLETE, cause) as Refinement.Refined

        assertEquals(cause, evidence.value.cause)
        assertEquals(RelationRemediation.REPAIR_PROVIDER, evidence.value.remediation)
    }

    @Test
    fun `a convention cause cannot explain a reason other than an incomplete provider`() {
        val cause = RelationOmissionCause.ConventionSearch(ConventionSearchGap.CompiledDeclaration)

        val rejected = observed(RelationLimitation.UNRESOLVED_TARGET, cause)

        assertEquals(
            Refinement.Rejected(RelationOmissionEvidenceFailure.INCONSISTENT_CAUSE),
            rejected,
        )
    }

    @Test
    fun `an unreadable library explains an incomplete provider and no other reason`() {
        val cause =
            RelationOmissionCause.UnreadableLibrary(
                implementationRoot(WorkspaceSourceRootKind.PRODUCTION).module,
                LibraryName.parse("acme.jar").flowRefined(),
            )

        assertEquals(cause, observed(RelationLimitation.PROVIDER_INCOMPLETE, cause).flowRefined().cause)
        assertEquals(
            Refinement.Rejected(RelationOmissionEvidenceFailure.INCONSISTENT_CAUSE),
            observed(RelationLimitation.UNRESOLVED_TARGET, cause),
        )
    }

    @Test
    fun `an omission without provider attribution names no construct`() {
        val evidence =
            RelationOmissionEvidence.unmeasured(
                RelationProviderKind.INTELLIJ_REFERENCES_V2,
                RelationLimitation.PROVIDER_INCOMPLETE,
            )

        assertEquals(RelationOmissionCause.Unattributed, evidence.cause)
    }

    private fun observed(reason: RelationLimitation, cause: RelationOmissionCause) =
        RelationOmissionEvidence.fromObservedPage(
            RelationProviderKind.INTELLIJ_REFERENCES_V2,
            reason,
            RelationOmissionMeasurement.UnmeasuredOnPage,
            RelationOmissionSamples.Empty,
            cause,
        )
}
