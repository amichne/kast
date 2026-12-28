package io.github.amichne.kast.runtime.hosted.restore

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationHistory
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.contract.LiveChangePlanLookup
import io.github.amichne.kast.change.contract.LiveChangePlanStore
import io.github.amichne.kast.change.contract.LiveChangePlanStoreFailure
import io.github.amichne.kast.evidence.contract.EditResolutionStore
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ChangeRestoreRecordFailure
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreTargetDocument
import io.github.amichne.kast.protocol.contract.MAX_LISTED_EDITS
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.runtime.hosted.hostedProtocolText
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot

internal sealed interface RestoreTarget {
    data object NothingUnfinished : RestoreTarget

    /** The attempt stopped before it could write. No record of the file exists. */
    data class NotWritten(val plan: LiveChangePlan) : RestoreTarget

    data class Started(val plan: LiveChangePlan) : RestoreTarget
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
            LiveChangeApplicationHistory.Attempted -> Refinement.Refined(RestoreTarget.Started(plan))
            LiveChangeApplicationHistory.Withheld -> Refinement.Refined(RestoreTarget.NotWritten(plan))
            LiveChangeApplicationHistory.Missing -> absent
            is LiveChangeApplicationHistory.Rejected -> attempted.failure.rejected()
        }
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
            0 -> Refinement.Refined(RestoreTarget.NothingUnfinished)
            1 -> Refinement.Refined(RestoreTarget.Started(listed.single()))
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
