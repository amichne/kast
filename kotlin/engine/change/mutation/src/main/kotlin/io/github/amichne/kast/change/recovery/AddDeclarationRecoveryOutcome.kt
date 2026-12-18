package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord

sealed interface PriorStateEvidence {
    data class ObservedPreWrite(val observation: ConfirmedRecoveryPreimage) : PriorStateEvidence
}

enum class UndurableRecoveryRequirement {
    EVIDENCE_UNAVAILABLE,
    EVIDENCE_CORRUPT,
    ROLLBACK_INTENT_PERSISTENCE_FAILED,

    /** Another holder of the rollback reservation may still restore the source, so this owner did not act. */
    ROLLBACK_RESERVATION_HELD,

    /** The unresolved reservation could not be claimed for this owner, so the source was not touched. */
    ROLLBACK_CLAIM_FAILED,
    TERMINAL_PERSISTENCE_FAILED,
}

sealed interface RecoveryRequiredEvidence {
    /** Durable preparation survives the gap before applied recording; it does not prove no effect. */
    data class PreWrite(val record: MutationRecoveryRecord.PreWriteDurable) : RecoveryRequiredEvidence

    data class Durable(val record: MutationRecoveryRecord.RecoveryRequired) : RecoveryRequiredEvidence

    data class Undurable(
        val binding: MutationPlanBinding,
        val requirement: UndurableRecoveryRequirement,
    ) : RecoveryRequiredEvidence
}

sealed interface AddDeclarationRecoveryOutcome {
    data class PriorState(val evidence: PriorStateEvidence) : AddDeclarationRecoveryOutcome

    data class RolledBack(val record: MutationRecoveryRecord.RolledBack) : AddDeclarationRecoveryOutcome

    data class RecoveryRequired(val evidence: RecoveryRequiredEvidence) : AddDeclarationRecoveryOutcome
}
