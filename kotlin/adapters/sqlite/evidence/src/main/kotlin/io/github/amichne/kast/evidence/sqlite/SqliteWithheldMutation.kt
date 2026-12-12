package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.apply.WithheldMutation
import io.github.amichne.kast.change.apply.matchesLivePlan
import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationHistory
import io.github.amichne.kast.change.contract.LiveChangePlanLookup
import io.github.amichne.kast.change.contract.LiveChangePlanStoreFailure
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.kernel.Refinement
import java.security.MessageDigest
import java.sql.Connection
import java.sql.ResultSet
import java.util.HexFormat

/** Created only when admission explicitly stops before a grant. Old stores retain their exact schema. */
internal const val WITHHELD_SCHEMA =
    """CREATE TABLE IF NOT EXISTS live_change_withheld (
        identity TEXT PRIMARY KEY NOT NULL REFERENCES live_change_attempt(identity),
        checkpoint_sha256 TEXT NOT NULL CHECK(length(checkpoint_sha256) = 64)
    ) WITHOUT ROWID"""

internal fun Connection.persistWithheld(
    proof: WithheldMutation
): Refinement<WithheldMutation, LiveChangePlanStoreFailure> {
    autoCommit = false
    val rejected = Refinement.Rejected(LiveChangePlanStoreFailure.CORRUPT_RECORD)
    val stored = checkpoint(proof.identity)
    if (stored !is Checkpoint.Observed || !proof.matches(stored.journal)) {
        rollback()
        return rejected
    }
    createStatement().use { it.execute(WITHHELD_SCHEMA) }
    prepareStatement("INSERT OR IGNORE INTO live_change_withheld(identity, checkpoint_sha256) VALUES (?, ?)").use {
        it.setString(1, proof.identity.value)
        it.setString(2, stored.digest)
        it.executeUpdate()
    }
    if (!hasCheckpoint(proof.identity, stored.digest)) {
        rollback()
        return rejected
    }
    commit()
    return Refinement.Refined(proof)
}

internal fun Connection.attemptHistory(identity: ChangePlanIdentity): LiveChangeApplicationHistory {
    if (hasWithheld(identity)) {
        val stored = checkpoint(identity)
        return if (stored is Checkpoint.Observed && hasCheckpoint(identity, stored.digest))
            LiveChangeApplicationHistory.Withheld
        else LiveChangeApplicationHistory.Rejected(LiveChangePlanStoreFailure.CORRUPT_RECORD)
    }
    return if (hasAttempt(identity)) LiveChangeApplicationHistory.Attempted
    else LiveChangeApplicationHistory.NeverAttempted
}

/** Inspect every stop, including ones that precede any journal row. Caller owns the read transaction. */
internal fun Connection.confirmedWithheld(): Refinement<Set<MutationPlanBinding>, MutationRecoveryEvidenceFailure> {
    if (!hasMutationTable("live_change_withheld")) return Refinement.Refined(emptySet())
    return createStatement().use { statement ->
        statement.executeQuery("SELECT identity, checkpoint_sha256 FROM live_change_withheld").use { rows ->
            readWithheld(rows)
        }
    }
}

private fun Connection.readWithheld(
    rows: ResultSet
): Refinement<Set<MutationPlanBinding>, MutationRecoveryEvidenceFailure> {
    val rejected = Refinement.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
    val withheld = mutableSetOf<MutationPlanBinding>()
    while (rows.next()) {
        val identity = ChangePlanIdentity.parse(rows.getString(1)) ?: return rejected
        val stored = checkpoint(identity)
        if (stored !is Checkpoint.Observed || stored.digest != rows.getString(2)) return rejected
        if (!withheld.add(stored.binding)) return rejected
    }
    return Refinement.Refined(java.util.Set.copyOf(withheld))
}

private sealed interface Checkpoint {
    data object Invalid : Checkpoint

    data class Observed(
        val binding: MutationPlanBinding,
        val journal: MutationRecoveryLoadResult,
        val digest: String,
    ) : Checkpoint
}

private fun Connection.checkpoint(identity: ChangePlanIdentity): Checkpoint {
    if (!hasAttempt(identity) || hasReceipt(identity)) return Checkpoint.Invalid
    val plan = loadLiveChangePlan(identity)
    if (plan !is LiveChangePlanLookup.Found) return Checkpoint.Invalid
    val binding =
        when (val parsed = MutationPlanBinding.parse(plan.plan.planId.value)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> return Checkpoint.Invalid
        }
    val journal = loadMutationRecovery(binding)
    val stage =
        when (journal) {
            is MutationRecoveryLoadResult.Absent -> "claimed"
            is MutationRecoveryLoadResult.Found -> {
                val record = journal.record
                if (record !is MutationRecoveryRecord.PreWriteDurable || !record.matchesLivePlan(plan.plan))
                    return Checkpoint.Invalid
                "prepared:${record.digest.value}"
            }
            is MutationRecoveryLoadResult.Rejected -> return Checkpoint.Invalid
        }
    val canonical = "withheld:v1:${identity.value}:$stage"
    val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()))
    return Checkpoint.Observed(binding, journal, digest)
}

private fun Connection.hasCheckpoint(identity: ChangePlanIdentity, digest: String): Boolean =
    prepareStatement("SELECT checkpoint_sha256 FROM live_change_withheld WHERE identity = ?").use {
        it.setString(1, identity.value)
        it.executeQuery().use { rows -> rows.next() && rows.getString(1) == digest }
    }

internal fun Connection.hasWithheld(identity: ChangePlanIdentity): Boolean =
    hasMutationTable("live_change_withheld") &&
        containsIdentity("SELECT 1 FROM live_change_withheld WHERE identity = ?", identity)

internal fun Connection.hasWithheld(binding: MutationPlanBinding): Boolean =
    when (val identity = ChangePlanIdentity.parse("plan:${binding.value}")) {
        null -> true
        else -> hasWithheld(identity)
    }

private fun Connection.hasAttempt(identity: ChangePlanIdentity): Boolean =
    containsIdentity("SELECT 1 FROM live_change_attempt WHERE identity = ?", identity)

private fun Connection.hasReceipt(identity: ChangePlanIdentity): Boolean =
    hasMutationTable("live_change_receipt") &&
        containsIdentity("SELECT 1 FROM live_change_receipt WHERE plan_identity = ?", identity)

private fun Connection.containsIdentity(sql: String, identity: ChangePlanIdentity): Boolean =
    prepareStatement(sql).use {
        it.setString(1, identity.value)
        it.executeQuery().use { rows -> rows.next() }
    }
