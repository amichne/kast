package io.github.amichne.kast.query.protocol

/** The part of the facts that stops their projection. */
internal enum class FactsProjectionFailure {
    NOT_READ,
    ANNOTATIONS,
    MODIFIERS,
    CONTEXT_PARAMETERS,
    RECEIVER_TYPE,
    PARAMETERS,
    RESULT_TYPE,
}
