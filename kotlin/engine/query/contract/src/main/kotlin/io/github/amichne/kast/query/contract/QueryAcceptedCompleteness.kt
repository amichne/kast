package io.github.amichne.kast.query.contract

/** The completeness that the reader of one query accepts. */
enum class QueryAcceptedCompleteness {
    /**
     * Only a complete answer. When a hop knows before its read that its answer is partial, the query stops at once and
     * reads nothing more.
     */
    COMPLETE,

    /** A partial answer too. Every read runs, and its confirmed rows stay a known minimum that proves no absence. */
    PARTIAL,
}
