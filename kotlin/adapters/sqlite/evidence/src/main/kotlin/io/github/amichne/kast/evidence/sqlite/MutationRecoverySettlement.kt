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
import io.github.amichne.kast.evidence.contract.StartedEditState
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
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
        is LiveChangeReceiptLookup.Found ->
            when (record) {
                // A reserved or failed rollback keeps the attempt open whatever its earlier receipt says.
                is MutationRecoveryRecord.RollbackIntentDurable,
                is MutationRecoveryRecord.RecoveryRequired -> MutationRecoverySettlement.Unresolved
                is MutationRecoveryRecord.PreWriteDurable,
                is MutationRecoveryRecord.AppliedWritesDurable,
                is MutationRecoveryRecord.RolledBack ->
                    when (receipt.receipt.journalState(record)) {
                        ReceiptJournalState.APPLIED,
                        ReceiptJournalState.ROLLED_BACK -> MutationRecoverySettlement.Settled
                        ReceiptJournalState.UNCONFIRMED -> corruptSettlement()
                    }
            }
    }

internal fun Connection.mutationSettlement(paths: MutationPathSyntax): MutationRecoverySettlement =
    when (val unfinished = unfinishedEdits(paths)) {
        is UnfinishedEdits.Listed ->
            if (unfinished.edits.isEmpty()) MutationRecoverySettlement.Settled
            else MutationRecoverySettlement.Unresolved
        is UnfinishedEdits.Rejected -> MutationRecoverySettlement.Rejected(unfinished.failure)
    }

/** Each started edit that no withheld grant, resolution, receipt or rollback record ends, in a stable order. */
internal fun Connection.unfinishedEdits(paths: MutationPathSyntax): UnfinishedEdits {
    val ended =
        when (val result = endedEdits()) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> return UnfinishedEdits.Rejected(result.failure)
        }
    val started =
        when (val result = startedEdits()) {
            is Refinement.Refined -> result.value - ended
            is Refinement.Rejected -> return UnfinishedEdits.Rejected(result.failure)
        }
    val unfinished = mutableListOf<MutationPlanBinding>()
    for (binding in started) {
        when (val result = editSettlement(binding, paths)) {
            MutationRecoverySettlement.Settled -> Unit
            MutationRecoverySettlement.Unresolved -> unfinished += binding
            is MutationRecoverySettlement.Rejected -> return UnfinishedEdits.Rejected(result.failure)
        }
    }
    return UnfinishedEdits.Listed(unfinished)
}

/** Edits that ended without a receipt or a rollback record. Offline inspection applies the same rule. */
internal fun Connection.endedEdits(): Refinement<Set<MutationPlanBinding>, MutationRecoveryEvidenceFailure> =
    when (val withheld = confirmedWithheld()) {
        is Refinement.Rejected -> withheld
        is Refinement.Refined ->
            when (val resolved = resolvedEdits()) {
                is Refinement.Rejected -> resolved
                is Refinement.Refined -> Refinement.Refined(withheld.value + resolved.value)
            }
    }

/** The same rule as [unfinishedEdits] for one edit, with the way it ended. */
internal fun Connection.startedEditState(binding: MutationPlanBinding, paths: MutationPathSyntax): StartedEditState =
    when (val stored = storedResolution(binding)) {
        is Refinement.Rejected -> StartedEditState.Rejected(stored.failure)
        is Refinement.Refined ->
            when (val resolution = stored.value) {
                is StoredResolution.Current -> StartedEditState.Resolved(resolution.resolution)
                StoredResolution.None ->
                    when (val settled = editSettlement(binding, paths)) {
                        MutationRecoverySettlement.Unresolved -> StartedEditState.Unfinished
                        MutationRecoverySettlement.Settled -> settledEditState(binding)
                        is MutationRecoverySettlement.Rejected -> StartedEditState.Rejected(settled.failure)
                    }
            }
    }

/** A settled edit without a rollback record has a receipt of its new text. */
private fun Connection.settledEditState(binding: MutationPlanBinding): StartedEditState =
    when (val loaded = loadMutationRecovery(binding)) {
        is MutationRecoveryLoadResult.Found ->
            when (loaded.record) {
                is MutationRecoveryRecord.RolledBack -> StartedEditState.RolledBack
                is MutationRecoveryRecord.AppliedWritesDurable -> StartedEditState.Completed
                is MutationRecoveryRecord.PreWriteDurable,
                is MutationRecoveryRecord.RollbackIntentDurable,
                is MutationRecoveryRecord.RecoveryRequired -> corruptEditState()
            }
        is MutationRecoveryLoadResult.Absent -> corruptEditState()
        is MutationRecoveryLoadResult.Rejected -> StartedEditState.Rejected(loaded.failure)
    }

private fun Connection.startedEdits(): Refinement<List<MutationPlanBinding>, MutationRecoveryEvidenceFailure> {
    val attempts =
        if (hasMutationTable("live_change_attempt")) "SELECT identity FROM live_change_attempt UNION " else ""
    return createStatement().use { statement ->
        statement
            .executeQuery("${attempts}SELECT 'plan:' || plan_binding AS identity FROM mutation_recovery ORDER BY 1")
            .use { rows -> rows.attemptBindings() }
    }
}

private fun ResultSet.attemptBindings(): Refinement<List<MutationPlanBinding>, MutationRecoveryEvidenceFailure> {
    val bindings = mutableListOf<MutationPlanBinding>()
    while (next()) {
        when (val parsed = attemptBinding(getString(1))) {
            is Refinement.Refined -> bindings += parsed.value
            is Refinement.Rejected -> return parsed
        }
    }
    return Refinement.Refined(bindings)
}

private fun Connection.editSettlement(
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
        // The attempt was claimed, and no preimage became durable.
        is MutationRecoveryLoadResult.Absent -> MutationRecoverySettlement.Unresolved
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

private fun corruptEditState() = StartedEditState.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)

private fun corruptSettlement() = MutationRecoverySettlement.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
