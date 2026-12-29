package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.RelationCompilerRejection
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationOmissionCause
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence
import io.github.amichne.kast.relation.contract.RelationOmissionMeasurement
import io.github.amichne.kast.relation.contract.RelationOmissionSample
import io.github.amichne.kast.relation.contract.RelationOmissionSamples
import io.github.amichne.kast.relation.contract.RelationProviderKind
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.workspace.contract.UnreadableLibrary

/**
 * Finite per-reason counters, at most three detached samples and one named cause per reason; no provider payloads are
 * retained.
 */
internal class IntellijRelationOmissionObservation(private val provider: RelationProviderKind) {
    private val counts = mutableMapOf<RelationLimitation, Long>()
    private val samples = mutableMapOf<RelationLimitation, RelationOmissionSamples>()
    private val causes = mutableMapOf<RelationLimitation, RelationOmissionCause>()

    /** Names the first convention rule that left the provider incomplete; later gaps add no new fact for the reason. */
    fun attribute(gap: ConventionSearchGap) {
        causes.putIfAbsent(RelationLimitation.PROVIDER_INCOMPLETE, RelationOmissionCause.ConventionSearch(gap))
    }

    /**
     * A module of the scope can use the subject through [library], which only its compiler can read. One such library
     * is enough to leave the provider incomplete, so the first one names the reason.
     */
    fun unreadable(library: UnreadableLibrary): RelationLimitation {
        val cause = RelationOmissionCause.UnreadableLibrary(library.module, library.library)
        causes.putIfAbsent(RelationLimitation.PROVIDER_INCOMPLETE, cause)
        return RelationLimitation.PROVIDER_INCOMPLETE
    }

    fun record(reason: RelationLimitation, sample: RelationOmissionSample) {
        counts[reason] = (counts[reason] ?: 0L) + 1L
        if (sample is RelationOmissionSample.Located) {
            val retained = samples[reason] ?: RelationOmissionSamples.Empty
            samples[reason] = retained.observe(sample.occurrence)
        }
    }

    /** Source that no import can read holds [sites], where a row of this read can be. */
    fun unread(sites: List<RelationOccurrence>): RelationLimitation {
        sites.forEach { record(RelationLimitation.SOURCE_NOT_IMPORTED, RelationOmissionSample.Located(it)) }
        return RelationLimitation.SOURCE_NOT_IMPORTED
    }

    /** The class at [sample] inherits the subject, and not each use of the inherited member is a use of the subject. */
    fun inherited(sample: RelationOmissionSample): RelationLimitation {
        record(RelationLimitation.UNSUPPORTED_ITEM, sample)
        return RelationLimitation.UNSUPPORTED_ITEM
    }

    fun observeReferenceOwnership(
        value: io.github.amichne.kast.relation.contract.RelationReferenceOccurrence
    ): Set<RelationLimitation> =
        when (val ownership = value.ownership) {
            is io.github.amichne.kast.relation.contract.RelationReferenceOwnership.Unavailable -> {
                val reason =
                    when (ownership.cause) {
                        io.github.amichne.kast.relation.contract.RelationOwnershipUnavailableCause
                            .UNSUPPORTED_DECLARATION,
                        io.github.amichne.kast.relation.contract.RelationOwnershipUnavailableCause
                            .UNRESOLVED_DECLARATION,
                        io.github.amichne.kast.relation.contract.RelationOwnershipUnavailableCause
                            .ENCLOSING_DECLARATION_UNAVAILABLE -> RelationLimitation.UNSUPPORTED_ITEM
                    }
                record(reason, RelationOmissionSample.Located(value.occurrence))
                setOf(reason)
            }
            is io.github.amichne.kast.relation.contract.RelationReferenceOwnership.DeclarationOwned,
            is io.github.amichne.kast.relation.contract.RelationReferenceOwnership.LocalDeclarationOwned,
            is io.github.amichne.kast.relation.contract.RelationReferenceOwnership.FileScoped -> emptySet()
        }

    fun summarize(
        limitations: Set<RelationLimitation>
    ): Refinement<List<RelationOmissionEvidence>, RelationCompilerRejection> {
        val evidence = mutableListOf<RelationOmissionEvidence>()
        for (reason in limitations.sortedBy { it.ordinal }) {
            val measurement =
                when (val count = counts[reason]) {
                    null -> RelationOmissionMeasurement.UnmeasuredOnPage
                    else ->
                        when (val parsed = RelationWorkCount.parse(count)) {
                            is Refinement.Refined -> RelationOmissionMeasurement.ObservedOnPage(parsed.value)
                            is Refinement.Rejected -> return contractRejected()
                        }
                }
            val observed =
                RelationOmissionEvidence.fromObservedPage(
                    provider = provider,
                    reason = reason,
                    measurement = measurement,
                    samples = samples[reason] ?: RelationOmissionSamples.Empty,
                    cause = causes[reason] ?: RelationOmissionCause.Unattributed,
                )
            when (observed) {
                is Refinement.Refined -> evidence += observed.value
                is Refinement.Rejected -> return contractRejected()
            }
        }
        return Refinement.Refined(java.util.List.copyOf(evidence))
    }

    private fun contractRejected() = Refinement.Rejected(RelationCompilerRejection.COMPILER_CONTRACT_VIOLATION)
}
