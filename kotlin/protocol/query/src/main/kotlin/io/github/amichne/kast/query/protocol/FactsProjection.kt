package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryDeclarationFactsDocument

internal sealed interface FactsProjection {
    data object NotSelected : FactsProjection

    data class Projected(val document: QueryDeclarationFactsDocument) : FactsProjection

    /** The read failed, and the failures of the result give the reason. */
    data object Unavailable : FactsProjection

    /** The protocol cannot carry the facts, or no stage read them. */
    data class Rejected(val failure: FactsProjectionFailure) : FactsProjection
}
