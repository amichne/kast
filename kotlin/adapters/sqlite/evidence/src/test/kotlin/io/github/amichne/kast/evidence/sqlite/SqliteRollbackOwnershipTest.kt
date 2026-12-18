package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Two owners can never both act on one reservation: only a holder proven gone is taken over, and only once. */
class SqliteRollbackOwnershipTest {
    @TempDir lateinit var temporaryDirectory: Path

    private val first = owner(1)
    private val second = owner(2)
    private val third = owner(3)

    @Test
    fun `a live holder keeps its reservation against another owner`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("live.db")
        val holder = open(database, ScriptedOwnership(first, live = setOf(first, second)))
        val other = open(database, ScriptedOwnership(second, live = setOf(first, second)))
        reserved(holder, fixture)

        assertRejected(MutationRecoveryEvidenceFailure.RESERVATION_HELD, other.claimRollback(fixture.intent))
        assertRejected(
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH,
            other.recordTerminal(fixture.intent, fixture.recoveryRequired),
        )
        assertEquals(fixture.intent.digest, holder.current(fixture).digest)
        assertDurable(holder.claimRollback(fixture.intent), fixture.intent)
        assertDurable(holder.recordTerminal(fixture.intent, fixture.rolledBack), fixture.rolledBack)
    }

    @Test
    fun `a gone holder is taken over once and can no longer resolve the reservation`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("gone.db")
        val gone = open(database, ScriptedOwnership(first, live = setOf(first)))
        reserved(gone, fixture)
        val taker = open(database, ScriptedOwnership(second, live = setOf(second)))
        val late = open(database, ScriptedOwnership(third, live = setOf(second, third)))

        assertDurable(taker.claimRollback(fixture.intent), fixture.intent)
        assertRejected(MutationRecoveryEvidenceFailure.RESERVATION_HELD, late.claimRollback(fixture.intent))
        assertRejected(
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH,
            gone.recordTerminal(fixture.intent, fixture.recoveryRequired),
        )
        assertDurable(taker.recordTerminal(fixture.intent, fixture.rolledBack), fixture.rolledBack)
        assertEquals(fixture.rolledBack.digest, taker.current(fixture).digest)
    }

    @Test
    fun `a claim requires the exact unresolved reservation`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("claim.db")
        val journal = open(database, ScriptedOwnership(first, live = setOf(first)))
        assertDurable(journal.prepare(fixture.prepared), fixture.prepared)
        assertDurable(journal.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
        assertRejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH, journal.claimRollback(fixture.intent))
        assertDurable(journal.reserveRollback(fixture.intent), fixture.intent)
        assertDurable(journal.recordTerminal(fixture.intent, fixture.rolledBack), fixture.rolledBack)
        assertRejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH, journal.claimRollback(fixture.intent))
    }

    private fun reserved(journal: SqliteMutationRecoveryJournal, fixture: MutationRecoveryEvidenceFixture) {
        assertDurable(journal.prepare(fixture.prepared), fixture.prepared)
        assertDurable(journal.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
        assertDurable(journal.reserveRollback(fixture.intent), fixture.intent)
    }

    private class ScriptedOwnership(
        override val current: MutationRecoveryOwner,
        private val live: Set<MutationRecoveryOwner>,
    ) : MutationRecoveryOwnership {
        override fun standing(holder: MutationRecoveryOwner): ReservationStanding =
            when (holder) {
                current -> ReservationStanding.CURRENT
                in live -> ReservationStanding.LIVE
                else -> ReservationStanding.GONE
            }
    }

    private fun owner(pid: Long) = MutationRecoveryOwner(pid, ProcessStart.Known(pid * 1000))

    private fun SqliteMutationRecoveryJournal.current(
        fixture: MutationRecoveryEvidenceFixture
    ): MutationRecoveryRecord =
        assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, load(fixture.binding)).record

    private fun open(database: Path, ownership: MutationRecoveryOwnership): SqliteMutationRecoveryJournal =
        assertInstanceOf(
                SqliteMutationRecoveryJournalOpenResult.Opened::class.java,
                SqliteMutationRecoveryJournal.open(database, ownership, MutationRecoveryFaultInjector.Disabled),
            )
            .journal

    private fun assertRejected(failure: MutationRecoveryEvidenceFailure, result: MutationRecoveryPersistResult<*>) {
        assertEquals(failure, assertInstanceOf(MutationRecoveryPersistResult.Rejected::class.java, result).failure)
    }

    private fun assertDurable(
        result: MutationRecoveryPersistResult<MutationRecoveryRecord>,
        expected: MutationRecoveryRecord,
    ) {
        assertEquals(
            expected.digest,
            assertInstanceOf(MutationRecoveryPersistResult.Durable::class.java, result).record.digest,
        )
    }
}
