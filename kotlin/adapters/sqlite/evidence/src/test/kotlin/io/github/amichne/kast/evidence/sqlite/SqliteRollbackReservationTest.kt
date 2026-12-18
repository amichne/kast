package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import java.nio.file.Path
import java.sql.DriverManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A rollback reservation is exclusive, exact, resolved only with its terminal record and absent from older stores. */
class SqliteRollbackReservationTest {
    @TempDir lateinit var temporaryDirectory: Path

    @Test
    fun `only one owner reserves a rollback and only for the exact applied digest`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("exclusive.db")
        val first = open(database)
        val second = open(database)
        assertDurable(first.prepare(fixture.prepared), fixture.prepared)
        assertRejected(
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH,
            first.reserveRollback(fixture.intent),
        )
        assertEquals(MutationRecoveryRecord.PreWriteDurable::class.java, open(database).current(fixture).javaClass)
        assertDurable(first.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
        assertDurable(first.reserveRollback(fixture.intent), fixture.intent)
        assertRejected(
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH,
            second.reserveRollback(fixture.intent),
        )
        assertRejected(
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH,
            first.reserveRollback(fixture.intent),
        )
        assertEquals(fixture.intent.digest, open(database).current(fixture).digest)
    }

    @Test
    fun `a terminal record requires and resolves the exact reservation`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("terminal.db")
        val journal = open(database)
        assertDurable(journal.prepare(fixture.prepared), fixture.prepared)
        assertDurable(journal.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
        assertRejected(
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH,
            journal.recordTerminal(fixture.intent, fixture.rolledBack),
        )
        assertEquals(fixture.applied.digest, open(database).current(fixture).digest)
        assertDurable(journal.reserveRollback(fixture.intent), fixture.intent)
        assertDurable(open(database).recordTerminal(fixture.intent, fixture.recoveryRequired), fixture.recoveryRequired)
        // A lost acknowledgement may repeat the same terminal; a different outcome is refused.
        assertDurable(journal.recordTerminal(fixture.intent, fixture.recoveryRequired), fixture.recoveryRequired)
        assertRejected(
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH,
            journal.recordTerminal(fixture.intent, fixture.rolledBack),
        )
        assertEquals(0, rows(database, "mutation_recovery_rollback_intent"))
        assertEquals(fixture.recoveryRequired.digest, open(database).current(fixture).digest)
    }

    @Test
    fun `a tampered or misplaced reservation fails closed`() {
        val tampered = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("tampered-intent.db")
        val journal = open(database)
        assertDurable(journal.prepare(tampered.prepared), tampered.prepared)
        assertDurable(journal.recordApplied(tampered.prepared, tampered.applied), tampered.applied)
        assertDurable(journal.reserveRollback(tampered.intent), tampered.intent)
        execute(database, "UPDATE mutation_recovery_rollback_intent SET intent_digest = '${"0".repeat(64)}'")
        assertRejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD, open(database).load(tampered.binding))

        val misplaced = MutationRecoveryEvidenceFixture('b')
        assertDurable(journal.prepare(misplaced.prepared), misplaced.prepared)
        execute(
            database,
            "INSERT INTO mutation_recovery_rollback_intent VALUES " +
                "('${misplaced.binding.value}', '${misplaced.prepared.digest.value}', '${"1".repeat(64)}', 'pid:1:1')",
        )
        assertRejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD, open(database).load(misplaced.binding))
    }

    @Test
    fun `a store written before reservations reopens unchanged and reserves on demand`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("legacy.db")
        val legacy = open(database)
        assertDurable(legacy.prepare(fixture.prepared), fixture.prepared)
        assertDurable(legacy.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
        // An earlier release resolved rollback directly from the applied row.
        val rolledBack = MutationRecoveryEvidenceFixture('c')
        assertDurable(legacy.prepare(rolledBack.prepared), rolledBack.prepared)
        assertDurable(legacy.recordApplied(rolledBack.prepared, rolledBack.applied), rolledBack.applied)
        execute(
            database,
            "UPDATE mutation_recovery SET stage = 'ROLLED_BACK', state_version = 2, " +
                "record_digest = '${rolledBack.rolledBack.digest.value}' " +
                "WHERE plan_binding = '${rolledBack.binding.value}'",
        )
        val reopened = open(database)
        assertEquals(false, hasTable(database, "mutation_recovery_rollback_intent"))
        assertEquals(rolledBack.rolledBack.digest, reopened.current(rolledBack).digest)
        assertEquals(fixture.applied.digest, reopened.current(fixture).digest)
        assertDurable(reopened.reserveRollback(fixture.intent), fixture.intent)
        assertEquals(fixture.intent.digest, open(database).current(fixture).digest)
    }

    private fun SqliteMutationRecoveryJournal.current(
        fixture: MutationRecoveryEvidenceFixture
    ): MutationRecoveryRecord =
        assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, load(fixture.binding)).record

    private fun assertRejected(failure: MutationRecoveryEvidenceFailure, result: Any) {
        when (result) {
            is MutationRecoveryPersistResult.Rejected -> assertEquals(failure, result.failure)
            is MutationRecoveryLoadResult.Rejected -> assertEquals(failure, result.failure)
            else -> throw AssertionError("Expected $failure, got $result")
        }
    }

    private fun execute(database: Path, sql: String) {
        DriverManager.getConnection("jdbc:sqlite:$database").use { connection ->
            connection.createStatement().use { it.execute(sql) }
        }
    }

    private fun rows(database: Path, table: String): Int =
        DriverManager.getConnection("jdbc:sqlite:$database").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT COUNT(*) FROM $table").use { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            }
        }

    private fun hasTable(database: Path, table: String): Boolean =
        DriverManager.getConnection("jdbc:sqlite:$database").use { connection ->
            connection.prepareStatement("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?").use {
                it.setString(1, table)
                it.executeQuery().use { rows -> rows.next() }
            }
        }

    @Test
    fun `a load that races the terminal commit reads one snapshot`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("snapshot.db")
        val writer = open(database)
        assertDurable(writer.prepare(fixture.prepared), fixture.prepared)
        assertDurable(writer.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
        assertDurable(writer.reserveRollback(fixture.intent), fixture.intent)
        var committed = false
        val reader =
            open(database) { point ->
                if (point == MutationRecoveryFaultPoint.AFTER_RECOVERY_ROW_READ && !committed) {
                    committed = true
                    assertDurable(writer.recordTerminal(fixture.intent, fixture.rolledBack), fixture.rolledBack)
                }
            }
        val raced = assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, reader.load(fixture.binding))
        assertEquals(true, committed)
        // The applied claim never existed in any committed state after the reservation.
        assertEquals(fixture.intent.digest, raced.record.digest)
        assertEquals(fixture.rolledBack.digest, open(database).current(fixture).digest)
    }

    private fun open(
        database: Path,
        faults: MutationRecoveryFaultInjector = MutationRecoveryFaultInjector.Disabled,
    ): SqliteMutationRecoveryJournal =
        assertInstanceOf(
                SqliteMutationRecoveryJournalOpenResult.Opened::class.java,
                SqliteMutationRecoveryJournal.open(database, faults),
            )
            .journal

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
