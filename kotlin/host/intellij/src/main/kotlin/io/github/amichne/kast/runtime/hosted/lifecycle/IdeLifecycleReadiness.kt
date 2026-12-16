package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessNextAction
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessReason
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** Available only during the opening of a model that passed the managed import check. */
internal fun interface ManagedInputRecheck {
    suspend fun compare(): Refinement<ManagedImportReuse, IdeLifecycleFailure>
}

/** One bounded existing-project readiness sequence, with at most one Kast-owned model reload. */
internal class IdeLifecycleReadiness(
    private val isDisposed: () -> Boolean,
    private val target: IdeProjectTarget,
    private val observe: () -> WorkspaceCapabilityReadiness,
    private val reloadModel: suspend () -> IdeLifecycleResult,
    private val operation: NativeWorkspacePreparation,
    private var recheckInputs: ManagedInputRecheck? = null,
) {
    private val preparation = WorkspaceReadinessPreparation()

    suspend fun await(): IdeLifecycleResult {
        val remaining =
            when (val admitted = operation.remaining()) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED)
            }
        return withTimeoutOrNull(remaining.duration) { observeUntilSettled() }
            ?: blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED)
    }

    private suspend fun observeUntilSettled(): IdeLifecycleResult {
        while (true) {
            if (isDisposed()) return blocked(IdeLifecycleFailure.DISPOSED)
            when (val step = step()) {
                ReadinessStep.Wait -> delay(POLL_MILLIS)
                ReadinessStep.Recheck -> {
                    currentCoroutineContext().ensureActive()
                    if (operation.remaining() is Refinement.Rejected)
                        return blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED)
                }
                is ReadinessStep.Finished -> return step.result
            }
        }
    }

    private suspend fun step(): ReadinessStep {
        val current = observe()
        // Opening scans can deliver changes after the initial comparison. Only a new checksum match can cover
        // them. Observe readiness again, reserving the single reload for a mismatch or a still newer event.
        val check = recheckInputs
        if (check != null && current.hasPendingInputs()) {
            recheckInputs = null
            when (val compared = check.compare()) {
                is Refinement.Rejected -> return ReadinessStep.Finished(blocked(compared.failure))
                is Refinement.Refined -> if (compared.value == ManagedImportReuse.CURRENT) return ReadinessStep.Recheck
            }
        }
        return when (val action = preparation.observe(current)) {
            WorkspacePreparationAction.Ready -> {
                operation.enter(io.github.amichne.kast.protocol.contract.IdeLifecycleStage.ADMISSION)
                ReadinessStep.Finished(IdeLifecycleResult.Opened(target))
            }
            WorkspacePreparationAction.Wait -> ReadinessStep.Wait
            is WorkspacePreparationAction.ReloadModel -> {
                recheckInputs = null
                com.intellij.openapi.diagnostic.Logger.getInstance(IdeLifecycleReadiness::class.java)
                    .info(
                        "kast_model_reload_requested " +
                            Json.encodeToString(ModelReloadEvidence.serializer(), action.evidence)
                    )
                when (val result = reloadModel()) {
                    // A completed reload warrants an immediate observation. Only a pending observation needs a poll.
                    is IdeLifecycleResult.Synced -> ReadinessStep.Recheck
                    else -> ReadinessStep.Finished(result)
                }
            }
            is WorkspacePreparationAction.Blocked -> ReadinessStep.Finished(blocked(action.reason))
        }
    }

    private fun WorkspaceCapabilityReadiness.hasPendingInputs(): Boolean =
        this is WorkspaceCapabilityReadiness.Unavailable &&
            reason == WorkspaceReadinessReason.MODEL_INCOMPLETE &&
            nextAction == WorkspaceReadinessNextAction.REFRESH_MODEL &&
            modelReloadDetail(detail) == ModelReloadDetail.PENDING_MODEL_INPUTS

    private fun blocked(failure: IdeLifecycleFailure) = IdeLifecycleResult.Blocked(failure)

    private sealed interface ReadinessStep {
        data object Wait : ReadinessStep

        data object Recheck : ReadinessStep

        data class Finished(val result: IdeLifecycleResult) : ReadinessStep
    }

    private companion object {
        const val POLL_MILLIS = 100L
    }
}
