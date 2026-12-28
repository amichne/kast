package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.change.apply.EditContent
import io.github.amichne.kast.change.apply.EditImages
import io.github.amichne.kast.change.apply.SourceWriteAccess
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.evidence.contract.EditCheckpoint
import io.github.amichne.kast.evidence.contract.EditResolution
import io.github.amichne.kast.evidence.contract.EditResolutionStore
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceStore
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.Refinement

/**
 * Ends one started edit on the request of the user: the original goes back, or the user keeps what the file holds. The
 * bytes of the file decide, not the stage of the record, because a process can stop between a write and its record.
 */
class EditRestoreService(
    private val journal: MutationRecoveryEvidenceStore,
    private val resolutions: EditResolutionStore,
) {
    /** The caller has found that the edit of [plan] is unfinished, and holds the only right to change its file. */
    fun restore(plan: LiveChangePlan, decision: ChangedFileDecision, file: EditFilePort): EditRestoreOutcome {
        when (decision) {
            ChangedFileDecision.None -> Unit
            is ChangedFileDecision.Keep ->
                if (!plan.changes(decision.file)) return EditRestoreOutcome.FileNotInEdit(decision.file)
            is ChangedFileDecision.Overwrite ->
                if (!plan.changes(decision.file)) return EditRestoreOutcome.FileNotInEdit(decision.file)
        }
        val binding =
            when (val parsed = MutationPlanBinding.parse(plan.planId.value)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return corrupt()
            }
        return when (val loaded = journal.load(binding)) {
            is MutationRecoveryLoadResult.Absent ->
                end(
                    binding = binding,
                    checkpoint = EditCheckpoint.Claimed,
                    resolution = EditResolution.NOT_WRITTEN,
                    ended = EditRestoreOutcome.NotWritten,
                )
            is MutationRecoveryLoadResult.Rejected -> EditRestoreOutcome.RecordUnavailable(loaded.failure)
            is MutationRecoveryLoadResult.Found ->
                when (val record = loaded.record) {
                    is MutationRecoveryRecord.RolledBack -> EditRestoreOutcome.RestoredBefore
                    is MutationRecoveryRecord.PreWriteDurable,
                    is MutationRecoveryRecord.AppliedWritesDurable,
                    is MutationRecoveryRecord.RollbackIntentDurable,
                    is MutationRecoveryRecord.RecoveryRequired -> restoreRecorded(plan, record, decision, file)
                }
        }
    }

    private fun restoreRecorded(
        plan: LiveChangePlan,
        record: MutationRecoveryRecord,
        decision: ChangedFileDecision,
        file: EditFilePort,
    ): EditRestoreOutcome {
        val images =
            when (val derived = EditImages.derive(plan, record)) {
                is Refinement.Refined -> derived.value
                is Refinement.Rejected -> return corrupt()
            }
        if (decision is ChangedFileDecision.Keep)
            return end(record, EditResolution.CONTENT_KEPT, EditRestoreOutcome.ContentKept)
        return when (val observed = file.observe()) {
            is EditFileObservation.Content -> restoreContent(record, images, decision, file, observed)
            EditFileObservation.Missing ->
                when (decision) {
                    is ChangedFileDecision.Overwrite -> EditRestoreOutcome.OverwriteWithoutFile
                    ChangedFileDecision.None,
                    is ChangedFileDecision.Keep -> images.undecided(UnknownContent.MISSING)
                }
            is EditFileObservation.Unavailable -> EditRestoreOutcome.FileUnavailable(observed.reason)
        }
    }

    private fun restoreContent(
        record: MutationRecoveryRecord,
        images: EditImages,
        decision: ChangedFileDecision,
        file: EditFilePort,
        observed: EditFileObservation.Content,
    ): EditRestoreOutcome =
        when (images.contentOf(observed.bytes)) {
            EditContent.ORIGINAL -> {
                file.discardCopy(images.originalAtRecoveryBoundary())
                end(record, EditResolution.ORIGINAL_PRESENT, EditRestoreOutcome.OriginalPresent)
            }
            EditContent.EDITED -> RestoreWrite(record, images, file, observed).replace(ReplacedContent.EDITED)
            EditContent.PARTIAL -> RestoreWrite(record, images, file, observed).replace(ReplacedContent.PARTIAL)
            EditContent.OTHER ->
                when (decision) {
                    is ChangedFileDecision.Overwrite ->
                        RestoreWrite(record, images, file, observed).replace(ReplacedContent.OTHER)
                    ChangedFileDecision.None,
                    is ChangedFileDecision.Keep -> images.undecided(UnknownContent.OTHER)
                }
        }

    private inner class RestoreWrite(
        private val record: MutationRecoveryRecord,
        private val images: EditImages,
        private val file: EditFilePort,
        private val observed: EditFileObservation.Content,
    ) {
        fun replace(replaced: ReplacedContent): EditRestoreOutcome =
            when (observed.access) {
                SourceWriteAccess.ReadOnly -> EditRestoreOutcome.FileUnavailable(EditFileUnavailability.READ_ONLY)
                SourceWriteAccess.Writable -> replaceWritable(replaced)
            }

        private fun replaceWritable(replaced: ReplacedContent): EditRestoreOutcome {
            val restored = EditRestoreOutcome.Restored(replaced)
            return when (record) {
                // These records have no rollback of their own, so the resolution is the durable end of the edit.
                is MutationRecoveryRecord.PreWriteDurable,
                is MutationRecoveryRecord.RecoveryRequired ->
                    when (write()) {
                        AddDeclarationRollbackResult.RolledBack ->
                            end(record, EditResolution.ORIGINAL_WRITTEN, restored)
                        is AddDeclarationRollbackResult.Rejected -> EditRestoreOutcome.WriteUnconfirmed
                    }
                is MutationRecoveryRecord.AppliedWritesDurable,
                is MutationRecoveryRecord.RollbackIntentDurable ->
                    when (val outcome = AddDeclarationRecoveryService(journal).recover(record.binding) { write() }) {
                        is AddDeclarationRecoveryOutcome.RolledBack -> restored
                        is AddDeclarationRecoveryOutcome.PriorState -> corrupt()
                        is AddDeclarationRecoveryOutcome.RecoveryRequired -> outcome.evidence.refused()
                    }
                is MutationRecoveryRecord.RolledBack -> EditRestoreOutcome.RestoredBefore
            }
        }

        private fun write(): AddDeclarationRollbackResult {
            val original = images.originalAtRecoveryBoundary()
            return file.write(observed, original).also {
                if (it == AddDeclarationRollbackResult.RolledBack) file.discardCopy(original)
            }
        }
    }

    private fun end(
        record: MutationRecoveryRecord,
        resolution: EditResolution,
        ended: EditRestoreOutcome.Ended,
    ): EditRestoreOutcome =
        end(
            binding = record.binding,
            checkpoint = EditCheckpoint.Recorded(record.digest),
            resolution = resolution,
            ended = ended,
        )

    private fun end(
        binding: MutationPlanBinding,
        checkpoint: EditCheckpoint,
        resolution: EditResolution,
        ended: EditRestoreOutcome.Ended,
    ): EditRestoreOutcome =
        when (val stored = resolutions.resolve(binding, checkpoint, resolution)) {
            is Refinement.Refined -> ended
            is Refinement.Rejected -> EditRestoreOutcome.RecordUnavailable(stored.failure)
        }
}

