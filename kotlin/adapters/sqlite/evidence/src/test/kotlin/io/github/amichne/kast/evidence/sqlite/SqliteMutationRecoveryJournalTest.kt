package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.MutationRecoverySettlement
import java.nio.file.Path
import java.sql.DriverManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SqliteMutationRecoveryJournalTest {
    @TempDir lateinit var temporaryDirectory: Path

    @Test
    fun `settlement keeps unresolved mutation evidence across Host lifetimes`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("settlement.db")
        val first = open(database)
        assertEquals(MutationRecoverySettlement.Settled, first.settlement())
        assertDurable(first.prepare(fixture.prepared), fixture.prepared)
        assertEquals(MutationRecoverySettlement.Unresolved, open(database).settlement())
        assertDurable(first.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
        assertEquals(MutationRecoverySettlement.Unresolved, open(database).settlement())
        assertDurable(first.reserveRollback(fixture.intent), fixture.intent)
        assertEquals(MutationRecoverySettlement.Unresolved, open(database).settlement())
        assertDurable(first.recordTerminal(fixture.intent, fixture.rolledBack), fixture.rolledBack)
        assertEquals(MutationRecoverySettlement.Settled, open(database).settlement())
    }

    @Test
    fun `pre-write applied set and terminal recovery survive reopen with exact plan binding`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("recovery.db")
        val first = open(database)

        assertDurable(first.prepare(fixture.prepared), fixture.prepared)
        assertDurable(first.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
        assertDurable(first.reserveRollback(fixture.intent), fixture.intent)
        val reserved =
            assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, open(database).load(fixture.binding))
        val intent = assertInstanceOf(MutationRecoveryRecord.RollbackIntentDurable::class.java, reserved.record)
        assertEquals(fixture.applied.digest, intent.applied.digest)
        assertEquals(fixture.intent.digest, intent.digest)
        assertDurable(first.recordTerminal(fixture.intent, fixture.rolledBack), fixture.rolledBack)

        val loaded =
            assertInstanceOf(
                    MutationRecoveryLoadResult.Found::class.java,
                    open(database).load(fixture.binding),
                )
                .record
        assertInstanceOf(MutationRecoveryRecord.RolledBack::class.java, loaded)
        assertEquals(fixture.rolledBack.digest, loaded.digest)
        assertEquals(fixture.binding, loaded.binding)
    }

    @Test
    fun `crashes resolve to prior durable state or explicit recovery state`() {
        val beforePrepare = crashAt(MutationRecoveryFaultPoint.AFTER_PREPARE_WRITE)
        assertInstanceOf(MutationRecoveryLoadResult.Absent::class.java, beforePrepare.loaded)

        val afterPrepare = crashAt(MutationRecoveryFaultPoint.AFTER_PREPARE_COMMIT)
        assertInstanceOf(MutationRecoveryRecord.PreWriteDurable::class.java, afterPrepare.record())

        val beforeApplied = crashAt(MutationRecoveryFaultPoint.AFTER_APPLIED_WRITE)
        assertInstanceOf(MutationRecoveryRecord.PreWriteDurable::class.java, beforeApplied.record())

        val afterApplied = crashAt(MutationRecoveryFaultPoint.AFTER_APPLIED_COMMIT)
        assertInstanceOf(MutationRecoveryRecord.AppliedWritesDurable::class.java, afterApplied.reopened())
        assertInstanceOf(MutationRecoveryRecord.RecoveryRequired::class.java, afterApplied.record())

        // Losing the reservation before commit leaves the applied claim, so no source may have been touched.
        val beforeIntent = crashAt(MutationRecoveryFaultPoint.AFTER_ROLLBACK_INTENT_WRITE)
        assertInstanceOf(MutationRecoveryRecord.AppliedWritesDurable::class.java, beforeIntent.reopened())
        assertInstanceOf(MutationRecoveryRecord.RecoveryRequired::class.java, beforeIntent.record())

        val afterIntent = crashAt(MutationRecoveryFaultPoint.AFTER_ROLLBACK_INTENT_COMMIT)
        assertInstanceOf(MutationRecoveryRecord.RollbackIntentDurable::class.java, afterIntent.reopened())
        assertInstanceOf(MutationRecoveryRecord.RecoveryRequired::class.java, afterIntent.record())

        // The source may already be restored here; the journal must not fall back to the applied claim.
        val beforeTerminal = crashAt(MutationRecoveryFaultPoint.AFTER_TERMINAL_WRITE)
        assertInstanceOf(MutationRecoveryRecord.RollbackIntentDurable::class.java, beforeTerminal.reopened())
        assertInstanceOf(MutationRecoveryRecord.RecoveryRequired::class.java, beforeTerminal.record())

        val afterTerminal = crashAt(MutationRecoveryFaultPoint.AFTER_TERMINAL_COMMIT)
        assertInstanceOf(MutationRecoveryRecord.RolledBack::class.java, afterTerminal.reopened())
        assertInstanceOf(MutationRecoveryRecord.RolledBack::class.java, afterTerminal.record())
    }

    @Test
    fun `tampered durable record fails closed`() {
        val fixture = MutationRecoveryEvidenceFixture()
        val database = temporaryDirectory.resolve("tampered.db")
        assertDurable(open(database).prepare(fixture.prepared), fixture.prepared)
        DriverManager.getConnection("jdbc:sqlite:$database").use { connection ->
            connection.prepareStatement("UPDATE mutation_recovery SET record_digest = ? WHERE plan_binding = ?").use {
                statement ->
                statement.setString(1, "0".repeat(64))
                statement.setString(2, fixture.binding.value)
                statement.executeUpdate()
            }
        }

        val loaded = open(database).load(fixture.binding)

        assertEquals(
            MutationRecoveryEvidenceFailure.CORRUPT_RECORD,
            assertInstanceOf(MutationRecoveryLoadResult.Rejected::class.java, loaded).failure,
        )
    }

    @Test
    fun `recovery ordinals must be exact SQLite integers without narrowing`() {
        val fixture = MutationRecoveryEvidenceFixture()
        for (table in listOf("mutation_recovery_planned_write", "mutation_recovery_applied_write")) {
            val database = temporaryDirectory.resolve("$table.db")
            val journal = open(database)
            assertDurable(journal.prepare(fixture.prepared), fixture.prepared)
            assertDurable(journal.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
            for (ordinal in listOf(4294967296L, 0.5, "0bad")) {
                overwriteOrdinal(database, table, ordinal)
                val loaded = open(database).load(fixture.binding)
                assertEquals(
                    MutationRecoveryEvidenceFailure.CORRUPT_RECORD,
                    assertInstanceOf(MutationRecoveryLoadResult.Rejected::class.java, loaded).failure,
                )
            }
        }
    }

    private fun overwriteOrdinal(database: Path, table: String, ordinal: Any) {
        DriverManager.getConnection("jdbc:sqlite:$database").use { connection ->
            connection.prepareStatement("UPDATE $table SET ordinal = ?").use { statement ->
                statement.setObject(1, ordinal)
                assertEquals(1, statement.executeUpdate())
            }
        }
    }

    private fun crashAt(point: MutationRecoveryFaultPoint): CrashObservation {
        val fixture = MutationRecoveryEvidenceFixture(point.ordinal.toString(16).first())
        val database = temporaryDirectory.resolve("crash-${point.name}.db")
        val baseline = open(database)
        val reached = point.ordinal
        if (reached >= MutationRecoveryFaultPoint.AFTER_APPLIED_WRITE.ordinal)
            assertDurable(baseline.prepare(fixture.prepared), fixture.prepared)
        if (reached >= MutationRecoveryFaultPoint.AFTER_ROLLBACK_INTENT_WRITE.ordinal)
            assertDurable(baseline.recordApplied(fixture.prepared, fixture.applied), fixture.applied)
        if (reached >= MutationRecoveryFaultPoint.AFTER_TERMINAL_WRITE.ordinal)
            assertDurable(baseline.reserveRollback(fixture.intent), fixture.intent)
        val crashing =
            open(database) { observed ->
                if (observed == point) throw SimulatedCrash()
            }
        try {
            writeThrough(point, crashing, fixture)
        } catch (_: SimulatedCrash) {
            // Simulates abrupt process loss at one exact adapter boundary.
        }
        val reopened = open(database)
        val loaded = reopened.load(fixture.binding)
        val resolved =
            when (loaded) {
                is MutationRecoveryLoadResult.Found ->
                    when (val record = loaded.record) {
                        is MutationRecoveryRecord.AppliedWritesDurable -> {
                            assertDurable(reopened.reserveRollback(fixture.intent), fixture.intent)
                            resolve(reopened, fixture)
                        }
                        is MutationRecoveryRecord.RollbackIntentDurable -> {
                            assertEquals(fixture.intent.digest, record.digest)
                            resolve(reopened, fixture)
                        }
                        is MutationRecoveryRecord.PreWriteDurable,
                        is MutationRecoveryRecord.RolledBack,
                        is MutationRecoveryRecord.RecoveryRequired -> loaded
                    }
                is MutationRecoveryLoadResult.Absent,
                is MutationRecoveryLoadResult.Rejected -> loaded
            }
        return CrashObservation(loaded, resolved)
    }

    private fun writeThrough(
        point: MutationRecoveryFaultPoint,
        crashing: SqliteMutationRecoveryJournal,
        fixture: MutationRecoveryEvidenceFixture,
    ) {
        when (point) {
            MutationRecoveryFaultPoint.AFTER_PREPARE_WRITE,
            MutationRecoveryFaultPoint.AFTER_PREPARE_COMMIT -> {
                val _ = crashing.prepare(fixture.prepared)
            }
            MutationRecoveryFaultPoint.AFTER_APPLIED_WRITE,
            MutationRecoveryFaultPoint.AFTER_APPLIED_COMMIT -> {
                val _ = crashing.recordApplied(fixture.prepared, fixture.applied)
            }
            MutationRecoveryFaultPoint.AFTER_ROLLBACK_INTENT_WRITE,
            MutationRecoveryFaultPoint.AFTER_ROLLBACK_INTENT_COMMIT -> {
                val _ = crashing.reserveRollback(fixture.intent)
            }
            MutationRecoveryFaultPoint.AFTER_TERMINAL_WRITE,
            MutationRecoveryFaultPoint.AFTER_TERMINAL_COMMIT -> {
                val _ = crashing.recordTerminal(fixture.intent, fixture.rolledBack)
            }
            MutationRecoveryFaultPoint.AFTER_RECOVERY_ROW_READ -> error("A read leaves no durable crash outcome")
        }
    }

    private fun resolve(
        journal: SqliteMutationRecoveryJournal,
        fixture: MutationRecoveryEvidenceFixture,
    ): MutationRecoveryLoadResult {
        assertDurable(journal.recordTerminal(fixture.intent, fixture.recoveryRequired), fixture.recoveryRequired)
        return journal.load(fixture.binding)
    }

    private fun open(
        database: Path,
        injector: MutationRecoveryFaultInjector = MutationRecoveryFaultInjector.Disabled,
    ): SqliteMutationRecoveryJournal =
        assertInstanceOf(
                SqliteMutationRecoveryJournalOpenResult.Opened::class.java,
                SqliteMutationRecoveryJournal.open(database, injector),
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

    private data class CrashObservation(
        val loaded: MutationRecoveryLoadResult,
        val resolved: MutationRecoveryLoadResult,
    ) {
        fun reopened(): MutationRecoveryRecord =
            assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, loaded).record

        fun record(): MutationRecoveryRecord =
            assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, resolved).record
    }

    private class SimulatedCrash : Error()
}
