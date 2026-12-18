package io.github.amichne.kast.evidence.contract

enum class MutationRecoveryEvidenceFailure {
    STORAGE_UNAVAILABLE,
    PLAN_BINDING_COLLISION,
    PRIOR_STATE_MISMATCH,
    CORRUPT_RECORD,
    RESERVATION_HELD,
}

sealed interface MutationRecoveryPersistResult<out Record : MutationRecoveryRecord> {
    data class Durable<Record : MutationRecoveryRecord>(val record: Record) : MutationRecoveryPersistResult<Record>

    data class Rejected(val failure: MutationRecoveryEvidenceFailure) : MutationRecoveryPersistResult<Nothing>
}

sealed interface MutationRecoveryLoadResult {
    data class Found(val record: MutationRecoveryRecord) : MutationRecoveryLoadResult

    data class Absent(val binding: MutationPlanBinding) : MutationRecoveryLoadResult

    data class Rejected(val failure: MutationRecoveryEvidenceFailure) : MutationRecoveryLoadResult
}

/** Narrow durable evidence port for exact mutation recovery state. */
interface MutationRecoveryEvidenceStore {
    /**
     * Proof transition: `PreWriteDurable -> MutationRecoveryPersistResult<PreWriteDurable>`.
     *
     * A durable result proves exact pre-write bytes committed before any applied write exists.
     * [MutationRecoveryEvidenceFailure] is the closed expected failure. JDBC and raw columns remain inside the
     * persistence adapter.
     */
    fun prepare(
        record: MutationRecoveryRecord.PreWriteDurable
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.PreWriteDurable>

    /**
     * Proof transition: `(PreWriteDurable, AppliedWritesDurable) ->
     * MutationRecoveryPersistResult<AppliedWritesDurable>`.
     *
     * A durable result proves an atomic exact-prior transition to the applied write set.
     * [MutationRecoveryEvidenceFailure] is the closed expected failure. JDBC and raw columns remain inside the
     * persistence adapter.
     */
    fun recordApplied(
        prior: MutationRecoveryRecord.PreWriteDurable,
        record: MutationRecoveryRecord.AppliedWritesDurable,
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.AppliedWritesDurable>

    /**
     * Proof transition: `RollbackIntentDurable -> MutationRecoveryPersistResult<RollbackIntentDurable>`.
     *
     * A durable result proves that this caller reserved rollback of the exact applied set it carries, before any source
     * is restored. An existing reservation is a [MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH], so concurrent
     * owners cannot both reserve. JDBC and raw columns remain inside the persistence adapter.
     */
    fun reserveRollback(
        record: MutationRecoveryRecord.RollbackIntentDurable
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.RollbackIntentDurable>

    /**
     * Proof transition: `RollbackIntentDurable -> MutationRecoveryPersistResult<RollbackIntentDurable>`.
     *
     * A durable result proves that this caller now holds the exact unresolved reservation, so it alone may restore the
     * source and resolve it. A holder that may still act keeps it: the claim is a
     * [MutationRecoveryEvidenceFailure.RESERVATION_HELD]. A taken-over holder can no longer resolve the reservation.
     */
    fun claimRollback(
        record: MutationRecoveryRecord.RollbackIntentDurable
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.RollbackIntentDurable>

    /**
     * Proof transition: `(RollbackIntentDurable, Terminal) -> MutationRecoveryPersistResult<Terminal>`.
     *
     * A durable result proves that one transaction resolved the exact reservation this caller holds and recorded
     * `RolledBack` or `RecoveryRequired`. [MutationRecoveryEvidenceFailure] is the closed expected failure. JDBC and
     * raw columns remain inside the persistence adapter.
     */
    fun <Record : MutationRecoveryRecord.Terminal> recordTerminal(
        prior: MutationRecoveryRecord.RollbackIntentDurable,
        record: Record,
    ): MutationRecoveryPersistResult<Record>

    /**
     * Proof transition: `MutationPlanBinding -> MutationRecoveryLoadResult`.
     *
     * A found result carries one fully re-derived digest chain; absence and expected load failures are closed by
     * [MutationRecoveryLoadResult]. Raw row extraction remains inside the adapter.
     */
    fun load(binding: MutationPlanBinding): MutationRecoveryLoadResult
}

/** A store may reconstruct the record. Its digest binds the plan, exact bytes, stage and prior digest. */
fun <Record : MutationRecoveryRecord> MutationRecoveryPersistResult<Record>.confirmedFor(
    expected: Record
): MutationRecoveryPersistResult<Record> =
    when (this) {
        is MutationRecoveryPersistResult.Durable ->
            if (record.binding == expected.binding && record.digest == expected.digest) this
            else MutationRecoveryPersistResult.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
        is MutationRecoveryPersistResult.Rejected -> this
    }
