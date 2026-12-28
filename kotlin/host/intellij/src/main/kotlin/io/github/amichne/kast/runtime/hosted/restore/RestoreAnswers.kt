package io.github.amichne.kast.runtime.hosted.restore

import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.recovery.ChangedFileDecision
import io.github.amichne.kast.change.recovery.EditFileUnavailability
import io.github.amichne.kast.change.recovery.EditRestoreOutcome
import io.github.amichne.kast.change.recovery.ReplacedContent
import io.github.amichne.kast.change.recovery.UnknownContent
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeRestoreDecisionDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreEdit
import io.github.amichne.kast.protocol.contract.ChangeRestoreFileFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreOriginalDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreRecordFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreReplacedDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.protocol.contract.ChangeRestoreUnknownDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.runtime.hosted.hostedProtocolText

/** A larger original stays in the record, so the answer keeps a size that a terminal can show. */
internal const val MAX_SHOWN_ORIGINAL_BYTES = 65_536

internal fun LiveChangePlan.restoreEdit(): ChangeRestoreEdit =
    ChangeRestoreEdit(
        planIdentity = hostedProtocolText("plan:${planId.value}"),
        file = hostedProtocolText(target.file.path.value),
    )

/** A path that no edit can have names no file of [edit]. */
internal fun ChangeRestoreDecisionDocument.admit(
    edit: ChangeRestoreEdit
): Refinement<ChangedFileDecision, ChangeRestoreRejection> =
    when (this) {
        ChangeRestoreDecisionDocument.Ask -> Refinement.Refined(ChangedFileDecision.None)
        is ChangeRestoreDecisionDocument.Keep -> file.admit(edit, ChangedFileDecision::Keep)
        is ChangeRestoreDecisionDocument.Overwrite -> file.admit(edit, ChangedFileDecision::Overwrite)
    }

private fun ProtocolText.admit(
    edit: ChangeRestoreEdit,
    decision: (RecoverySourcePath) -> ChangedFileDecision,
): Refinement<ChangedFileDecision, ChangeRestoreRejection> =
    when (val parsed = RecoverySourcePath.parse(value)) {
        is Refinement.Refined -> Refinement.Refined(decision(parsed.value))
        is Refinement.Rejected -> Refinement.Rejected(ChangeRestoreRejection.FileNotInEdit(edit, this))
    }

internal fun EditRestoreOutcome.answer(
    edit: ChangeRestoreEdit,
    workspace: ProtocolText,
): Refinement<ChangeRestoreResult, ChangeRestoreRejection> =
    when (this) {
        EditRestoreOutcome.NotWritten -> Refinement.Refined(ChangeRestoreResult.NotWritten(edit))
        EditRestoreOutcome.OriginalPresent -> Refinement.Refined(ChangeRestoreResult.AlreadyOriginal(edit))
        EditRestoreOutcome.RestoredBefore -> Refinement.Refined(ChangeRestoreResult.AlreadyRestored(edit))
        is EditRestoreOutcome.Restored -> Refinement.Refined(ChangeRestoreResult.Restored(edit, replaced.document()))
        EditRestoreOutcome.ContentKept -> Refinement.Refined(ChangeRestoreResult.Kept(edit))
        is EditRestoreOutcome.FileNotInEdit ->
            Refinement.Rejected(ChangeRestoreRejection.FileNotInEdit(edit, hostedProtocolText(file.value)))
        is EditRestoreOutcome.DecisionRequired ->
            Refinement.Rejected(
                ChangeRestoreRejection.DecisionRequired(
                    workspace = workspace,
                    edit = edit,
                    found = found.document(),
                    original = original.document(),
                )
            )
        EditRestoreOutcome.OverwriteWithoutFile ->
            Refinement.Rejected(ChangeRestoreRejection.FileUnavailable(edit, ChangeRestoreFileFailure.MISSING))
        is EditRestoreOutcome.FileUnavailable ->
            Refinement.Rejected(ChangeRestoreRejection.FileUnavailable(edit, reason.document()))
        EditRestoreOutcome.WriteUnconfirmed -> Refinement.Rejected(ChangeRestoreRejection.WriteUnconfirmed(edit))
        is EditRestoreOutcome.RecordUnavailable -> Refinement.Rejected(failure.restoreRejection())
    }

internal fun MutationRecoveryEvidenceFailure.restoreRejection(): ChangeRestoreRejection =
    ChangeRestoreRejection.RecordUnavailable(
        when (this) {
            MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE -> ChangeRestoreRecordFailure.STORAGE_UNAVAILABLE
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH -> ChangeRestoreRecordFailure.RECORD_CHANGED
            MutationRecoveryEvidenceFailure.PLAN_BINDING_COLLISION,
            MutationRecoveryEvidenceFailure.CORRUPT_RECORD -> ChangeRestoreRecordFailure.CORRUPT_RECORD
            MutationRecoveryEvidenceFailure.RESERVATION_HELD -> ChangeRestoreRecordFailure.RESTORE_IN_PROGRESS
        }
    )

private fun ReplacedContent.document(): ChangeRestoreReplacedDocument =
    when (this) {
        ReplacedContent.EDITED -> ChangeRestoreReplacedDocument.EDITED
        ReplacedContent.PARTIAL -> ChangeRestoreReplacedDocument.PARTIAL
        ReplacedContent.OTHER -> ChangeRestoreReplacedDocument.OTHER
    }

private fun UnknownContent.document(): ChangeRestoreUnknownDocument =
    when (this) {
        UnknownContent.OTHER -> ChangeRestoreUnknownDocument.OTHER
        UnknownContent.MISSING -> ChangeRestoreUnknownDocument.MISSING
    }

private fun EditFileUnavailability.document(): ChangeRestoreFileFailure =
    when (this) {
        EditFileUnavailability.UNREADABLE -> ChangeRestoreFileFailure.UNREADABLE
        EditFileUnavailability.TOO_LARGE -> ChangeRestoreFileFailure.TOO_LARGE
        EditFileUnavailability.READ_ONLY -> ChangeRestoreFileFailure.READ_ONLY
        EditFileUnavailability.UNSAVED -> ChangeRestoreFileFailure.UNSAVED
    }

/** The edit was planned on this file as Kotlin source, so its bytes are UTF-8 text. */
private fun ByteArray.document(): ChangeRestoreOriginalDocument =
    if (size > MAX_SHOWN_ORIGINAL_BYTES) ChangeRestoreOriginalDocument.TooLarge(size)
    else ChangeRestoreOriginalDocument.Text(toString(Charsets.UTF_8))
