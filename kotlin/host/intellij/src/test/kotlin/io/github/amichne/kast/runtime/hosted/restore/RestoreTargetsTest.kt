package io.github.amichne.kast.runtime.hosted.restore

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationHistory
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.contract.LiveChangePlanLookup
import io.github.amichne.kast.change.contract.LiveChangePlanStore
import io.github.amichne.kast.change.contract.LiveChangePlanStoreFailure
import io.github.amichne.kast.change.recovery.ChangedFileDecision
import io.github.amichne.kast.evidence.contract.EditCheckpoint
import io.github.amichne.kast.evidence.contract.EditResolution
import io.github.amichne.kast.evidence.contract.EditResolutionStore
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.StartedEditState
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeRestoreDecisionDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreEndDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreRecordFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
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
    private val ask = ChangeRestoreDecisionDocument.Ask
    private val unfinished = ChangeRestoreTargetDocument.Unfinished
    private val named = ChangeRestoreTargetDocument.Edit(hostedProtocolText("plan:${plan.planId.value}"))

    @Test
    fun `the only unfinished edit needs no name`() {
        assertEquals(ended(ChangeRestoreResult.NothingUnfinished), targets(listed(0)).find(unfinished, ask))
        assertEquals(restorable(), targets(listed(1)).find(unfinished, ask))
    }

    @Test
    fun `several unfinished edits are listed up to the limit with their number`() {
        val several =
            assertInstanceOf<ChangeRestoreRejection.SeveralUnfinished>(targets(listed(21)).refusal(unfinished))
        assertEquals(20, several.edits.values.size)
        assertEquals(21, several.total)
        assertEquals(plan.restoreEdit(), several.edits.values.first())
    }

    @Test
    fun `the history of a named edit decides what is left to do`() {
        fun found(history: LiveChangeApplicationHistory) = targets(history = history).find(named, ask)
        val absent = Refinement.Rejected(ChangeRestoreRejection.EditNotFound(named.planIdentity))
        assertEquals(restorable(), found(LiveChangeApplicationHistory.Attempted))
        assertEquals(
            ended(ChangeRestoreResult.NotWritten(plan.restoreEdit())),
            found(LiveChangeApplicationHistory.Withheld),
        )
        assertEquals(
            Refinement.Rejected(ChangeRestoreRejection.EditNotStarted(plan.restoreEdit())),
            found(LiveChangeApplicationHistory.NeverAttempted),
        )
        assertEquals(absent, found(LiveChangeApplicationHistory.Missing))
        assertEquals(absent, targets(root = root("/another")).find(named, ask))
        assertEquals(absent, targets(lookup = LiveChangePlanLookup.Missing).find(named, ask))
        val text = hostedProtocolText("not an identity")
        assertEquals(
            Refinement.Rejected(ChangeRestoreRejection.EditNotFound(text)),
            targets().find(ChangeRestoreTargetDocument.Edit(text), ask),
        )
    }

    /** The file of an ended edit can hold later work, so no target leads to it, whatever the user decides. */
    @Test
    fun `an edit that ended is no target for a restore`() {
        fun found(state: StartedEditState) = targets(state = state).find(named, ask)
        val edit = plan.restoreEdit()
        val restored = ended(ChangeRestoreResult.AlreadyRestored(edit))
        assertEquals(restored, found(StartedEditState.RolledBack))
        assertEquals(
            listOf(
                EditResolution.NOT_WRITTEN to ended(ChangeRestoreResult.NotWritten(edit)),
                EditResolution.ORIGINAL_PRESENT to restored,
                EditResolution.ORIGINAL_WRITTEN to restored,
                EditResolution.CONTENT_KEPT to ended(ChangeRestoreResult.Kept(edit)),
            ),
            EditResolution.entries.map { it to found(StartedEditState.Resolved(it)) },
        )
    }

    @Test
    fun `a completed edit can be undone by its name when no other edit is unfinished`() {
        fun undo(listed: UnfinishedEdits) = targets(listed, state = StartedEditState.Completed).find(named, ask)
        assertEquals(restorable(), undo(listed(0)))
        val waits = ChangeRestoreRejection.OtherEditUnfinished(hostedProtocolText(root.value), plan.restoreEdit())
        assertEquals(Refinement.Rejected(waits), undo(listed(1)))
        val unreadable = ChangeRestoreRejection.RecordUnavailable(ChangeRestoreRecordFailure.CORRUPT_RECORD)
        assertEquals(
            Refinement.Rejected(unreadable),
            undo(UnfinishedEdits.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)),
        )
    }

    @Test
    fun `a decision goes to the file of its edit or is refused`() {
        val keep = ChangeRestoreDecisionDocument.Keep(plan.restoreEdit().file)
        val elsewhere = hostedProtocolText("/another/Main.kt")
        val refused = Refinement.Rejected(ChangeRestoreRejection.FileNotInEdit(plan.restoreEdit(), elsewhere))
        for (requested in listOf(unfinished, named)) {
            assertEquals(restorable(ChangedFileDecision.KEEP), targets().find(requested, keep))
            assertEquals(refused, targets().find(requested, ChangeRestoreDecisionDocument.Overwrite(elsewhere)))
        }
        val restored = targets(state = StartedEditState.RolledBack)
        assertEquals(
            Refinement.Rejected(
                ChangeRestoreRejection.EditEnded(plan.restoreEdit(), ChangeRestoreEndDocument.ORIGINAL)
            ),
            restored.find(named, keep),
        )
        assertEquals(refused, restored.find(named, ChangeRestoreDecisionDocument.Keep(elsewhere)))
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
        val state = StartedEditState.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
        assertEquals(corrupt, targets(state = state).refusal(named))
        val listing = UnfinishedEdits.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
        assertEquals(corrupt, targets(listed = listing).refusal(unfinished))
    }

    private fun restorable(decision: ChangedFileDecision = ChangedFileDecision.NONE) =
        Refinement.Refined(RestoreTarget.Restorable(plan, decision))

    private fun ended(result: ChangeRestoreResult) = Refinement.Refined(RestoreTarget.Ended(result))

    private fun RestoreTargets.refusal(requested: ChangeRestoreTargetDocument): ChangeRestoreRejection =
        assertInstanceOf<Refinement.Rejected<ChangeRestoreRejection>>(find(requested, ask)).failure

    private fun listed(edits: Int) = UnfinishedEdits.Listed(List(edits) { binding })

    private fun targets(
        listed: UnfinishedEdits = listed(1),
        history: LiveChangeApplicationHistory = LiveChangeApplicationHistory.Attempted,
        state: StartedEditState = StartedEditState.Unfinished,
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

                    override fun stateOf(binding: MutationPlanBinding) = state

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
