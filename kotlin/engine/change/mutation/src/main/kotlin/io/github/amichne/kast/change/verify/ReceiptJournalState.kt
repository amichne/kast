package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.apply.matchesLivePlan
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.kernel.Refinement

/** A receipt describes a historical verification. The journal tells whether that exact write was later undone. */
enum class ReceiptJournalState {
    APPLIED,
    ROLLED_BACK,
    UNCONFIRMED,
}

/** Only a matching live plan and its intact applied journal can replay a verified result. */
sealed interface LiveChangeReplay {
    data object Missing : LiveChangeReplay

    data object Unconfirmed : LiveChangeReplay

    data object RolledBack : LiveChangeReplay

    class Applied internal constructor(val receipt: HistoricalLiveChangeReceipt) : LiveChangeReplay
}

fun LiveChangeReceiptLookup.replay(
    expected: LiveChangePlan,
    load: (MutationPlanBinding) -> MutationRecoveryLoadResult,
): LiveChangeReplay =
    when (val checked = forPlan(expected)) {
        LiveChangeReceiptLookup.Missing -> LiveChangeReplay.Missing
        is LiveChangeReceiptLookup.Rejected -> LiveChangeReplay.Unconfirmed
        is LiveChangeReceiptLookup.Found ->
            when (checked.receipt.readJournal(load)) {
                ReceiptJournalState.APPLIED -> LiveChangeReplay.Applied(checked.receipt)
                ReceiptJournalState.ROLLED_BACK -> LiveChangeReplay.RolledBack
                ReceiptJournalState.UNCONFIRMED -> LiveChangeReplay.Unconfirmed
            }
    }

private fun HistoricalLiveChangeReceipt.readJournal(
    load: (MutationPlanBinding) -> MutationRecoveryLoadResult
): ReceiptJournalState {
    val binding =
        when (val parsed = MutationPlanBinding.parse(plan.planId.value)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> return ReceiptJournalState.UNCONFIRMED
        }
    return when (val result = load(binding)) {
        is MutationRecoveryLoadResult.Found -> journalState(result.record)
        is MutationRecoveryLoadResult.Absent,
        is MutationRecoveryLoadResult.Rejected -> ReceiptJournalState.UNCONFIRMED
    }
}

fun HistoricalLiveChangeReceipt.journalState(record: MutationRecoveryRecord): ReceiptJournalState {
    if (!record.matchesLivePlan(plan)) return ReceiptJournalState.UNCONFIRMED
    return when (record) {
        is MutationRecoveryRecord.AppliedWritesDurable ->
            if (recovery.matches(record)) ReceiptJournalState.APPLIED else ReceiptJournalState.UNCONFIRMED
        is MutationRecoveryRecord.RolledBack ->
            if (recovery.matchesPredecessor(record)) ReceiptJournalState.ROLLED_BACK
            else ReceiptJournalState.UNCONFIRMED
        // A reserved rollback may already have restored the source; the receipt no longer describes it.
        is MutationRecoveryRecord.PreWriteDurable,
        is MutationRecoveryRecord.RollbackIntentDurable,
        is MutationRecoveryRecord.RecoveryRequired -> ReceiptJournalState.UNCONFIRMED
    }
}

private fun HistoricalLiveRecovery.matchesPredecessor(record: MutationRecoveryRecord.RolledBack): Boolean {
    val prepared = MutationRecoveryRecord.prepare(record.preparation)
    return when (val applied = MutationRecoveryRecord.recordApplied(prepared, record.appliedWrites)) {
        is Refinement.Refined -> applied.value.digest == record.priorDigest && matches(applied.value)
        is Refinement.Rejected -> false
    }
}
