package io.github.amichne.kast.runtime.hosted.restore

import io.github.amichne.kast.change.recovery.ChangedFileDecision
import io.github.amichne.kast.change.recovery.EditFileUnavailability
import io.github.amichne.kast.change.recovery.EditRestoreOutcome
import io.github.amichne.kast.change.recovery.ReplacedContent
import io.github.amichne.kast.change.recovery.UnknownContent
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeRestoreDecisionDocument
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
                EditRestoreOutcome.FileNotInEdit(path("/workspace/Other.kt")) to
                    ChangeRestoreRejection.FileNotInEdit(edit, other),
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
    fun `a decision names one absolute file`() {
        val file = path("/workspace/Other.kt")
        assertEquals(Refinement.Refined(ChangedFileDecision.None), ChangeRestoreDecisionDocument.Ask.admit(edit))
        assertEquals(
            Refinement.Refined(ChangedFileDecision.Keep(file)),
            ChangeRestoreDecisionDocument.Keep(other).admit(edit),
        )
        assertEquals(
            Refinement.Refined(ChangedFileDecision.Overwrite(file)),
            ChangeRestoreDecisionDocument.Overwrite(other).admit(edit),
        )
        val relative = hostedProtocolText("Other.kt")
        assertEquals(
            Refinement.Rejected(ChangeRestoreRejection.FileNotInEdit(edit, relative)),
            ChangeRestoreDecisionDocument.Overwrite(relative).admit(edit),
        )
    }

    private fun path(raw: String): RecoverySourcePath =
        when (val parsed = RecoverySourcePath.parse(raw)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> error("The fixture is invalid: ${parsed.failure}")
        }
}
