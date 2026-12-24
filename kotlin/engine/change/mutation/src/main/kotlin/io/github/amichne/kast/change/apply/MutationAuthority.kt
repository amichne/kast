package io.github.amichne.kast.change.apply

enum class MutationDurabilityFailure {
    RECOVERY_EVIDENCE_REJECTED,
    ALREADY_DECIDED,
}

sealed interface MutationDurabilityResult {
    data object Durable : MutationDurabilityResult

    data class Rejected(val failure: MutationDurabilityFailure) : MutationDurabilityResult
}

/** Applied-write evidence barrier bound internally to one exact mutation authority. */
fun interface MutationDurabilityBarrier {
    /**
     * Proof transition: `PreparedAddDeclarationRecovery -> MutationDurabilityResult`.
     *
     * Durable establishes an atomically persisted applied-write record for the exact authority before physical save.
     * [MutationDurabilityFailure] closes expected persistence or repeated transition failure. Persistence handles
     * remain inside the supplied implementation.
     */
    fun recordApplied(): MutationDurabilityResult
}

enum class SourceObservationFailure {
    DUMB_MODE,
    TARGET_NOT_FOUND,
    TARGET_NOT_KOTLIN,
    TARGET_INVALIDATED,
    DOCUMENT_UNAVAILABLE,
    SOURCE_BYTES_UNAVAILABLE,
    SOURCE_LIMIT_EXCEEDED,
    INVALID_SOURCE_CONTENT,
}

sealed interface SourceObservationResult {
    data class Observed(val source: ObservedMutationSource) : SourceObservationResult

    data class Rejected(val failure: SourceObservationFailure) : SourceObservationResult
}

enum class AppliedSourceWriteFailure {
    INVALID_CONTENT,
    POSTIMAGE_MISMATCH,
    CHANGED_WRITE_SET_MISMATCH,
}

enum class SourceWriteFailure {
    DUMB_MODE,
    TARGET_NOT_FOUND,
    TARGET_NOT_KOTLIN,
    TARGET_READ_ONLY,
    TARGET_INVALIDATED,
    DOCUMENT_UNAVAILABLE,
    PREIMAGE_CHANGED,
    MUTATION_FAILED,
    DURABILITY_REJECTED,
    ROLLBACK_FAILED,
    SAVE_FAILED,
    OBSERVATION_FAILED,
}
