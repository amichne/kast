package io.github.amichne.kast.query.contract

import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.SymbolExactRejection

/** Read once for each row, by the first predicate that needs them or by the output that asks for them. */
sealed interface QuerySymbolFacts {
    data object Pending : QuerySymbolFacts

    data class Returned(val value: DeclarationFacts) : QuerySymbolFacts

    data class Rejected(val reason: SymbolExactRejection) : QuerySymbolFacts
}

sealed interface QueryFactsFailure {
    /** The read succeeded, but the fact that a predicate asks for is not known. */
    data class Unproven(val gap: QueryFactGap) : QueryFactsFailure

    data class Rejected(val reason: SymbolExactRejection) : QueryFactsFailure
}
