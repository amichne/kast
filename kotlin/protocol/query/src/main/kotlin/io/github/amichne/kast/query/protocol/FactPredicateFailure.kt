package io.github.amichne.kast.query.protocol

/** The part of a fact predicate that its grammar refuses. */
internal enum class FactPredicateFailure {
    CLASS_NAME,
    PARAMETER_LIST,
    EMPTY_ALTERNATIVES,
}
