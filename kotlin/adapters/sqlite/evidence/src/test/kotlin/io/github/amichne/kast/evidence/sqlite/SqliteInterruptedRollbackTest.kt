package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.verify.ChangeReceiptIdentity
import io.github.amichne.kast.change.verify.LiveChangeReceiptIssuance
import io.github.amichne.kast.change.verify.LiveChangeReceiptLookup
import io.github.amichne.kast.change.verify.LiveChangeReplay
import io.github.amichne.kast.change.verify.replay
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.MutationRecoverySettlement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Starts from a verified replace and its receipt, reserves the rollback and loses the process at one adapter boundary.
 * A fresh reader of the same database must refuse verified replay, online settlement and offline cleanup until the same
 * reservation is resolved. The completed rollback keeps the historical receipt.
 */
class SqliteInterruptedRollbackTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `a rollback lost after restoring the source never replays the verified receipt`() {
        val attempt = interrupt(MutationRecoveryFaultPoint.AFTER_TERMINAL_WRITE)
        assertArrayEquals(attempt.preimage, Files.readAllBytes(attempt.source))
        assertRefused(attempt)
        resume(attempt)
    }

    @Test
    fun `a rollback lost after its reservation and before restoration never replays the verified receipt`() {
        val attempt = interrupt(MutationRecoveryFaultPoint.AFTER_ROLLBACK_INTENT_COMMIT)
        assertArrayEquals(attempt.postimage, Files.readAllBytes(attempt.source))
        assertRefused(attempt)
        Files.write(attempt.source, attempt.preimage)
        resume(attempt)
    }

    private fun interrupt(point: MutationRecoveryFaultPoint): InterruptedRollback {
        val directory = Files.createDirectory(temporary.resolve(point.name))
        val (database, stores) = openMutationFixture(directory)
        val replace = ReplaceReceiptFixture(stores)
        val verified = replace.verified()
        assertInstanceOf(LiveChangeReceiptIssuance.Issued::class.java, stores.receipts.issueReceipt(verified))
        val plan = verified.historical.plan
        val binding = MutationPlanBinding.parse(plan.planId.value).refined()
        val applied = assertInstanceOf(MutationRecoveryRecord.AppliedWritesDurable::class.java, stores.record(binding))
        val attempt =
            InterruptedRollback(
                directory = directory,
                database = database,
                plan = plan,
                binding = binding,
                intent = MutationRecoveryRecord.reserveRollback(applied),
                receipt = verified.historical.identity,
                source = Files.write(directory.resolve("Service.kt"), replace.postimage),
                preimage = applied.preparation.plannedWrites.single().preimage.decodeAtRecoveryBoundary(),
                postimage = replace.postimage,
            )
        val crashing =
            assertInstanceOf(
                    SqliteMutationRecoveryJournalOpenResult.Opened::class.java,
                    SqliteMutationRecoveryJournal.open(database) { observed ->
                        if (observed == point) throw ProcessLost()
                    },
                )
                .journal
        // The recovery service order: reserve, restore the exact preimage, then record the terminal.
        assertThrows(ProcessLost::class.java) {
            assertInstanceOf(
                MutationRecoveryPersistResult.Durable::class.java,
                crashing.reserveRollback(attempt.intent),
            )
            Files.write(attempt.source, attempt.preimage)
            val _ = crashing.recordTerminal(attempt.intent, MutationRecoveryRecord.rolledBack(attempt.intent))
        }
        return attempt
    }

    private fun assertRefused(attempt: InterruptedRollback) {
        val source = Files.readAllBytes(attempt.source)
        val (_, reopened) = openMutationFixture(attempt.directory)
        val unresolved = reopened.record(attempt.binding)
        assertInstanceOf(MutationRecoveryRecord.RollbackIntentDurable::class.java, unresolved)
        assertEquals(attempt.intent.digest, unresolved.digest)
        assertEquals(LiveChangeReplay.Unconfirmed, reopened.replay(attempt.plan))
        assertEquals(MutationRecoverySettlement.Unresolved, reopened.inspection.settlement())
        val snapshot = Files.readAllBytes(attempt.database)
        assertEquals(
            SqliteMutationStateInspectionResult.Rejected(SqliteMutationStateInspectionFailure.UNSETTLED_MUTATION),
            inspectSqliteMutationState(attempt.database),
        )
        assertArrayEquals(snapshot, Files.readAllBytes(attempt.database))
        assertArrayEquals(source, Files.readAllBytes(attempt.source))
    }

    private fun resume(attempt: InterruptedRollback) {
        val (_, reopened) = openMutationFixture(attempt.directory)
        val intent =
            assertInstanceOf(MutationRecoveryRecord.RollbackIntentDurable::class.java, reopened.record(attempt.binding))
        assertInstanceOf(MutationRecoveryPersistResult.Durable::class.java, reopened.journal.claimRollback(intent))
        assertInstanceOf(
            MutationRecoveryPersistResult.Durable::class.java,
            reopened.journal.recordTerminal(intent, MutationRecoveryRecord.rolledBack(intent)),
        )
        val (_, settled) = openMutationFixture(attempt.directory)
        val identity = checkNotNull(ChangePlanIdentity.parse("plan:${attempt.plan.planId.value}"))
        val historical =
            assertInstanceOf(LiveChangeReceiptLookup.Found::class.java, settled.receipts.loadReceipt(identity))
        assertEquals(attempt.receipt, historical.identity)
        assertEquals(LiveChangeReplay.RolledBack, settled.replay(attempt.plan))
        assertEquals(MutationRecoverySettlement.Settled, settled.inspection.settlement())
        assertInstanceOf(
            SqliteMutationStateInspectionResult.Settled::class.java,
            inspectSqliteMutationState(attempt.database),
        )
        assertArrayEquals(attempt.preimage, Files.readAllBytes(attempt.source))
    }

    private fun SqliteHostedChangeStores.record(binding: MutationPlanBinding): MutationRecoveryRecord =
        assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, journal.load(binding)).record

    private fun SqliteHostedChangeStores.replay(plan: LiveChangePlan): LiveChangeReplay {
        val identity = checkNotNull(ChangePlanIdentity.parse("plan:${plan.planId.value}"))
        return receipts.loadReceipt(identity).replay(plan, journal::load)
    }

    private class InterruptedRollback(
        val directory: Path,
        val database: Path,
        val plan: LiveChangePlan,
        val binding: MutationPlanBinding,
        val intent: MutationRecoveryRecord.RollbackIntentDurable,
        val receipt: ChangeReceiptIdentity,
        val source: Path,
        val preimage: ByteArray,
        val postimage: ByteArray,
    )

    private class ProcessLost : Error()
}
