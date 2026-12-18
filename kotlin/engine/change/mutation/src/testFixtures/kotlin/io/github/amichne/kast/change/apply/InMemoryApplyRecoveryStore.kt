package io.github.amichne.kast.change.apply

import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceStore
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord

class InMemoryApplyRecoveryStore : MutationRecoveryEvidenceStore {
    private val records = linkedMapOf<String, MutationRecoveryRecord>()

    override fun prepare(
        record: MutationRecoveryRecord.PreWriteDurable
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.PreWriteDurable> = persist(record)

    override fun recordApplied(
        prior: MutationRecoveryRecord.PreWriteDurable,
        record: MutationRecoveryRecord.AppliedWritesDurable,
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.AppliedWritesDurable> = transition(prior, record)

    override fun reserveRollback(
        record: MutationRecoveryRecord.RollbackIntentDurable
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.RollbackIntentDurable> = transition(record.applied, record)

    override fun claimRollback(
        record: MutationRecoveryRecord.RollbackIntentDurable
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.RollbackIntentDurable> = transition(record, record)

    override fun <Record : MutationRecoveryRecord.Terminal> recordTerminal(
        prior: MutationRecoveryRecord.RollbackIntentDurable,
        record: Record,
    ): MutationRecoveryPersistResult<Record> = transition(prior, record)

    override fun load(binding: MutationPlanBinding): MutationRecoveryLoadResult =
        records[binding.value]?.let(MutationRecoveryLoadResult::Found) ?: MutationRecoveryLoadResult.Absent(binding)

    fun current(): MutationRecoveryRecord = records.values.single()

    private fun <Record : MutationRecoveryRecord> persist(record: Record): MutationRecoveryPersistResult<Record> {
        records[record.binding.value] = record
        return MutationRecoveryPersistResult.Durable(record)
    }

    private fun <Record : MutationRecoveryRecord> transition(
        prior: MutationRecoveryRecord,
        record: Record,
    ): MutationRecoveryPersistResult<Record> =
        if (records[prior.binding.value]?.digest == prior.digest) {
            persist(record)
        } else {
            MutationRecoveryPersistResult.Rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH)
        }
}
