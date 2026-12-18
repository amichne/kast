package io.github.amichne.kast.relation.contract

/**
 * Which answer the reader of one hop accepts. A provider can know before its read that the hop cannot be complete. A
 * reader that accepts only a complete answer then gets that refusal at once, and the provider reads nothing.
 */
enum class RelationAcceptedCompleteness {
    /** Only a complete answer. A hop that is known to be partial before the read reads nothing. */
    COMPLETE,

    /** A partial answer too. The read runs, and its confirmed rows stay a known minimum that proves no absence. */
    PARTIAL,
}
