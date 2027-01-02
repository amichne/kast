package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessDetail
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessNextAction
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessReason
import kotlinx.serialization.Serializable

internal sealed interface WorkspacePreparationAction {
    data object Ready : WorkspacePreparationAction

    /** [reason] is the native observation that must change before the preparation can go on. */
    data class Wait(val reason: WorkspaceReadinessReason) : WorkspacePreparationAction

    /** [evidence] names the native observation that asked for the reload, for the Host log. */
    data class ReloadModel(val evidence: ModelReloadEvidence) : WorkspacePreparationAction

    data class Blocked(val reason: IdeLifecycleFailure) : WorkspacePreparationAction
}

/** Decisions consume detached native facts; opening revisions cannot override a current Ready observation. */
internal class WorkspaceReadinessPreparation {
    private var requestedReload = false

    fun observe(readiness: WorkspaceCapabilityReadiness): WorkspacePreparationAction =
        when (readiness) {
            is WorkspaceCapabilityReadiness.Ready -> WorkspacePreparationAction.Ready
            is WorkspaceCapabilityReadiness.Pending -> action(readiness.reason, readiness.nextAction, readiness.detail)
            is WorkspaceCapabilityReadiness.Unavailable ->
                action(readiness.reason, readiness.nextAction, readiness.detail)
            is WorkspaceCapabilityReadiness.Blocked -> action(readiness.reason, readiness.nextAction, readiness.detail)
        }

    private fun action(
        reason: WorkspaceReadinessReason,
        next: WorkspaceReadinessNextAction,
        detail: WorkspaceReadinessDetail,
    ): WorkspacePreparationAction =
        when (next) {
            WorkspaceReadinessNextAction.REFRESH_MODEL ->
                if (requestedReload) {
                    WorkspacePreparationAction.Blocked(IdeLifecycleFailure.MODEL_RELOAD_REQUIRED)
                } else {
                    requestedReload = true
                    WorkspacePreparationAction.ReloadModel(ModelReloadEvidence(reason, modelReloadDetail(detail)))
                }
            WorkspaceReadinessNextAction.OBSERVE_AGAIN,
            WorkspaceReadinessNextAction.OBSERVE_SETTLEMENT -> WorkspacePreparationAction.Wait(reason)
            WorkspaceReadinessNextAction.REOPEN_PROJECT ->
                WorkspacePreparationAction.Blocked(IdeLifecycleFailure.DISPOSED)
            WorkspaceReadinessNextAction.ATTACH_HOST ->
                WorkspacePreparationAction.Blocked(IdeLifecycleFailure.HOST_UNAVAILABLE)
            WorkspaceReadinessNextAction.SELECT_PROJECT ->
                WorkspacePreparationAction.Blocked(IdeLifecycleFailure.STALE_PROJECT)
            WorkspaceReadinessNextAction.CHECK_CONFIGURATION ->
                WorkspacePreparationAction.Blocked(
                    if (reason == WorkspaceReadinessReason.HOST_UNAVAILABLE) IdeLifecycleFailure.HOST_UNAVAILABLE
                    else IdeLifecycleFailure.PLATFORM_UNAVAILABLE
                )
        }
}

/** The bounded log record of one requested model reload: the readiness reason and the kind of its evidence. */
@Serializable
internal data class ModelReloadEvidence(val reason: WorkspaceReadinessReason, val detail: ModelReloadDetail)

@Serializable
internal enum class ModelReloadDetail {
    NO_ADDITIONAL_EVIDENCE,
    IMPORTED_MODEL_INCOMPLETE,
    IMPORTED_MODEL_UNAVAILABLE,
    PENDING_MODEL_INPUTS,
    EPOCH_REJECTED,
    UNSETTLED_READS,
}

/** A previously observed model only annotates its current rejection, so the current detail names the evidence. */
internal fun modelReloadDetail(detail: WorkspaceReadinessDetail): ModelReloadDetail =
    when (detail) {
        WorkspaceReadinessDetail.NoAdditionalEvidence -> ModelReloadDetail.NO_ADDITIONAL_EVIDENCE
        WorkspaceReadinessDetail.ImportedModelIncomplete -> ModelReloadDetail.IMPORTED_MODEL_INCOMPLETE
        WorkspaceReadinessDetail.ImportedModelUnavailable -> ModelReloadDetail.IMPORTED_MODEL_UNAVAILABLE
        is WorkspaceReadinessDetail.PendingModelInputs -> ModelReloadDetail.PENDING_MODEL_INPUTS
        is WorkspaceReadinessDetail.EpochRejected -> ModelReloadDetail.EPOCH_REJECTED
        is WorkspaceReadinessDetail.PreviouslyObservedModel -> modelReloadDetail(detail.currentDetail)
        is WorkspaceReadinessDetail.UnsettledReads -> ModelReloadDetail.UNSETTLED_READS
    }
