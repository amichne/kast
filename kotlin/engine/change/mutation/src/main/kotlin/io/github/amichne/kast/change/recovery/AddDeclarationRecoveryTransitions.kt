package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.evidence.contract.AppliedRecoveryWriteSet
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceStore
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPreparation
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.PlannedRecoveryWrite
import io.github.amichne.kast.evidence.contract.confirmedFor
import io.github.amichne.kast.kernel.Refinement

sealed interface AddDeclarationRecoveryOperationFailure {
    data object ContractViolation : AddDeclarationRecoveryOperationFailure

    data class Evidence(val failure: MutationRecoveryEvidenceFailure) : AddDeclarationRecoveryOperationFailure
}

class PreparedAddDeclarationRecovery
private constructor(
    val input: AddDeclarationRecoveryPreparation,
    val record: MutationRecoveryRecord.PreWriteDurable,
) {
    companion object {
        /**
         * Proof transition: `AddDeclarationRecoveryPreparation -> PrepareAddDeclarationRecoveryResult`.
         *
         * A prepared result establishes durable exact pre-write evidence before any applied write can be represented.
         * Expected failures are closed by [AddDeclarationRecoveryOperationFailure]. Raw bytes and persistence handles
         * remain with the store implementation.
         */
        fun persist(
            input: AddDeclarationRecoveryPreparation,
            evidence: MutationRecoveryEvidenceStore,
        ): PrepareAddDeclarationRecoveryResult {
            val preparation =
                when (
                    val admitted =
                        MutationRecoveryPreparation.admit(
                            input.binding,
                            listOf(PlannedRecoveryWrite(input.source, input.preimage)),
                        )
                ) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected ->
                        return PrepareAddDeclarationRecoveryResult.Rejected(
                            AddDeclarationRecoveryOperationFailure.ContractViolation
                        )
                }
            val record = MutationRecoveryRecord.prepare(preparation)
            return when (val persisted = evidence.prepare(record).confirmedFor(record)) {
                is MutationRecoveryPersistResult.Durable ->
                    PrepareAddDeclarationRecoveryResult.Prepared(
                        PreparedAddDeclarationRecovery(input, persisted.record)
                    )
                is MutationRecoveryPersistResult.Rejected ->
                    PrepareAddDeclarationRecoveryResult.Rejected(
                        AddDeclarationRecoveryOperationFailure.Evidence(persisted.failure)
                    )
            }
        }
    }
}

class AppliedAddDeclarationRecovery
private constructor(
    val prepared: PreparedAddDeclarationRecovery,
    val record: MutationRecoveryRecord.AppliedWritesDurable,
) {
    companion object {
        /**
         * Proof transition: `PreparedAddDeclarationRecovery -> RecordAppliedAddDeclarationResult`.
         *
         * A recorded result establishes the exact planned singleton write set durably chained to its pre-write record.
         * Expected failures are closed by [AddDeclarationRecoveryOperationFailure]. This transition performs no source
         * write and extracts no raw content.
         */
        fun persist(
            prepared: PreparedAddDeclarationRecovery,
            evidence: MutationRecoveryEvidenceStore,
        ): RecordAppliedAddDeclarationResult {
            val writeSet =
                when (
                    val admitted =
                        AppliedRecoveryWriteSet.admit(
                            prepared.record.preparation.plannedWrites,
                            prepared.record.preparation.plannedWrites.map(PlannedRecoveryWrite::source),
                        )
                ) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected ->
                        return RecordAppliedAddDeclarationResult.Rejected(
                            AddDeclarationRecoveryOperationFailure.ContractViolation
                        )
                }
            val record =
                when (
                    val transitioned =
                        MutationRecoveryRecord.recordApplied(
                            prepared.record,
                            writeSet,
                        )
                ) {
                    is Refinement.Refined -> transitioned.value
                    is Refinement.Rejected ->
                        return RecordAppliedAddDeclarationResult.Rejected(
                            AddDeclarationRecoveryOperationFailure.ContractViolation
                        )
                }
            return when (val persisted = evidence.recordApplied(prepared.record, record).confirmedFor(record)) {
                is MutationRecoveryPersistResult.Durable ->
                    RecordAppliedAddDeclarationResult.Recorded(
                        AppliedAddDeclarationRecovery(prepared, persisted.record)
                    )
                is MutationRecoveryPersistResult.Rejected ->
                    RecordAppliedAddDeclarationResult.Rejected(
                        AddDeclarationRecoveryOperationFailure.Evidence(persisted.failure)
                    )
            }
        }
    }
}

/** Allows admission to request a durable preimage without acquiring rollback or settlement. */
fun interface RecoveryPreparationPort {
    fun prepare(input: AddDeclarationRecoveryPreparation): PrepareAddDeclarationRecoveryResult
}

sealed interface PrepareAddDeclarationRecoveryResult {
    data class Prepared(val recovery: PreparedAddDeclarationRecovery) : PrepareAddDeclarationRecoveryResult

    data class Rejected(val failure: AddDeclarationRecoveryOperationFailure) : PrepareAddDeclarationRecoveryResult
}

sealed interface RecordAppliedAddDeclarationResult {
    data class Recorded(val recovery: AppliedAddDeclarationRecovery) : RecordAppliedAddDeclarationResult

    data class Rejected(val failure: AddDeclarationRecoveryOperationFailure) : RecordAppliedAddDeclarationResult
}

enum class AddDeclarationRollbackFailure {
    TARGET_UNAVAILABLE,
    CONTENT_DIVERGED,
    WRITE_REJECTED,
}

sealed interface AddDeclarationRollbackResult {
    data object RolledBack : AddDeclarationRollbackResult

    data class Rejected(val failure: AddDeclarationRollbackFailure) : AddDeclarationRollbackResult
}

/** Narrow capability that performs only rollback of an exact persisted applied write set. */
fun interface AddDeclarationRollbackPort {
    /**
     * Proof transition: `RollbackIntentDurable -> AddDeclarationRollbackResult`.
     *
     * The caller must hold a durable reservation for the exact applied set. A rolled-back result establishes
     * restoration of every exact persisted preimage. [AddDeclarationRollbackFailure] is the closed expected failure.
     * Raw bytes may be extracted only inside the physical recovery adapter implementing this boundary.
     */
    fun rollback(record: MutationRecoveryRecord.RollbackIntentDurable): AddDeclarationRollbackResult
}
