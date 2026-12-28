package io.github.amichne.kast.change.contract.replacement

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange

/** The source text of one selected use. [line] starts at one. */
data class UseText(val range: ExactDeclarationTextRange, val line: Int, val text: String)

/** A reference that is no use: it neither calls the function nor takes it as a value. */
enum class NameOnlyReference {
    IMPORT,
    /** A link in a documentation comment. */
    DOCUMENTATION,
    /** A label, as in `return@old`. */
    LABEL,
}

/** What the plan does with one reference to the old function. */
sealed interface PlannedReference {
    /** The name of the old function in the source. It identifies the reference in this snapshot. */
    val occurrence: RelationOccurrence

    data class NameOnly(override val occurrence: RelationOccurrence, val kind: NameOnlyReference) : PlannedReference

    /** One selected use. */
    sealed interface Use : PlannedReference

    /** [after] replaces the text of [before]. It holds each other change inside the call. */
    data class Changed(override val occurrence: RelationOccurrence, val before: UseText, val after: String) : Use

    data class Stays(
        override val occurrence: RelationOccurrence,
        val source: UseText,
        val detail: ResidueDetail,
    ) : Use
}

enum class CallReplacementPlanFailure {
    /** A reference of the selection has no entry in the plan. */
    REFERENCE_UNACCOUNTED,
    /** The plan names a reference that the selection does not hold. */
    REFERENCE_NOT_SELECTED,
    REFERENCE_REPEATED,
}

/**
 * The partition of a complete selection: each reference of the selection has exactly one entry, so no use is silently
 * absent. [selected] is the number of changed uses and the number of uses that stay.
 */
class CallReplacementPlan
private constructor(
    val changed: List<PlannedReference.Changed>,
    val residue: List<PlannedReference.Stays>,
    val nameOnly: List<PlannedReference.NameOnly>,
) {
    val selected: Int = changed.size + residue.size

    /** The number of uses that stay for each reason, without a reason that no use has. */
    val reasons: Map<ResidueReason, Int> =
        ResidueReason.entries
            .associateWith { reason -> residue.count { it.detail.reason == reason } }
            .filterValues { it > 0 }

    /** The whole result in one line, such as `412 selected = 397 changed + 15 residue`. */
    val summary: String = "$selected selected = ${changed.size} changed + ${residue.size} residue"

    companion object {
        fun partition(
            selection: Set<RelationOccurrence>,
            references: List<PlannedReference>,
        ): Refinement<CallReplacementPlan, CallReplacementPlanFailure> {
            val planned = references.map { it.occurrence }
            val ordered = references.sortedWith(sourceOrder)
            return when {
                planned.toSet().size != planned.size ->
                    Refinement.Rejected(CallReplacementPlanFailure.REFERENCE_REPEATED)
                !selection.containsAll(planned) ->
                    Refinement.Rejected(CallReplacementPlanFailure.REFERENCE_NOT_SELECTED)
                planned.size != selection.size -> Refinement.Rejected(CallReplacementPlanFailure.REFERENCE_UNACCOUNTED)
                else ->
                    Refinement.Refined(
                        CallReplacementPlan(
                            ordered.filterIsInstance<PlannedReference.Changed>(),
                            ordered.filterIsInstance<PlannedReference.Stays>(),
                            ordered.filterIsInstance<PlannedReference.NameOnly>(),
                        )
                    )
            }
        }

        private val sourceOrder =
            compareBy<PlannedReference>(
                { it.occurrence.file.stableValue },
                { it.occurrence.range.startInclusive },
            )
    }
}
