package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.change.apply.InMemoryApplyRecoveryStore
import io.github.amichne.kast.change.apply.SourceWriteAccess
import io.github.amichne.kast.change.contract.LiveReplaceBodyChangePlan
import io.github.amichne.kast.change.contract.LiveReplaceBodyPlanCodec
import io.github.amichne.kast.evidence.contract.AppliedRecoveryWriteSet
import io.github.amichne.kast.evidence.contract.EditCheckpoint
import io.github.amichne.kast.evidence.contract.EditResolution
import io.github.amichne.kast.evidence.contract.EditResolutionStore
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryPreparation
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.PlannedRecoveryWrite
import io.github.amichne.kast.evidence.contract.RecoveryPreimage
import io.github.amichne.kast.evidence.contract.RecoveryRequirement
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Each stage that a stopped process can leave, crossed with each content that the file can have afterwards. */
class EditRestoreServiceTest {
    private enum class Stage {
        PREPARED,
        APPLIED,
        ROLLBACK_RESERVED,
        ROLLBACK_FAILED,
    }

    @TestFactory
    fun `known content is replaced and the edit ends`(): List<DynamicTest> =
        Stage.entries.flatMap { stage ->
            listOf(
                    "the new text" to (EDITED to ReplacedContent.EDITED),
                    "an empty file" to ("" to ReplacedContent.PARTIAL),
                    "the start of the new text" to (EDITED.take(EDITED.length - 3) to ReplacedContent.PARTIAL),
                    "the start of the original" to (ORIGINAL.take(5) to ReplacedContent.PARTIAL),
                )
                .map { (name, case) ->
                    dynamicTest("$stage with $name") {
                        val edit = StartedEdit(stage, case.first)
                        assertEquals(EditRestoreOutcome.Restored(case.second), edit.restore())
                        assertEquals(ORIGINAL, edit.file.text)
                        assertEquals(listOf("write", "discard copy"), edit.file.effects)
                        edit.assertEnded()
                    }
                }
        }

    @TestFactory
    fun `a file that holds the original again is not written`(): List<DynamicTest> =
        Stage.entries.map { stage ->
            dynamicTest(stage.name) {
                val edit = StartedEdit(stage, ORIGINAL)
                assertEquals(EditRestoreOutcome.OriginalPresent, edit.restore())
                assertEquals(listOf("discard copy"), edit.file.effects)
                assertEquals(EditResolution.ORIGINAL_PRESENT, edit.ending())
            }
        }

    @TestFactory
    fun `unknown content waits for a decision and changes nothing`(): List<DynamicTest> =
        Stage.entries.map { stage ->
            dynamicTest(stage.name) {
                val edit = StartedEdit(stage, CHANGED)
                val record = edit.journal.current().digest
                val refused = assertInstanceOf(EditRestoreOutcome.DecisionRequired::class.java, edit.restore())
                assertEquals(UnknownContent.OTHER, refused.found)
                assertEquals(ORIGINAL, refused.original.decodeToString())
                assertEquals(CHANGED, edit.file.text)
                assertEquals(emptyList<String>(), edit.file.effects)
                assertEquals(record, edit.journal.current().digest)
                assertEquals(null, edit.ending())
            }
        }

    @TestFactory
    fun `overwrite replaces unknown content and keep leaves each content`(): List<DynamicTest> =
        Stage.entries.flatMap { stage ->
            listOf(
                dynamicTest("$stage overwrite") {
                    val edit = StartedEdit(stage, CHANGED)
                    val outcome = edit.restore(ChangedFileDecision.Overwrite(TARGET))
                    assertEquals(EditRestoreOutcome.Restored(ReplacedContent.OTHER), outcome)
                    assertEquals(ORIGINAL, edit.file.text)
                    edit.assertEnded()
                },
                dynamicTest("$stage keep") {
                    val edit = StartedEdit(stage, CHANGED)
                    assertEquals(
                        EditRestoreOutcome.ContentKept,
                        edit.restore(ChangedFileDecision.Keep(TARGET)),
                    )
                    assertEquals(CHANGED, edit.file.text)
                    assertEquals(emptyList<String>(), edit.file.effects)
                    assertEquals(EditResolution.CONTENT_KEPT, edit.ending())
                },
            )
        }

