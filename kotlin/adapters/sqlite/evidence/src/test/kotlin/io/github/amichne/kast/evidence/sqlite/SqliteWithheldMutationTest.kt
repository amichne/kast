package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.apply.LiveMutationPreparation
import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationClaim
import io.github.amichne.kast.change.contract.LiveChangeApplicationHistory
import io.github.amichne.kast.change.contract.LiveChangePlanStoreFailure
import io.github.amichne.kast.change.verify.LiveChangeReceiptLookup
import io.github.amichne.kast.evidence.contract.AppliedRecoveryWriteSet
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.MutationRecoverySettlement
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SqliteWithheldMutationTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `owner retirement at claim permanently withholds the write before preparation`() {
        inspectRetirement(RetirementWindow.CLAIM)
    }

    @Test
    fun `owner retirement after journal creation keeps the exact prepared evidence without granting a write`() {
        inspectRetirement(RetirementWindow.PREPARE)
    }

    @Test
    fun `a skipped checkpoint write cannot acknowledge either stop or release an attempt`() {
        for (window in RetirementWindow.entries) {
            val directory = Files.createDirectory(temporary.resolve(window.name))
            val (database, stores) = openMutationFixture(directory)
            execute(database, WITHHELD_SCHEMA)
            execute(
                database,
                "CREATE TRIGGER skip_stop BEFORE INSERT ON live_change_withheld BEGIN SELECT RAISE(IGNORE); END",
            )
            val identity = ReplaceReceiptFixture(stores).interrupt(window, LiveMutationPreparation.AttemptInterrupted)
            execute(database, "DROP TRIGGER skip_stop")
            val (_, reopened) = openMutationFixture(directory)
            assertEquals(LiveChangeApplicationClaim.AlreadyAttempted, reopened.attempts.claimApplication(identity))
            assertEquals(LiveChangeApplicationHistory.Attempted, reopened.attempts.applicationHistory(identity))
            assertEquals(MutationRecoverySettlement.Unresolved, reopened.inspection.settlement())
            val snapshot = Files.readAllBytes(database)
            assertEquals(
                SqliteMutationStateInspectionResult.Rejected(SqliteMutationStateInspectionFailure.UNSETTLED_MUTATION),
                inspectSqliteMutationState(database),
            )
            assertArrayEquals(snapshot, Files.readAllBytes(database))
        }
    }

    private fun execute(database: Path, sql: String) {
        DriverManager.getConnection("jdbc:sqlite:$database").use { connection ->
            connection.createStatement().use { it.execute(sql) }
        }
    }

    private fun inspectRetirement(window: RetirementWindow) {
        val (database, stores) = openMutationFixture(temporary)
        val attempt = ReplaceReceiptFixture(stores)
        val identity = attempt.interrupt(window)
        val (_, reopened) = openMutationFixture(temporary)
        assertEquals(LiveChangeApplicationClaim.AlreadyAttempted, reopened.attempts.claimApplication(identity))
        assertEquals(LiveChangeApplicationHistory.Withheld, reopened.attempts.applicationHistory(identity))
        val binding = MutationPlanBinding.parse(identity.value.removePrefix("plan:")).refined()
        val observed = reopened.journal.load(binding)
        when (window) {
            RetirementWindow.CLAIM -> assertEquals(MutationRecoveryLoadResult.Absent(binding), observed)
            RetirementWindow.PREPARE -> {
                val stored = assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, observed)
                val prepared = assertInstanceOf(MutationRecoveryRecord.PreWriteDurable::class.java, stored.record)
                val writes = prepared.preparation.plannedWrites
                val applied = AppliedRecoveryWriteSet.admit(writes, listOf(writes.single().source)).refined()
                val next = MutationRecoveryRecord.recordApplied(prepared, applied).refined()
                assertEquals(
                    MutationRecoveryPersistResult.Rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH),
                    reopened.journal.recordApplied(prepared, next),
                )
            }
        }
        assertEquals(LiveChangeReceiptLookup.Missing, reopened.receipts.loadReceipt(identity))
        assertEquals(MutationRecoverySettlement.Settled, reopened.inspection.settlement())
        val snapshot = Files.readAllBytes(database)
        assertInstanceOf(SqliteMutationStateInspectionResult.Settled::class.java, inspectSqliteMutationState(database))
        assertArrayEquals(snapshot, Files.readAllBytes(database))
    }

    @Test
    fun `a mismatched stop digest cannot settle an interrupted attempt`() {
        val (database, stores) = openMutationFixture(temporary)
        val identity = ReplaceReceiptFixture(stores).interrupt(RetirementWindow.PREPARE)
        DriverManager.getConnection("jdbc:sqlite:$database").use { connection ->
            connection.prepareStatement("UPDATE live_change_withheld SET checkpoint_sha256 = ?").use {
                it.setString(1, "0".repeat(64))
                assertEquals(1, it.executeUpdate())
            }
        }
        assertInvalidStop(database, identity)
    }

    @Test
    fun `a prepared stop cannot hide recorded writes`() {
        val (database, stores) = openMutationFixture(temporary)
        val identity = ReplaceReceiptFixture(stores).interrupt(RetirementWindow.PREPARE)
        execute(
            database,
            """INSERT INTO mutation_recovery_applied_write(plan_binding, ordinal, source_path)
               SELECT plan_binding, ordinal, source_path FROM mutation_recovery_planned_write""",
        )
        assertInvalidStop(database, identity)
    }

    @Test
    fun `a claim stop cannot hide orphan writes`() {
        val (database, stores) = openMutationFixture(temporary)
        val identity = ReplaceReceiptFixture(stores).interrupt(RetirementWindow.CLAIM)
        execute(
            database,
            """INSERT INTO mutation_recovery_applied_write(plan_binding, ordinal, source_path)
               SELECT plan_id, 0, 'src/Main.kt' FROM live_change_plan""",
        )
        assertInvalidStop(database, identity)
    }

    private fun assertInvalidStop(database: Path, identity: ChangePlanIdentity) {
        val (_, reopened) = openMutationFixture(temporary)
        assertEquals(
            LiveChangeApplicationHistory.Rejected(LiveChangePlanStoreFailure.CORRUPT_RECORD),
            reopened.attempts.applicationHistory(identity),
        )
        assertEquals(
            MutationRecoverySettlement.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD),
            reopened.inspection.settlement(),
        )
        val snapshot = Files.readAllBytes(database)
        assertEquals(
            SqliteMutationStateInspectionResult.Rejected(SqliteMutationStateInspectionFailure.RECORD_REJECTED),
            inspectSqliteMutationState(database),
        )
        assertArrayEquals(snapshot, Files.readAllBytes(database))
    }
}
