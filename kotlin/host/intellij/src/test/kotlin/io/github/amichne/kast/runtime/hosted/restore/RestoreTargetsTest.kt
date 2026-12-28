package io.github.amichne.kast.runtime.hosted.restore

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationHistory
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.contract.LiveChangePlanLookup
import io.github.amichne.kast.change.contract.LiveChangePlanStore
import io.github.amichne.kast.change.contract.LiveChangePlanStoreFailure
import io.github.amichne.kast.evidence.contract.EditCheckpoint
import io.github.amichne.kast.evidence.contract.EditResolution
import io.github.amichne.kast.evidence.contract.EditResolutionStore
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeRestoreRecordFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreTargetDocument
import io.github.amichne.kast.runtime.hosted.HostedApprovalFixture
import io.github.amichne.kast.runtime.hosted.hostedProtocolText
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

/** Which edit a restore is about: the named one, or the only one that has no end. */
class RestoreTargetsTest {
    private val plan = HostedApprovalFixture().plan
    private val root = plan.basis.observation.reference.workspaceRoot
    private val binding = MutationPlanBinding.parse(plan.planId.value).refined()
    private val unfinished = ChangeRestoreTargetDocument.Unfinished
    private val named = ChangeRestoreTargetDocument.Edit(hostedProtocolText("plan:${plan.planId.value}"))

    @Test
    fun `the only unfinished edit needs no name`() {
        assertEquals(Refinement.Refined(RestoreTarget.NothingUnfinished), targets(edits = 0).find(unfinished))
        assertEquals(Refinement.Refined(RestoreTarget.Started(plan)), targets(edits = 1).find(unfinished))
    }

    @Test
    fun `several unfinished edits are listed up to the limit with their number`() {
        val several =
            assertInstanceOf<ChangeRestoreRejection.SeveralUnfinished>(targets(edits = 21).refusal(unfinished))
        assertEquals(20, several.edits.values.size)
        assertEquals(21, several.total)
        assertEquals(plan.restoreEdit(), several.edits.values.first())
    }

    @Test
    fun `the history of a named edit decides what is left to do`() {
        fun found(history: LiveChangeApplicationHistory) = targets(history = history).find(named)
        val absent = Refinement.Rejected(ChangeRestoreRejection.EditNotFound(named.planIdentity))
        assertEquals(Refinement.Refined(RestoreTarget.Started(plan)), found(LiveChangeApplicationHistory.Attempted))
        assertEquals(Refinement.Refined(RestoreTarget.NotWritten(plan)), found(LiveChangeApplicationHistory.Withheld))
        assertEquals(
            Refinement.Rejected(ChangeRestoreRejection.EditNotStarted(plan.restoreEdit())),
            found(LiveChangeApplicationHistory.NeverAttempted),
        )
        assertEquals(absent, found(LiveChangeApplicationHistory.Missing))
        assertEquals(absent, targets(root = root("/another")).find(named))
        assertEquals(absent, targets(lookup = LiveChangePlanLookup.Missing).find(named))
        val text = hostedProtocolText("not an identity")
        assertEquals(
            Refinement.Rejected(ChangeRestoreRejection.EditNotFound(text)),
            targets().find(ChangeRestoreTargetDocument.Edit(text)),
        )
    }

    /** An edit that started has a plan, so its absence is damage and never "no such edit". */
    @Test
    fun `records that cannot be read are no answer about the edit`() {
        val corrupt = ChangeRestoreRejection.RecordUnavailable(ChangeRestoreRecordFailure.CORRUPT_RECORD)
        val storage = ChangeRestoreRejection.RecordUnavailable(ChangeRestoreRecordFailure.STORAGE_UNAVAILABLE)
        assertEquals(corrupt, targets(lookup = LiveChangePlanLookup.Missing).refusal(unfinished))
        assertEquals(corrupt, targets(root = root("/another")).refusal(unfinished))
        val unreadable = LiveChangePlanLookup.Rejected(LiveChangePlanStoreFailure.STORAGE_UNAVAILABLE)
        assertEquals(storage, targets(lookup = unreadable).refusal(unfinished))
        assertEquals(storage, targets(lookup = unreadable).refusal(named))
        val damaged = LiveChangeApplicationHistory.Rejected(LiveChangePlanStoreFailure.CORRUPT_RECORD)
        assertEquals(corrupt, targets(history = damaged).refusal(named))
        val listing = UnfinishedEdits.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
        assertEquals(corrupt, targets(listed = listing).refusal(unfinished))
    }

    private fun RestoreTargets.refusal(requested: ChangeRestoreTargetDocument): ChangeRestoreRejection =
        assertInstanceOf<Refinement.Rejected<ChangeRestoreRejection>>(find(requested)).failure

    private fun targets(
        edits: Int = 1,
        listed: UnfinishedEdits = UnfinishedEdits.Listed(List(edits) { binding }),
        history: LiveChangeApplicationHistory = LiveChangeApplicationHistory.Attempted,
        lookup: LiveChangePlanLookup = LiveChangePlanLookup.Found(plan),
        root: CanonicalWorkspaceRoot = this.root,
    ) =
        RestoreTargets(
            root = root,
            plans =
                object : LiveChangePlanStore {
                    override fun loadPlan(identity: ChangePlanIdentity) = lookup

                    override fun issuePlan(plan: LiveChangePlan) = error("A restore stores no plan")
                },
            history = { history },
            resolutions =
                object : EditResolutionStore {
                    override fun unfinished() = listed

                    override fun resolve(
                        binding: MutationPlanBinding,
                        checkpoint: EditCheckpoint,
                        resolution: EditResolution,
                    ) = error("A search ends no edit")
                },
        )

    private fun root(path: String): CanonicalWorkspaceRoot =
        CanonicalWorkspaceRoot.fromCanonicalPath(Path.of(path)).refined()

    private fun <Value> Refinement<Value, *>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("The fixture is invalid: $failure")
        }
}
