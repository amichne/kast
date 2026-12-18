package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import java.sql.Connection

/**
 * Writes, moves and resolves the rollback reservation row for one holder. The journal owns each transaction; a
 * reservation names the process that holds it, and only that holder may resolve it.
 */
internal class SqliteRollbackReservations(
    private val faults: MutationRecoveryFaultInjector,
    private val ownership: MutationRecoveryOwnership,
) {
    /** An existing reservation belongs to another owner or an earlier attempt; it is never shared. */
    fun Connection.reserve(
        current: MutationRecoveryLoadResult,
        record: MutationRecoveryRecord.RollbackIntentDurable,
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.RollbackIntentDurable> =
        when (current) {
            is MutationRecoveryLoadResult.Found ->
                if (current.record.digest == record.applied.digest) persistRollbackIntent(record)
                else rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH)
            is MutationRecoveryLoadResult.Absent -> rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH)
            is MutationRecoveryLoadResult.Rejected -> rejected(current.failure)
        }

    fun Connection.claim(
        current: MutationRecoveryLoadResult,
        record: MutationRecoveryRecord.RollbackIntentDurable,
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.RollbackIntentDurable> =
        when (current) {
            is MutationRecoveryLoadResult.Found ->
                if (current.record.digest == record.digest) claimHeldReservation(record)
                else rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH)
            is MutationRecoveryLoadResult.Absent -> rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH)
            is MutationRecoveryLoadResult.Rejected -> rejected(current.failure)
        }

    private fun Connection.claimHeldReservation(
        record: MutationRecoveryRecord.RollbackIntentDurable
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.RollbackIntentDurable> =
        when (val holder = reservationHolder(record)) {
            StoredReservationHolder.Malformed -> rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
            is StoredReservationHolder.Held ->
                when (ownership.standing(holder.owner)) {
                    ReservationStanding.CURRENT -> MutationRecoveryPersistResult.Durable(record)
                    ReservationStanding.LIVE -> rejected(MutationRecoveryEvidenceFailure.RESERVATION_HELD)
                    ReservationStanding.GONE -> takeOver(record, holder.owner)
                }
        }

    private fun Connection.reservationHolder(record: MutationRecoveryRecord.RollbackIntentDurable) =
        prepareStatement("SELECT owner FROM mutation_recovery_rollback_intent WHERE plan_binding = ?").use { statement
            ->
            statement.setString(1, record.binding.value)
            statement.executeQuery().use { rows ->
                if (rows.next()) MutationRecoveryOwner.parse(rows.getString(1).orEmpty())
                else StoredReservationHolder.Malformed
            }
        }

    /** Moves the reservation only from the holder this transaction proved gone, so two takers cannot both win. */
    private fun Connection.takeOver(
        record: MutationRecoveryRecord.RollbackIntentDurable,
        gone: MutationRecoveryOwner,
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.RollbackIntentDurable> {
        val moved =
            prepareStatement(
                    """UPDATE mutation_recovery_rollback_intent SET owner = ?
                WHERE plan_binding = ? AND intent_digest = ? AND owner = ?"""
                )
                .use { statement ->
                    statement.setString(1, ownership.current.spelling)
                    statement.setString(2, record.binding.value)
                    statement.setString(3, record.digest.value)
                    statement.setString(4, gone.spelling)
                    statement.executeUpdate()
                }
        if (moved != 1) return rejected(MutationRecoveryEvidenceFailure.RESERVATION_HELD)
        commit()
        return MutationRecoveryPersistResult.Durable(record)
    }

    /** Inserts the reservation only while the applied row still holds the exact digest it was derived from. */
    private fun Connection.persistRollbackIntent(
        record: MutationRecoveryRecord.RollbackIntentDurable
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.RollbackIntentDurable> {
        createStatement().use { it.execute(MUTATION_RECOVERY_ROLLBACK_INTENT_SCHEMA) }
        val inserted =
            prepareStatement(
                    """INSERT OR IGNORE INTO mutation_recovery_rollback_intent(
                    plan_binding, applied_digest, intent_digest, owner
                ) SELECT plan_binding, record_digest, ?, ? FROM mutation_recovery
                WHERE plan_binding = ? AND stage = 'APPLIED_WRITES_DURABLE'
                    AND state_version = 1 AND record_digest = ?"""
                )
                .use { statement ->
                    statement.setString(1, record.digest.value)
                    statement.setString(2, ownership.current.spelling)
                    statement.setString(3, record.binding.value)
                    statement.setString(4, record.applied.digest.value)
                    statement.executeUpdate()
                }
        if (inserted != 1) {
            return rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH)
        }
        faults.observe(MutationRecoveryFaultPoint.AFTER_ROLLBACK_INTENT_WRITE)
        commit()
        faults.observe(MutationRecoveryFaultPoint.AFTER_ROLLBACK_INTENT_COMMIT)
        return MutationRecoveryPersistResult.Durable(record)
    }

    /** Deletes the exact reservation only while this process holds it, so a taken-over holder is fenced. */
    fun Connection.resolve(prior: MutationRecoveryRecord.RollbackIntentDurable): Int {
        val resolved =
            prepareStatement(
                    """DELETE FROM mutation_recovery_rollback_intent
                WHERE plan_binding = ? AND applied_digest = ? AND intent_digest = ? AND owner = ?"""
                )
                .use { statement ->
                    statement.setString(1, prior.binding.value)
                    statement.setString(2, prior.applied.digest.value)
                    statement.setString(3, prior.digest.value)
                    statement.setString(4, ownership.current.spelling)
                    statement.executeUpdate()
                }
        return resolved
    }
}
