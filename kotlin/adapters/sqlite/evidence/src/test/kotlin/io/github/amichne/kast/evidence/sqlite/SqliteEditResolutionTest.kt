package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.apply.LiveMutationPreparation
import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.verify.LiveChangeReceiptIssuance
import io.github.amichne.kast.evidence.contract.AppliedRecoveryWriteSet
import io.github.amichne.kast.evidence.contract.EditCheckpoint
import io.github.amichne.kast.evidence.contract.EditResolution
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.MutationRecoverySettlement
import io.github.amichne.kast.evidence.contract.RecoveryRequirement
import io.github.amichne.kast.evidence.contract.StartedEditState
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** An interrupted edit keeps its workspace unsettled until a resolution of its exact journal state ends it. */
class SqliteEditResolutionTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `an edit that stopped before its preimage was durable ends without a write`() {
        val edit = interrupt(RetirementWindow.CLAIM)
        assertEquals(MutationRecoveryLoadResult.Absent(edit.binding), edit.stores.journal.load(edit.binding))
        assertUnfinished(edit)
        assertEquals(
            Refinement.Refined(Unit),
            edit.stores.resolutions.resolve(edit.binding, EditCheckpoint.Claimed, EditResolution.NOT_WRITTEN),
        )
        assertEnded(edit, EditResolution.NOT_WRITTEN)
    }

    @Test
    fun `each decision about a recorded edit ends it`() {
        for (resolution in EditResolution.entries) {
            val edit = interrupt(RetirementWindow.PREPARE, Files.createDirectory(temporary.resolve(resolution.name)))
            assertUnfinished(edit)
            assertEquals(
                Refinement.Refined(Unit),
                edit.stores.resolutions.resolve(edit.binding, edit.recorded(), resolution),
            )
            assertEnded(edit, resolution)
        }
    }

    @Test
    fun `a decision on another journal state changes nothing`() {
        val edit = interrupt(RetirementWindow.PREPARE)
        val before = Files.readAllBytes(edit.database)
        assertEquals(
            Refinement.Rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH),
            edit.stores.resolutions.resolve(edit.binding, EditCheckpoint.Claimed, EditResolution.NOT_WRITTEN),
        )
        assertArrayEquals(before, Files.readAllBytes(edit.database))
        assertUnfinished(edit)
    }

    @Test
    fun `a later journal state makes the earlier decision void`() {
        val edit = interrupt(RetirementWindow.PREPARE)
        val _ = edit.stores.resolutions.resolve(edit.binding, edit.recorded(), EditResolution.CONTENT_KEPT)
        val prepared = assertInstanceOf(MutationRecoveryRecord.PreWriteDurable::class.java, edit.record())
        val writes = prepared.preparation.plannedWrites
        val applied = AppliedRecoveryWriteSet.admit(writes, listOf(writes.single().source)).refined()
        val _ =
            edit.stores.journal.recordApplied(
                prepared,
                MutationRecoveryRecord.recordApplied(prepared, applied).refined(),
            )
        assertUnfinished(edit)
        assertEquals(
            Refinement.Refined(Unit),
            edit.stores.resolutions.resolve(edit.binding, edit.recorded(), EditResolution.ORIGINAL_WRITTEN),
        )
        assertEnded(edit, EditResolution.ORIGINAL_WRITTEN)
    }

    /** The answer of an edit names its plan, so a user can also ask to restore an edit that did not stop. */
    @Test
    fun `an edit with a receipt or a rollback is not unfinished`() {
        val (_, stores) = openMutationFixture(temporary)
        val verified = ReplaceReceiptFixture(stores).verified()
        val binding = MutationPlanBinding.parse(verified.historical.plan.planId.value).refined()
        assertEquals(StartedEditState.Unfinished, stores.resolutions.stateOf(binding))
        assertInstanceOf(LiveChangeReceiptIssuance.Issued::class.java, stores.receipts.issueReceipt(verified))
        assertEquals(StartedEditState.Completed, stores.resolutions.stateOf(binding))
        val found = assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, stores.journal.load(binding))
        val _ =
            stores.journal.recordRollback(
                assertInstanceOf(MutationRecoveryRecord.AppliedWritesDurable::class.java, found.record)
            )
        assertEquals(StartedEditState.RolledBack, stores.resolutions.stateOf(binding))
    }

    /** The undo of a completed edit can fail in its write. Its receipt must not make the open record look damaged. */
    @Test
    fun `a completed edit whose undo failed is unfinished until a later restore ends it`() {
        val (database, stores) = openMutationFixture(temporary)
        val verified = ReplaceReceiptFixture(stores).verified()
        val _ = stores.receipts.issueReceipt(verified)
        val edit =
            InterruptedEdit(
                database,
                stores,
                checkNotNull(ChangePlanIdentity.parse("plan:${verified.historical.plan.planId.value}")),
            )
        val applied = assertInstanceOf(MutationRecoveryRecord.AppliedWritesDurable::class.java, edit.record())
        val intent = MutationRecoveryRecord.reserveRollback(applied)
        val _ = stores.journal.reserveRollback(intent)
        val failed = MutationRecoveryRecord.recoveryRequired(intent, RecoveryRequirement.ROLLBACK_REJECTED)
        val _ = stores.journal.recordTerminal(intent, failed)
        assertUnfinished(edit)
        val ended = stores.resolutions.resolve(edit.binding, edit.recorded(), EditResolution.ORIGINAL_WRITTEN)
        assertEquals(Refinement.Refined(Unit), ended)
        assertEnded(edit, EditResolution.ORIGINAL_WRITTEN)
    }

    @Test
    fun `an unfinished edit is named from the write-ahead log of a stopped Host`() {
        val (database, _) = openMutationFixture(temporary)
        DriverManager.getConnection("jdbc:sqlite:$database").use { host ->
            // An open reader keeps the later commits in the log, as when the process stops before its checkpoint.
            host.createStatement().use { it.execute("SELECT count(*) FROM live_change_attempt") }
            val edit = interrupt(RetirementWindow.PREPARE)
            val stopped = Files.createDirectories(temporary.resolve("stopped/${database.parent.fileName}"))
            for (suffix in listOf("", "-wal", "-shm")) {
                val name = "${database.fileName}$suffix"
                Files.copy(database.resolveSibling(name), stopped.resolve(name))
            }
            val copy = stopped.toRealPath().resolve(database.fileName)
            val log = Files.readAllBytes(copy.resolveSibling("${copy.fileName}-wal"))
            assertEquals(StoredWal.CONTENT, storedWal(copy))
            assertEquals(edit.unfinished(), inspectUnfinishedEdits(copy))
            assertArrayEquals(log, Files.readAllBytes(copy.resolveSibling("${copy.fileName}-wal")))
        }
    }

    /** The management command has no Host to ask, so it derives the store from the home of the Host and the path. */
    @Test
    fun `an unfinished edit is found from the user state and the workspace`() {
        val edit = interrupt(RetirementWindow.PREPARE)
        val userState = temporary.toRealPath().resolve("home/.kast")
        val store = Files.createDirectories(userState.resolve("state/workspaces/${edit.database.parent.fileName}"))
        Files.copy(edit.database, store.resolve(edit.database.fileName))
        assertEquals(edit.unfinished(), inspectUnfinishedEdits(userState, Path.of("/workspace")))
        assertEquals(
            UnfinishedEditInspection.Listed(emptyList()),
            inspectUnfinishedEdits(userState, Path.of("/workspace/other")),
        )
        assertEquals(
            UnfinishedEditInspection.Rejected(SqliteMutationStateInspectionFailure.PATH_REJECTED),
            inspectUnfinishedEdits(userState, Path.of("app")),
        )
    }

    @Test
    fun `a workspace without a store has no unfinished edit and gets no file`() {
        val database = temporary.toRealPath().resolve("0".repeat(64)).resolve("mutation.sqlite")
        assertEquals(UnfinishedEditInspection.Listed(emptyList()), inspectUnfinishedEdits(database))
        assertEquals(false, Files.exists(database.parent))
    }

    private fun assertUnfinished(edit: InterruptedEdit) {
        assertEquals(UnfinishedEdits.Listed(listOf(edit.binding)), edit.stores.resolutions.unfinished())
        assertEquals(StartedEditState.Unfinished, edit.stores.resolutions.stateOf(edit.binding))
        assertEquals(MutationRecoverySettlement.Unresolved, edit.stores.inspection.settlement())
        assertEquals(
            SqliteMutationStateInspectionResult.Rejected(SqliteMutationStateInspectionFailure.UNSETTLED_MUTATION),
            unchanged(edit.database) { inspectSqliteMutationState(edit.database) },
        )
        assertEquals(edit.unfinished(), unchanged(edit.database) { inspectUnfinishedEdits(edit.database) })
    }

    private fun assertEnded(edit: InterruptedEdit, resolution: EditResolution) {
        assertEquals(UnfinishedEdits.Listed(emptyList()), edit.stores.resolutions.unfinished())
        assertEquals(StartedEditState.Resolved(resolution), edit.stores.resolutions.stateOf(edit.binding))
        assertEquals(MutationRecoverySettlement.Settled, edit.stores.inspection.settlement())
        assertInstanceOf(
            SqliteMutationStateInspectionResult.Settled::class.java,
            unchanged(edit.database) { inspectSqliteMutationState(edit.database) },
        )
        assertEquals(UnfinishedEditInspection.Listed(emptyList()), inspectUnfinishedEdits(edit.database))
    }

    private fun <T> unchanged(database: Path, inspection: () -> T): T {
        val before = stored(database)
        return inspection().also { assertEquals(before, stored(database)) }
    }

    private fun stored(database: Path): Map<String, Int> =
        Files.list(database.parent).use { files ->
            files.toList().associate { it.fileName.toString() to Files.readAllBytes(it).contentHashCode() }
        }

    private fun interrupt(window: RetirementWindow, directory: Path = temporary): InterruptedEdit {
        val (database, stores) = openMutationFixture(directory)
        execute(database, WITHHELD_SCHEMA)
        execute(
            database,
            "CREATE TRIGGER skip_stop BEFORE INSERT ON live_change_withheld BEGIN SELECT RAISE(IGNORE); END",
        )
        val identity = ReplaceReceiptFixture(stores).interrupt(window, LiveMutationPreparation.AttemptInterrupted)
        execute(database, "DROP TRIGGER skip_stop")
        return InterruptedEdit(database, stores, identity)
    }

    private fun execute(database: Path, sql: String) {
        DriverManager.getConnection("jdbc:sqlite:$database").use { connection ->
            connection.createStatement().use { it.execute(sql) }
        }
    }

    private class InterruptedEdit(
        val database: Path,
        val stores: SqliteHostedChangeStores,
        val identity: ChangePlanIdentity,
    ) {
        val binding = MutationPlanBinding.parse(identity.value.removePrefix("plan:")).refined()

        fun record(): MutationRecoveryRecord =
            assertInstanceOf(MutationRecoveryLoadResult.Found::class.java, stores.journal.load(binding)).record

        fun recorded(): EditCheckpoint = EditCheckpoint.Recorded(record().digest)

        fun unfinished(): UnfinishedEditInspection =
            UnfinishedEditInspection.Listed(
                listOf(UnfinishedEditSource(identity.value, "/workspace/app/src/main/kotlin/sample/Service.kt"))
            )
    }
}