    @Test
    fun `a decision about another file changes nothing`() {
        val other = RecoverySourcePath.parse("/workspace/app/src/main/kotlin/sample/Other.kt").refined()
        for (decision in listOf(ChangedFileDecision.Keep(other), ChangedFileDecision.Overwrite(other))) {
            val edit = StartedEdit(Stage.APPLIED, EDITED)
            assertEquals(EditRestoreOutcome.FileNotInEdit(other), edit.restore(decision))
            assertEquals(EDITED, edit.file.text)
            assertEquals(null, edit.ending())
        }
    }

    @Test
    fun `a missing file can be accepted but not written`() {
        val edit = StartedEdit(Stage.PREPARED, null)
        val undecided = assertInstanceOf(EditRestoreOutcome.DecisionRequired::class.java, edit.restore())
        assertEquals(UnknownContent.MISSING, undecided.found)
        assertEquals(EditRestoreOutcome.OverwriteWithoutFile, edit.restore(ChangedFileDecision.Overwrite(TARGET)))
        assertEquals(null, edit.ending())
        assertEquals(EditRestoreOutcome.ContentKept, edit.restore(ChangedFileDecision.Keep(TARGET)))
    }

    @Test
    fun `an unavailable file leaves the edit unfinished`() {
        for (reason in EditFileUnavailability.entries) {
            val edit = StartedEdit(Stage.APPLIED, EDITED)
            edit.file.unavailable = reason
            assertEquals(EditRestoreOutcome.FileUnavailable(reason), edit.restore())
            assertEquals(null, edit.ending())
        }
    }

    @TestFactory
    fun `a read-only file is refused before the record changes, and ends when it holds the original`() =
        Stage.entries.map { stage ->
            dynamicTest(stage.name) {
                val edit = StartedEdit(stage, EDITED)
                val record = edit.journal.current().digest
                edit.file.access = SourceWriteAccess.ReadOnly
                assertEquals(EditRestoreOutcome.FileUnavailable(EditFileUnavailability.READ_ONLY), edit.restore())
                assertEquals(record, edit.journal.current().digest)
                edit.file.text = ORIGINAL
                assertEquals(EditRestoreOutcome.OriginalPresent, edit.restore())
            }
        }

    @TestFactory
    fun `a failed write can be repeated until the original is back`(): List<DynamicTest> =
        Stage.entries.map { stage ->
            dynamicTest(stage.name) {
                val edit = StartedEdit(stage, EDITED)
                edit.file.failWrites = true
                assertEquals(EditRestoreOutcome.WriteUnconfirmed, edit.restore())
                assertEquals(EDITED, edit.file.text)
                assertEquals(null, edit.ending())
                edit.file.failWrites = false
                assertEquals(EditRestoreOutcome.Restored(ReplacedContent.EDITED), edit.restore())
                assertEquals(ORIGINAL, edit.file.text)
                edit.assertEnded()
            }
        }

    @TestFactory
    fun `a lost end after a write is found by the next restore`(): List<DynamicTest> =
        listOf(Stage.PREPARED, Stage.ROLLBACK_FAILED).map { stage ->
            dynamicTest(stage.name) {
                val edit = StartedEdit(stage, EDITED)
                edit.resolutions.available = false
                assertEquals(
                    EditRestoreOutcome.RecordUnavailable(MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE),
                    edit.restore(),
                )
                assertEquals(ORIGINAL, edit.file.text)
                edit.resolutions.available = true
                assertEquals(EditRestoreOutcome.OriginalPresent, edit.restore())
            }
        }

    @Test
    fun `an edit without a stored original was never written`() {
        val journal = InMemoryApplyRecoveryStore()
        val resolutions = ResolutionStore()
        val file = FakeFile(CHANGED)
        val outcome = EditRestoreService(journal, resolutions).restore(plan(), ChangedFileDecision.None, file)
        assertEquals(EditRestoreOutcome.NotWritten, outcome)
        assertEquals(EditCheckpoint.Claimed to EditResolution.NOT_WRITTEN, resolutions.stored)
        assertEquals(emptyList<String>(), file.effects)
    }

    @Test
    fun `a restored edit is never written again`() {
        val edit = StartedEdit(Stage.APPLIED, EDITED)
        val _ = edit.restore()
        edit.file.text = EDITED
        assertEquals(EditRestoreOutcome.RestoredBefore, edit.restore())
        assertEquals(EditRestoreOutcome.RestoredBefore, edit.restore(ChangedFileDecision.Overwrite(TARGET)))
        assertEquals(EDITED, edit.file.text)
    }

