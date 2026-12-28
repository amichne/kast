package io.github.amichne.kast.runtime.hosted.restore

import io.github.amichne.kast.change.recovery.ChangedFileDecision
import io.github.amichne.kast.change.recovery.EditFileUnavailability
import io.github.amichne.kast.change.recovery.EditRestoreOutcome
import io.github.amichne.kast.change.recovery.ReplacedContent
import io.github.amichne.kast.change.recovery.UnknownContent
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeRestoreDecisionDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreEndDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreFileFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreOriginalDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreRecordFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreReplacedDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.protocol.contract.ChangeRestoreUnknownDocument
import io.github.amichne.kast.runtime.hosted.HostedApprovalFixture
import io.github.amichne.kast.runtime.hosted.hostedProtocolText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Only an outcome that ended the edit is a result. Each other outcome keeps the edit and says why. */
class RestoreAnswersTest {
    private val edit = HostedApprovalFixture().plan.restoreEdit()
    private val workspace = hostedProtocolText("/workspace")
    private val other = hostedProtocolText("/workspace/Other.kt")

    @Test
    fun `an ended edit is a result`() {
        val results =
            mapOf(
                EditRestoreOutcome.NotWritten to ChangeRestoreResult.NotWritten(edit),
                EditRestoreOutcome.OriginalPresent to ChangeRestoreResult.AlreadyOriginal(edit),
                EditRestoreOutcome.RestoredBefore to ChangeRestoreResult.AlreadyRestored(edit),
                EditRestoreOutcome.Restored(ReplacedContent.PARTIAL) to
                    ChangeRestoreResult.Restored(edit, ChangeRestoreReplacedDocument.PARTIAL),
                EditRestoreOutcome.ContentKept to ChangeRestoreResult.Kept(edit),
            )
        for ((outcome, result) in results) assertEquals(Refinement.Refined(result), outcome.answer(edit, workspace))
    }

    @Test
    fun `an edit that stays unfinished is a rejection`() {
        val rejections =
            mapOf(
                EditRestoreOutcome.OverwriteWithoutFile to
                    ChangeRestoreRejection.FileUnavailable(edit, ChangeRestoreFileFailure.MISSING),
                EditRestoreOutcome.FileUnavailable(EditFileUnavailability.UNSAVED) to
                    ChangeRestoreRejection.FileUnavailable(edit, ChangeRestoreFileFailure.UNSAVED),
                EditRestoreOutcome.WriteUnconfirmed to ChangeRestoreRejection.WriteUnconfirmed(edit),
                EditRestoreOutcome.RecordUnavailable(MutationRecoveryEvidenceFailure.RESERVATION_HELD) to
                    ChangeRestoreRejection.RecordUnavailable(ChangeRestoreRecordFailure.RESTORE_IN_PROGRESS),
            )
        for ((outcome, rejection) in rejections) assertEquals(
            Refinement.Rejected(rejection),
            outcome.answer(edit, workspace),
        )
    }

    @Test
    fun `a question shows the original up to the size limit`() {
        val largest = "a".repeat(MAX_SHOWN_ORIGINAL_BYTES)
        val originals =
            mapOf(
                "val é = 1\r\n" to ChangeRestoreOriginalDocument.Text("val é = 1\r\n"),
                largest to ChangeRestoreOriginalDocument.Text(largest),
                largest + "a" to ChangeRestoreOriginalDocument.TooLarge(MAX_SHOWN_ORIGINAL_BYTES + 1),
            )
        for ((text, shown) in originals) {
            val question = EditRestoreOutcome.DecisionRequired(UnknownContent.OTHER, text.toByteArray())
            assertEquals(
                Refinement.Rejected(
                    ChangeRestoreRejection.DecisionRequired(
                        workspace = workspace,
                        edit = edit,
                        found = ChangeRestoreUnknownDocument.OTHER,
                        original = shown,
                    )
                ),
                question.answer(edit, workspace),
            )
        }
    }

    @Test
    fun `a decision counts only for the file of the edit`() {
        assertEquals(Refinement.Refined(ChangedFileDecision.NONE), ChangeRestoreDecisionDocument.Ask.admit(edit))
        assertEquals(
            Refinement.Refined(ChangedFileDecision.KEEP),
            ChangeRestoreDecisionDocument.Keep(edit.file).admit(edit),
        )
        assertEquals(
            Refinement.Refined(ChangedFileDecision.OVERWRITE),
            ChangeRestoreDecisionDocument.Overwrite(edit.file).admit(edit),
        )
        val refused = Refinement.Rejected(ChangeRestoreRejection.FileNotInEdit(edit, other))
        assertEquals(refused, ChangeRestoreDecisionDocument.Keep(other).admit(edit))
        assertEquals(refused, ChangeRestoreDecisionDocument.Overwrite(other).admit(edit))
    }

    @Test
    fun `an ended edit takes no decision that asks for another end`() {
        val restored = Refinement.Refined(ChangeRestoreResult.AlreadyRestored(edit))
        val kept = Refinement.Refined(ChangeRestoreResult.Kept(edit))
        fun refused(end: ChangeRestoreEndDocument) = Refinement.Rejected(ChangeRestoreRejection.EditEnded(edit, end))
        val answers =
            mapOf(
                ChangeRestoreEndDocument.ORIGINAL to
                    listOf(restored, refused(ChangeRestoreEndDocument.ORIGINAL), restored),
                ChangeRestoreEndDocument.KEPT to listOf(kept, kept, refused(ChangeRestoreEndDocument.KEPT)),
            )
        for (end in ChangeRestoreEndDocument.entries) assertEquals(
            answers[end],
            ChangedFileDecision.entries.map { end.answer(edit, it) },
        )
    }
}
