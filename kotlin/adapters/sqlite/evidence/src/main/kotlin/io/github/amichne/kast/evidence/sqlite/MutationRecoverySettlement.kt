package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.apply.MutationPathSyntax
import io.github.amichne.kast.change.apply.matchesLivePlan
import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangePlanLookup
import io.github.amichne.kast.change.verify.LiveChangeReceiptLookup
import io.github.amichne.kast.change.verify.ReceiptJournalState
import io.github.amichne.kast.change.verify.journalState
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.MutationRecoverySettlement
import io.github.amichne.kast.kernel.Refinement
import java.sql.Connection
import java.sql.ResultSet

/** Both live Host settlement and offline cleanup use the same reconstructed receipt-chain rule. */
internal fun inspectMutationSettlement(
    record: MutationRecoveryRecord,
    receipt: LiveChangeReceiptLookup,
): MutationRecoverySettlement =
    when (receipt) {
        LiveChangeReceiptLookup.Missing ->
            when (record) {
                is MutationRecoveryRecord.RolledBack -> MutationRecoverySettlement.Settled
                is MutationRecoveryRecord.PreWriteDurable,
                is MutationRecoveryRecord.AppliedWritesDurable,
                is MutationRecoveryRecord.RollbackIntentDurable,
                is MutationRecoveryRecord.RecoveryRequired -> MutationRecoverySettlement.Unresolved
            }
        is LiveChangeReceiptLookup.Rejected -> corruptSettlement()
        // A reserved rollback keeps the attempt open whatever its earlier receipt says.
        is LiveChangeReceiptLookup.Found ->
            if (record is MutationRecoveryRecord.RollbackIntentDurable) MutationRecoverySettlement.Unresolved
            else
                when (receipt.receipt.journalState(record)) {
                    ReceiptJournalState.APPLIED,
                    ReceiptJournalState.ROLLED_BACK -> MutationRecoverySettlement.Settled
                    ReceiptJournalState.UNCONFIRMED -> corruptSettlement()
                }
    }

internal fun Connection.mutationSettlement(paths: MutationPathSyntax): MutationRecoverySettlement {
    val withheld =
        when (val result = confirmedWithheld()) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> return MutationRecoverySettlement.Rejected(result.failure)
        }
    if (hasUnresolvedClaim(withheld)) return MutationRecoverySettlement.Unresolved
    return createStatement().use { statement ->
        statement.executeQuery("SELECT plan_binding FROM mutation_recovery").use { rows ->
            readMutationSettlement(rows, paths, withheld)
        }
    }
}

private fun Connection.hasUnresolvedClaim(withheld: Set<MutationPlanBinding>): Boolean {
    if (!hasMutationTable("live_change_attempt")) return false
    return createStatement().use { statement ->
        statement
            .executeQuery(
                """SELECT a.identity FROM live_change_attempt a
                WHERE substr(a.identity, 1, 5) <> 'plan:' OR NOT EXISTS (SELECT 1 FROM mutation_recovery m
                WHERE m.plan_binding = substr(a.identity, 6))"""
            )
            .use { rows -> rows.hasUnknownAttempt(withheld) }
    }
}

private fun ResultSet.hasUnknownAttempt(withheld: Set<MutationPlanBinding>): Boolean {
    while (next()) {
        val identity = ChangePlanIdentity.parse(getString(1)) ?: return true
        when (val parsed = MutationPlanBinding.parse(identity.value.removePrefix("plan:"))) {
            is Refinement.Refined -> if (parsed.value !in withheld) return true
            is Refinement.Rejected -> return true
        }
    }
    return false
}

private fun Connection.readMutationSettlement(
    rows: ResultSet,
    paths: MutationPathSyntax,
    withheld: Set<MutationPlanBinding>,
): MutationRecoverySettlement {
    while (rows.next()) {
        val binding =
            when (val parsed = MutationPlanBinding.parse(rows.getString(1))) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return corruptSettlement()
            }
        if (binding in withheld) continue
        when (val result = mutationRecordSettlement(binding, paths)) {
            MutationRecoverySettlement.Settled -> Unit
            MutationRecoverySettlement.Unresolved,
            is MutationRecoverySettlement.Rejected -> return result
        }
    }
    return MutationRecoverySettlement.Settled
}

private fun Connection.mutationRecordSettlement(
    binding: MutationPlanBinding,
    paths: MutationPathSyntax,
): MutationRecoverySettlement =
    when (val loaded = loadMutationRecovery(binding)) {
        is MutationRecoveryLoadResult.Found ->
            when (val record = loaded.record) {
                is MutationRecoveryRecord.PreWriteDurable,
                is MutationRecoveryRecord.RollbackIntentDurable,
                is MutationRecoveryRecord.RecoveryRequired -> MutationRecoverySettlement.Unresolved
                is MutationRecoveryRecord.RolledBack,
                is MutationRecoveryRecord.AppliedWritesDurable -> settleDurableRecord(record, paths)
            }
        is MutationRecoveryLoadResult.Rejected -> MutationRecoverySettlement.Rejected(loaded.failure)
        is MutationRecoveryLoadResult.Absent -> corruptSettlement()
    }

private fun Connection.settleDurableRecord(
    record: MutationRecoveryRecord,
    paths: MutationPathSyntax,
): MutationRecoverySettlement {
    val identity = ChangePlanIdentity.parse("plan:${record.binding.value}") ?: return corruptSettlement()
    // Standalone recovery journals predate live plans. If a plan store is present it must corroborate this record.
    if (hasMutationTable("live_change_plan")) {
        val plan = loadLiveChangePlan(identity)
        if (plan !is LiveChangePlanLookup.Found || !record.matchesLivePlan(plan.plan)) return corruptSettlement()
    }
    val receipt =
        if (hasMutationTable("live_change_receipt")) loadLiveChangeReceipt(paths, identity)
        else LiveChangeReceiptLookup.Missing
    return inspectMutationSettlement(record, receipt)
}

internal fun Connection.hasMutationTable(name: String): Boolean =
    prepareStatement("SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?").use { statement ->
        statement.setString(1, name)
        statement.executeQuery().use { it.next() }
    }

private fun corruptSettlement() = MutationRecoverySettlement.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
