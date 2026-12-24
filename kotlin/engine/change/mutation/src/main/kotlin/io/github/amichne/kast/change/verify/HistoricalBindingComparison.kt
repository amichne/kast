package io.github.amichne.kast.change.verify

import io.github.amichne.kast.kernel.Refinement

/**
 * What a stored add-declaration receipt records about the comparison of reference targets.
 *
 * A receipt of codec version 1 or 2 predates the comparison. Such a receipt keeps its binding obligation names, but it
 * holds no evidence that an existing reference kept its target, so it restores as [NotRecorded] and never as
 * [Compared].
 */
sealed interface HistoricalBindingComparison {
    /** The receipt predates the comparison. It makes no statement about existing references. */
    data object NotRecorded : HistoricalBindingComparison

    /**
     * The comparison covered [scope]. It read the references to [introducedDeclarations] declarations and found
     * [referencesInsideAddedText] references, each inside the added text.
     */
    class Compared
    private constructor(
        val scope: BindingComparisonScope,
        val introducedDeclarations: Int,
        val referencesInsideAddedText: Int,
    ) : HistoricalBindingComparison {
        override fun equals(other: Any?): Boolean =
            other is Compared &&
                scope == other.scope &&
                introducedDeclarations == other.introducedDeclarations &&
                referencesInsideAddedText == other.referencesInsideAddedText

        override fun hashCode(): Int = listOf(scope, introducedDeclarations, referencesInsideAddedText).hashCode()

        companion object {
            /** A stored record of a proof that the live comparison constructed. */
            fun of(proof: PreservedBindings): Compared =
                Compared(proof.scope, proof.introduced.size, proof.referencesInsideAddedText)

            internal fun restore(
                scope: BindingComparisonScope,
                introducedDeclarations: Int,
                referencesInsideAddedText: Int,
            ): Refinement<Compared, LiveReceiptFailure> =
                if (introducedDeclarations < 1 || referencesInsideAddedText < 0) {
                    Refinement.Rejected(LiveReceiptFailure.MALFORMED)
                } else {
                    Refinement.Refined(Compared(scope, introducedDeclarations, referencesInsideAddedText))
                }
        }
    }
}
