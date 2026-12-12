package io.github.amichne.kast.evidence.contract

/** Read-only settlement observation, separate from every journal transition. */
fun interface MutationRecoveryInspection {
    fun settlement(): MutationRecoverySettlement
}

sealed interface MutationRecoverySettlement {
    data object Settled : MutationRecoverySettlement

    data object Unresolved : MutationRecoverySettlement

    data class Rejected(val failure: MutationRecoveryEvidenceFailure) : MutationRecoverySettlement
}
