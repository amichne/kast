package io.github.amichne.kast.change.apply

/** Finite reasons current repository state cannot become source-mutation authority. */
enum class MutationAdmissionFailure {
    EMPTY_MUTATION_SET,
    MUTATION_OVERLAP,
    MUTATION_OUT_OF_BOUNDS,
    MUTATION_PREIMAGE_MISMATCH,
    SOURCE_HASH_UNREPRESENTABLE,
}
