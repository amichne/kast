package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.evidence.contract.EditResolution
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.StartedEditState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A recovery that comes after a restore must not write a file that the restore has decided about. */
class HostedRecoveryStepTest {
    @Test
    fun `only an edit without a decision of the user is rolled back`() {
        val undecided = listOf(StartedEditState.Unfinished, StartedEditState.Completed, StartedEditState.RolledBack)
        for (state in undecided) assertEquals(HostedRecoveryStep.ROLL_BACK, state.recoveryStep())
        val unreadable = StartedEditState.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
        assertEquals(HostedRecoveryStep.LEAVE_FILE, unreadable.recoveryStep())
        assertEquals(
            listOf(
                EditResolution.NOT_WRITTEN to HostedRecoveryStep.LEAVE_FILE,
                EditResolution.ORIGINAL_PRESENT to HostedRecoveryStep.CONFIRM_ORIGINAL,
                EditResolution.ORIGINAL_WRITTEN to HostedRecoveryStep.CONFIRM_ORIGINAL,
                EditResolution.CONTENT_KEPT to HostedRecoveryStep.LEAVE_FILE,
            ),
            EditResolution.entries.map { it to StartedEditState.Resolved(it).recoveryStep() },
        )
    }
}
