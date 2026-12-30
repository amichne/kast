package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ConventionSearchGapDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationOmissionCause
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence
import io.github.amichne.kast.relation.contract.RelationOmissionMeasurement
import io.github.amichne.kast.relation.contract.RelationOmissionSamples
import io.github.amichne.kast.relation.contract.RelationProviderKind
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.LibraryName
import io.github.amichne.kast.workspace.contract.WorkspaceModuleIdentity
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class CanonicalRelationOmissionsTest {
    @Test
    fun `the protocol omission keeps a convention gap and an unattributed cause`() {
        val compiled = RelationOmissionCause.ConventionSearch(ConventionSearchGap.CompiledDeclaration)

        assertEquals(
            RelationOmissionCauseDocument.ConventionSearch(ConventionSearchGapDocument.CompiledDeclaration),
            checkNotNull(incomplete(compiled).protocolDocument()).cause,
        )
        assertEquals(
            RelationOmissionCauseDocument.Unattributed,
            checkNotNull(incomplete(RelationOmissionCause.Unattributed).protocolDocument()).cause,
        )
    }

    @Test
    fun `the protocol omission names the module and the library that Kast cannot read`() {
        val library =
            RelationOmissionCause.UnreadableLibrary(
                module("tools.main"),
                LibraryName.parse("acme.jar").refined(),
            )

        assertEquals(
            RelationOmissionCauseDocument.UnreadableLibrary(
                ProtocolText.parse("tools.main").refined(),
                ProtocolText.parse("acme.jar").refined(),
            ),
            checkNotNull(incomplete(library).protocolDocument()).cause,
        )
    }

    @Test
    fun `the omitted places beyond the kept samples stay counted`() {
        assertEquals(listOf(0L, 0L), unsampled(places = 3))
        assertEquals(listOf(3L, 3L), unsampled(places = 6))
    }

    /** The count of the evidence and the count of its protocol document. */
    private fun unsampled(places: Int): List<Long> {
        val root = Path.of("/workspace")
        val workspace = CanonicalWorkspaceRoot.fromCanonicalPath(root).refined()
        val file = root.resolve("A.java")
        val identity = SymbolDiscoveryFileIdentity.fromBoundary(workspace, file, file.toUri().toString()).refined()
        val evidence =
            RelationOmissionEvidence.fromObservedPage(
                    provider = RelationProviderKind.INTELLIJ_REFERENCES_V2,
                    reason = RelationLimitation.UNRESOLVED_TARGET,
                    measurement =
                        RelationOmissionMeasurement.ObservedOnPage(RelationWorkCount.parse(places.toLong()).refined()),
                    samples =
                        RelationOmissionSamples.observed(
                            List(places) { RelationOccurrence.fromBoundary(identity, it, it + 1).refined() }
                        ),
                    cause = RelationOmissionCause.Unattributed,
                )
                .refined()
        return listOf(evidence.unsampled, checkNotNull(evidence.protocolDocument()).unsampled)
    }

    private fun module(name: String): WorkspaceModuleIdentity {
        val root = Path.of("/workspace")
        val compiled =
            WorkspaceSearchScopeModel.compile(
                CanonicalWorkspaceRoot.fromCanonicalPath(root).refined(),
                ImportedWorkspaceModelState.COMPLETE,
                listOf(
                    WorkspaceSourceRootBoundary(
                        ideaModuleName = name,
                        linkedBuildRoot = root,
                        gradleProjectPath = ":",
                        sourceSetName = "main",
                        sourceRoot = root.resolve("src"),
                        sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                        provenance = WorkspaceSourceRootProvenance.AUTHORED,
                    )
                ),
            )
        val model = assertInstanceOf(WorkspaceSearchScopeModelCompilation.Compiled::class.java, compiled).model
        return model.sourceRoots.single().module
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

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Unexpected rejection $failure")
        }
}
