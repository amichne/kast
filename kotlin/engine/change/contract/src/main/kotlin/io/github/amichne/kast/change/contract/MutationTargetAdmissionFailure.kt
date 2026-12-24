package io.github.amichne.kast.change.contract

/** Finite reasons that an observed semantic target cannot enter mutation planning. */
enum class MutationTargetAdmissionFailure {
    GENERATED_SOURCE_ROOT,
    UNKNOWN_SOURCE_ROOT,
    ESCAPED_TARGET,
    AMBIGUOUS_OWNERSHIP,
    STALE_STATE,
    WRONG_OWNER,
}
