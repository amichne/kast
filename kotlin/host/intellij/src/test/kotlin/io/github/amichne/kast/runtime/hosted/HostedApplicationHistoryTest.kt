package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.change.contract.LiveChangeApplicationHistory
import io.github.amichne.kast.change.contract.LiveChangePlanStoreFailure
import io.github.amichne.kast.change.verify.LiveChangeReceiptLookup
import io.github.amichne.kast.change.verify.LiveChangeReceiptStoreFailure
import io.github.amichne.kast.change.verify.LiveChangeReplay
import io.github.amichne.kast.change.verify.replay
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeApplyRecoveryReason
import io.github.amichne.kast.protocol.contract.ChangeApplyRejection
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class HostedApplicationHistoryTest {
    private val plan = HostedApprovalFixture().plan

    @Test
    fun `a newly durable attempt replaces earlier unattempted admission with recovery state`() {
        var persisted: LiveChangeApplicationHistory = LiveChangeApplicationHistory.NeverAttempted
        fun observe() = observeHostedApplication(plan, LiveChangeReplay.Missing) { persisted }
        assertEquals(HostedApplicationHistory.Unattempted, observe())
        persisted = LiveChangeApplicationHistory.Attempted
        assertInterrupted(observe())
    }

    @Test
    fun `a durably withheld attempt requires a new plan without replaying a write`() {
        val state = observeHostedApplication(plan, LiveChangeReplay.Missing) { LiveChangeApplicationHistory.Withheld }
        val terminal = assertInstanceOf<HostedApplicationHistory.Terminal>(state)
        assertEquals(OperationOutcome.Rejected(ChangeApplyRejection.WRITE_SCOPE_REJECTED), terminal.outcome)
    }

    @Test
    fun `unreadable receipt stops before attempt lookup can authorize a repeated write`() {
        val state =
            observeHostedApplication(
                plan,
                LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.CORRUPT_RECORD).replay(plan) {
                    error("An unreadable receipt cannot identify a journal")
                },
            ) {
                error("Unreadable receipt cannot be weakened to an absent attempt")
            }
        assertInterrupted(state)
    }

    @Test
    fun `unreadable application history preserves recovery required`() {
        val state =
            observeHostedApplication(plan, LiveChangeReplay.Missing) {
                LiveChangeApplicationHistory.Rejected(LiveChangePlanStoreFailure.STORAGE_UNAVAILABLE)
            }
        assertInterrupted(state)
    }

    @Test
    fun `a confirmed rollback is terminal without a second write or another recovery request`() {
        val state = observeHostedApplication(plan, LiveChangeReplay.RolledBack) { error("Already applied") }
        val terminal = assertInstanceOf<HostedApplicationHistory.Terminal>(state)
        assertEquals(OperationOutcome.Rejected(ChangeApplyRejection.ROLLED_BACK), terminal.outcome)
    }

    @Test
    fun `a new edit waits until each earlier edit has an end`() {
        val earlier = MutationPlanBinding.parse(plan.planId.value)
        val binding = assertInstanceOf<Refinement.Refined<MutationPlanBinding>>(earlier).value
        assertEquals(Refinement.Refined(Unit), UnfinishedEdits.Listed(emptyList()).admitNewEdit())
        assertEquals(
            Refinement.Rejected(ChangeApplyRejection.EARLIER_EDIT_UNFINISHED),
            UnfinishedEdits.Listed(listOf(binding)).admitNewEdit(),
        )
        assertEquals(
            Refinement.Rejected(ChangeApplyRejection.WRITE_SCOPE_REJECTED),
            UnfinishedEdits.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD).admitNewEdit(),
        )
    }

    private fun assertInterrupted(state: HostedApplicationHistory) {
        val terminal = assertInstanceOf<HostedApplicationHistory.Terminal>(state)
        val qualified = assertInstanceOf<OperationOutcome.Qualified<*, *>>(terminal.outcome)
        val result = assertInstanceOf<ChangeApplyResult.RecoveryRequired>(qualified.evidence.payload)
        assertEquals(ChangeApplyRecoveryReason.ATTEMPT_INTERRUPTED, result.reason)
    }
}