    private class StartedEdit(stage: Stage, content: String?) {
        val journal = InMemoryApplyRecoveryStore()
        val resolutions = ResolutionStore()
        val file = FakeFile(content)

        init {
            val planned = listOf(PlannedRecoveryWrite(TARGET, RecoveryPreimage.fromBoundary(ORIGINAL.toByteArray())))
            val prepared = MutationRecoveryRecord.prepare(MutationRecoveryPreparation.admit(BINDING, planned).refined())
            val applied =
                MutationRecoveryRecord.recordApplied(
                        prepared,
                        AppliedRecoveryWriteSet.admit(planned, listOf(TARGET)).refined(),
                    )
                    .refined()
            val intent = MutationRecoveryRecord.reserveRollback(applied)
            val _ = journal.prepare(prepared)
            if (stage >= Stage.APPLIED) {
                val _ = journal.recordApplied(prepared, applied)
            }
            if (stage >= Stage.ROLLBACK_RESERVED) {
                val _ = journal.reserveRollback(intent)
            }
            if (stage == Stage.ROLLBACK_FAILED) {
                val failed = MutationRecoveryRecord.recoveryRequired(intent, RecoveryRequirement.ROLLBACK_REJECTED)
                val _ = journal.recordTerminal(intent, failed)
            }
        }

        fun restore(decision: ChangedFileDecision = ChangedFileDecision.None): EditRestoreOutcome =
            EditRestoreService(journal, resolutions).restore(plan(), decision, file)

        /** The resolution that still describes the journal, as the durable store decides it. */
        fun ending(): EditResolution? =
            resolutions.stored
                ?.takeIf { (checkpoint, _) -> checkpoint == EditCheckpoint.Recorded(journal.current().digest) }
                ?.second

        fun assertEnded() {
            if (journal.current() is MutationRecoveryRecord.RolledBack) return
            assertEquals(EditResolution.ORIGINAL_WRITTEN, ending())
        }
    }

    private class ResolutionStore : EditResolutionStore {
        var available = true
        var stored: Pair<EditCheckpoint, EditResolution>? = null

        override fun unfinished(): UnfinishedEdits = error("A restore of one edit reads no other edit")

        override fun stateOf(binding: MutationPlanBinding) = error("The caller knows that the edit is unfinished")

        override fun resolve(
            binding: MutationPlanBinding,
            checkpoint: EditCheckpoint,
            resolution: EditResolution,
        ): Refinement<Unit, MutationRecoveryEvidenceFailure> {
            assertEquals(BINDING, binding)
            if (!available) return Refinement.Rejected(MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE)
            stored = checkpoint to resolution
            return Refinement.Refined(Unit)
        }
    }

    private class FakeFile(var text: String?) : EditFilePort {
        val effects = mutableListOf<String>()
        var unavailable: EditFileUnavailability? = null
        var access: SourceWriteAccess = SourceWriteAccess.Writable
        var failWrites = false

        override fun observe(): EditFileObservation =
            unavailable?.let(EditFileObservation::Unavailable)
                ?: text?.let { EditFileObservation.Content(it.toByteArray(), access) }
                ?: EditFileObservation.Missing

        override fun write(expected: EditFileObservation.Content, original: ByteArray): AddDeclarationRollbackResult {
            assertEquals(text, expected.bytes.decodeToString())
            if (failWrites) return AddDeclarationRollbackResult.Rejected(AddDeclarationRollbackFailure.WRITE_REJECTED)
            effects += "write"
            text = original.decodeToString()
            return AddDeclarationRollbackResult.RolledBack
        }

        override fun discardCopy(original: ByteArray) {
            assertEquals(ORIGINAL, original.decodeToString())
            effects += "discard copy"
        }
    }

    private companion object {
        fun plan(): LiveReplaceBodyChangePlan =
            LiveReplaceBodyPlanCodec.decode(
                    checkNotNull(EditRestoreServiceTest::class.java.getResource("/live-replace-body-plan-v1.json"))
                        .readText()
                        .trim()
                )
                .refined()

        val BINDING = MutationPlanBinding.parse(plan().planId.value).refined()
        val TARGET = RecoverySourcePath.parse(plan().target.file.path.value).refined()
        val ORIGINAL = plan().preservation.preimage
        val EDITED = plan().preservation.postimage
        val CHANGED = "$EDITED\nfun later() = 3\n"

        fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
            when (this) {
                is Refinement.Refined -> value
                is Refinement.Rejected -> error("Fixture rejected: $failure")
            }
    }
}