private fun corrupt() = EditRestoreOutcome.RecordUnavailable(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)

private fun LiveChangePlan.changes(file: RecoverySourcePath): Boolean = target.file.path.value == file.value

private fun EditImages.undecided(found: UnknownContent) =
    EditRestoreOutcome.DecisionRequired(found, originalAtRecoveryBoundary())

private fun RecoveryRequiredEvidence.refused(): EditRestoreOutcome =
    when (this) {
        is RecoveryRequiredEvidence.PreWrite -> corrupt()
        is RecoveryRequiredEvidence.Durable -> EditRestoreOutcome.WriteUnconfirmed
        is RecoveryRequiredEvidence.Undurable ->
            EditRestoreOutcome.RecordUnavailable(
                when (requirement) {
                    UndurableRecoveryRequirement.EVIDENCE_CORRUPT -> MutationRecoveryEvidenceFailure.CORRUPT_RECORD
                    UndurableRecoveryRequirement.ROLLBACK_RESERVATION_HELD ->
                        MutationRecoveryEvidenceFailure.RESERVATION_HELD
                    UndurableRecoveryRequirement.EVIDENCE_UNAVAILABLE,
                    UndurableRecoveryRequirement.ROLLBACK_INTENT_PERSISTENCE_FAILED,
                    UndurableRecoveryRequirement.ROLLBACK_CLAIM_FAILED,
                    UndurableRecoveryRequirement.TERMINAL_PERSISTENCE_FAILED ->
                        MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE
                }
            )
    }
