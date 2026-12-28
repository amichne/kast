package io.github.amichne.kast.change.contract.replacement

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CallReplacementPlanTest {
    private val occurrences = (1..4).map(::occurrence)

    @Test
    fun `the counts of a plan add up to the selection`() {
        val plan = CallReplacementPlan.partition(occurrences.toSet(), references).refined()
        assertEquals("3 selected = 1 changed + 2 residue", plan.summary)
        assertEquals(
            mapOf(ResidueReason.PRECONDITION_FALSE to 1, ResidueReason.GENERATED_SOURCE to 1),
            plan.reasons,
        )
        assertEquals(listOf(NameOnlyReference.IMPORT), plan.nameOnly.map { it.kind })
    }

    @Test
    fun `a plan accounts for each selected reference once`() {
        assertEquals(
            Refinement.Rejected(CallReplacementPlanFailure.REFERENCE_UNACCOUNTED),
            CallReplacementPlan.partition(occurrences.toSet(), references.drop(1)),
        )
        assertEquals(
            Refinement.Rejected(CallReplacementPlanFailure.REFERENCE_NOT_SELECTED),
            CallReplacementPlan.partition(occurrences.drop(1).toSet(), references),
        )
        assertEquals(
            Refinement.Rejected(CallReplacementPlanFailure.REFERENCE_REPEATED),
            CallReplacementPlan.partition(occurrences.toSet(), references + references.first()),
        )
    }

    private val references =
        listOf(
            PlannedReference.NameOnly(occurrences[0], NameOnlyReference.IMPORT),
            PlannedReference.Changed(occurrences[1], use(occurrences[1]), "fetch(FetchKey(a))"),
            PlannedReference.Stays(occurrences[2], use(occurrences[2]), ResidueDetail.CALLABLE_REFERENCE),
            PlannedReference.Stays(occurrences[3], use(occurrences[3]), ResidueDetail.GENERATED_SOURCE_ROOT),
        )

    private fun use(occurrence: RelationOccurrence) = UseText(occurrence.range, 1, "legacyFetch")

    private fun occurrence(position: Int): RelationOccurrence {
        val root = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()
        val path = Path.of("/workspace/src/App.kt")
        val file = SymbolDiscoveryFileIdentity.fromBoundary(root, path, "file://$path").refined()
        return RelationOccurrence.fromSource(
            file,
            ExactDeclarationTextRange.parse(position * 20, position * 20 + 11).refined(),
        )
    }
}
