package io.github.amichne.kast.runtime.hosted.restore

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationHistory
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.contract.LiveChangePlanLookup
import io.github.amichne.kast.change.contract.LiveChangePlanStore
import io.github.amichne.kast.change.contract.LiveChangePlanStoreFailure
import io.github.amichne.kast.evidence.contract.EditResolution
import io.github.amichne.kast.evidence.contract.EditResolutionStore
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.StartedEditState
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ChangeRestoreEdit
import io.github.amichne.kast.protocol.contract.ChangeRestoreRecordFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.protocol.contract.ChangeRestoreTargetDocument
import io.github.amichne.kast.protocol.contract.MAX_LISTED_EDITS
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.runtime.hosted.hostedProtocolText
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot

internal sealed interface RestoreTarget {
    /** No edit is left to end, so nothing reads or writes a file. */
    data class Ended(val result: ChangeRestoreResult) : RestoreTarget

    data class Unfinished(val plan: LiveChangePlan) : RestoreTarget
}

/** Finds the edit that a restore is about in the durable records of one workspace. */
internal class RestoreTargets(
    private val root: CanonicalWorkspaceRoot,
    private val plans: LiveChangePlanStore,
    private val history: (ChangePlanIdentity) -> LiveChangeApplicationHistory,
    private val resolutions: EditResolutionStore,
) {
    fun find(requested: ChangeRestoreTargetDocument): Refinement<RestoreTarget, ChangeRestoreRejection> =
        when (requested) {
            is ChangeRestoreTargetDocument.Edit -> named(requested.planIdentity)
            ChangeRestoreTargetDocument.Unfinished -> unfinished()
        }

    private fun named(requested: ProtocolText): Refinement<RestoreTarget, ChangeRestoreRejection> {
        val absent = rejected(ChangeRestoreRejection.EditNotFound(requested))
        val identity = ChangePlanIdentity.parse(requested.value) ?: return absent
        val plan =
            when (val loaded = load(identity, absent)) {
                is Refinement.Refined -> loaded.value
                is Refinement.Rejected -> return loaded
            }
        return when (val attempted = history(identity)) {
            LiveChangeApplicationHistory.NeverAttempted ->
                Refinement.Rejected(ChangeRestoreRejection.EditNotStarted(plan.restoreEdit()))
            LiveChangeApplicationHistory.Attempted -> started(plan)
            LiveChangeApplicationHistory.Withheld -> ended(ChangeRestoreResult.NotWritten(plan.restoreEdit()))
            LiveChangeApplicationHistory.Missing -> absent
            is LiveChangeApplicationHistory.Rejected -> attempted.failure.rejected()
        }
    }

    /** An edit that ended keeps its end, because its file can hold later work. */
    private fun started(plan: LiveChangePlan): Refinement<RestoreTarget, ChangeRestoreRejection> {
        val edit = plan.restoreEdit()
        val binding =
            when (val parsed = MutationPlanBinding.parse(plan.planId.value)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return LiveChangePlanStoreFailure.CORRUPT_RECORD.rejected()
            }
        return when (val state = resolutions.stateOf(binding)) {
            StartedEditState.Unfinished -> Refinement.Refined(RestoreTarget.Unfinished(plan))
            StartedEditState.Completed -> Refinement.Rejected(ChangeRestoreRejection.EditCompleted(edit))
            StartedEditState.RolledBack -> ended(ChangeRestoreResult.AlreadyRestored(edit))
            is StartedEditState.Resolved -> ended(state.resolution.result(edit))
            is StartedEditState.Rejected -> Refinement.Rejected(state.failure.restoreRejection())
        }
    }

    private fun ended(result: ChangeRestoreResult): Refinement<RestoreTarget, ChangeRestoreRejection> =
        Refinement.Refined(RestoreTarget.Ended(result))

    private fun EditResolution.result(edit: ChangeRestoreEdit): ChangeRestoreResult =
        when (this) {
            EditResolution.NOT_WRITTEN -> ChangeRestoreResult.NotWritten(edit)
            EditResolution.ORIGINAL_PRESENT,
            EditResolution.ORIGINAL_WRITTEN -> ChangeRestoreResult.AlreadyRestored(edit)
            EditResolution.CONTENT_KEPT -> ChangeRestoreResult.Kept(edit)
        }

    private fun unfinished(): Refinement<RestoreTarget, ChangeRestoreRejection> {
        val edits =
            when (val listed = resolutions.unfinished()) {
                is UnfinishedEdits.Listed -> listed.edits
                is UnfinishedEdits.Rejected -> return Refinement.Rejected(listed.failure.restoreRejection())
            }
        val listed = mutableListOf<LiveChangePlan>()
        for (edit in edits.take(MAX_LISTED_EDITS)) {
            when (val loaded = load(edit)) {
                is Refinement.Refined -> listed += loaded.value
                is Refinement.Rejected -> return loaded
            }
        }
        return when (listed.size) {
            0 -> ended(ChangeRestoreResult.NothingUnfinished)
            1 -> Refinement.Refined(RestoreTarget.Unfinished(listed.single()))
            else -> Refinement.Rejected(several(listed, edits.size))
        }
    }

    private fun several(listed: List<LiveChangePlan>, total: Int): ChangeRestoreRejection =
        when (val edits = BoundedProtocolList.create(listed.map(LiveChangePlan::restoreEdit))) {
            is Refinement.Refined ->
                ChangeRestoreRejection.SeveralUnfinished(hostedProtocolText(root.value), edits.value, total)
            is Refinement.Rejected -> error("At most $MAX_LISTED_EDITS edits are listed")
        }

    /** A started edit always has its plan, so a plan that is not there means damaged records. */
    private fun load(edit: MutationPlanBinding): Refinement<LiveChangePlan, ChangeRestoreRejection> =
        load(
            checkNotNull(ChangePlanIdentity.parse("plan:${edit.value}")),
            absent = LiveChangePlanStoreFailure.CORRUPT_RECORD.rejected(),
        )

    private fun load(
        identity: ChangePlanIdentity,
        absent: Refinement.Rejected<ChangeRestoreRejection>,
    ): Refinement<LiveChangePlan, ChangeRestoreRejection> =
        when (val loaded = plans.loadPlan(identity)) {
            is LiveChangePlanLookup.Found ->
                if (loaded.plan.basis.observation.reference.workspaceRoot == root) Refinement.Refined(loaded.plan)
                else absent
            LiveChangePlanLookup.Missing -> absent
            is LiveChangePlanLookup.Rejected -> loaded.failure.rejected()
        }
}

private fun LiveChangePlanStoreFailure.rejected(): Refinement.Rejected<ChangeRestoreRejection> =
    rejected(
        ChangeRestoreRejection.RecordUnavailable(
            when (this) {
                LiveChangePlanStoreFailure.STORAGE_UNAVAILABLE -> ChangeRestoreRecordFailure.STORAGE_UNAVAILABLE
                LiveChangePlanStoreFailure.IDENTITY_COLLISION,
                LiveChangePlanStoreFailure.CORRUPT_RECORD,
                LiveChangePlanStoreFailure.VERSION_UNSUPPORTED -> ChangeRestoreRecordFailure.CORRUPT_RECORD
            }
        )
    )

private fun rejected(reason: ChangeRestoreRejection): Refinement.Rejected<ChangeRestoreRejection> =
    Refinement.Rejected(reason)
