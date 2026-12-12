package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.LiveChangeBasis
import io.github.amichne.kast.change.contract.LiveReplaceBodyChangePlan
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.IdeReadContentView
import io.github.amichne.kast.workspace.contract.LiveSemanticReadReference
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

internal data class HistoricalBodyResult(
    val after: LiveChangeBasis,
    val postimage: WorkspaceSourceContentHash,
    val freshReference: BodyExactReference,
)

/** Historical body replacement proof; it does not restore a live selector or permission to write. */
class HistoricalLiveReplaceBodyReceipt
private constructor(
    override val plan: LiveReplaceBodyChangePlan,
    override val after: LiveChangeBasis,
    val postimage: WorkspaceSourceContentHash,
    val freshReference: BodyExactReference,
    val execution: HistoricalLiveExecution,
    override val recovery: HistoricalLiveRecovery,
) : HistoricalLiveChangeReceipt {
    override val identity: ChangeReceiptIdentity
        get() = LiveReplaceBodyReceiptCodec.identity(this)

    internal companion object {
        @Suppress("ComplexCondition") // The resulting read must retain owner, model, epoch, and committed content.
        fun restore(
            plan: LiveReplaceBodyChangePlan,
            result: HistoricalBodyResult,
            execution: HistoricalLiveExecution,
            recovery: HistoricalLiveRecovery,
        ): Refinement<HistoricalLiveReplaceBodyReceipt, LiveReceiptFailure> {
            if (!execution.matches(plan)) return Refinement.Rejected(LiveReceiptFailure.APPROVAL_MISMATCH)
            val (after, postimage, freshReference) = result
            val before = plan.basis.observation
            if (
                after.reference.workspaceRoot != before.reference.workspaceRoot ||
                    after.reference.host != before.reference.host ||
                    after.reference.epoch.value < before.reference.epoch.value ||
                    after.reference.contentView != IdeReadContentView.SAVED_PSI_COMMITTED ||
                    after.reference.version != LiveSemanticReadReference.VERSION ||
                    after.model.workspaceRoot != before.model.workspaceRoot ||
                    after.model.sourceRoots != before.model.sourceRoots
            )
                return Refinement.Rejected(LiveReceiptFailure.RESULTING_BASIS_MISMATCH)
            if (postimage != plan.expectedPostimage)
                return Refinement.Rejected(LiveReceiptFailure.SOURCE_POSTIMAGE_MISMATCH)
            if (recovery.binding != plan.planId || recovery.preparedDigest == recovery.appliedDigest)
                return Refinement.Rejected(LiveReceiptFailure.RECOVERY_MISMATCH)
            return Refinement.Refined(
                HistoricalLiveReplaceBodyReceipt(
                    plan = plan,
                    after = after,
                    postimage = postimage,
                    freshReference = freshReference,
                    execution = execution,
                    recovery = recovery,
                )
            )
        }
    }
}
