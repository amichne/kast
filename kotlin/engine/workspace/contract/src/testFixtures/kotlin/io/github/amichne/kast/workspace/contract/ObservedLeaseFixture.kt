package io.github.amichne.kast.workspace.contract

/** Test-only observation of the lease that a workspace holds at one validation. */
sealed interface ObservedLease {
    data class Current(val lease: SemanticReadLease) : ObservedLease

    data object Unavailable : ObservedLease
}

/** Compares each expected authority with a fresh [observe]. */
fun leaseValidation(observe: () -> ObservedLease): SemanticReadValidationPort = SemanticReadValidationPort { expected ->
    when (val observed = observe()) {
        ObservedLease.Unavailable -> SemanticReadValidation.UNAVAILABLE
        is ObservedLease.Current ->
            when {
                observed.lease.workspaceRoot != expected.workspaceRoot -> SemanticReadValidation.ROOT_MISMATCH
                observed.lease.identity != expected.identity -> SemanticReadValidation.MOVED
                else -> SemanticReadValidation.CURRENT
            }
    }
}
