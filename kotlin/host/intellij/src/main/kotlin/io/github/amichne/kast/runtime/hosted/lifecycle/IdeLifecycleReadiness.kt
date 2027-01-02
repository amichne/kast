package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.WorkspaceInspectionReadinessReason
import io.github.amichne.kast.runtime.hosted.workspace.ModelInputDemand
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

/** What one open of a project can still do about a model that misses a change. */
internal sealed interface ModelReload {
    class Allowed(val run: suspend () -> IdeLifecycleResult) : ModelReload

    /** This open already ran its one Kast-owned import, and another obligation ends the preparation. */
    data object Spent : ModelReload
}

/**
 * One bounded existing-project readiness sequence, with at most one Kast-owned model reload.
 *
 * Ready must hold on every observation for [SETTLE_NANOS] before preparation completes. One Ready sample can fall
 * between two native dumb cycles, and a query admitted there is rejected after evaluation.
 *
 * A second [await] settles again within the same reload allowance.
 */
internal class IdeLifecycleReadiness(
    private val isDisposed: () -> Boolean,
    private val target: IdeProjectTarget,
    private val observe: (ModelInputDemand) -> WorkspaceCapabilityReadiness,
    private val modelReload: ModelReload,
    private val operation: NativeWorkspacePreparation,
    private var recheckInputs: ManagedInputRecheck? = null,
    private val reportWait: (WorkspaceInspectionReadinessReason?) -> Unit = {},
) {
    private var demand: ModelInputDemand =
        when (modelReload) {
            is ModelReload.Allowed -> ModelInputDemand.Latest
            ModelReload.Spent -> ModelInputDemand.LastImport
        }
    private val preparation = WorkspaceReadinessPreparation()
    private var readySinceNanos: Long? = null
    private var waitingFor: WorkspaceInspectionReadinessReason? = null

    suspend fun await(): IdeLifecycleResult {
        readySinceNanos = null
        val remaining =
            when (val admitted = operation.remaining()) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED)
            }
        return withTimeoutOrNull(remaining.duration) { observeUntilSettled() } ?: expired()
    }

    /**
     * The file watcher starts to watch the imported roots during the import, and its reports are complete only after
     * one full scan of these roots. That scan belongs to the preparation: a read allows time for reported changes only.
     * The scan can find changed files, so readiness settles again after it.
     */
    suspend fun awaitScanned(scan: suspend (NativeWorkspacePreparation) -> IdeLifecycleFailure?): IdeLifecycleResult {
        val settled = await()
        if (settled !is IdeLifecycleResult.Opened) return settled
        val failure = scan(operation)
        return if (failure == null) await() else blocked(failure)
    }

    private suspend fun observeUntilSettled(): IdeLifecycleResult {
        while (true) {
            if (isDisposed()) return blocked(IdeLifecycleFailure.DISPOSED)
            when (val step = step()) {
                ReadinessStep.Wait -> delay(POLL_MILLIS)
                ReadinessStep.Recheck -> {
                    currentCoroutineContext().ensureActive()
                    if (operation.remaining() is Refinement.Rejected) return expired()
                }
                is ReadinessStep.Finished -> return step.result
            }
        }
    }

    private suspend fun step(): ReadinessStep {
        val current = observe(demand)
        // Opening scans can deliver changes after the initial comparison. Only a new checksum match can cover
        // them. Observe readiness again, reserving the single reload for a mismatch or a still newer event.
        val check = recheckInputs
        if (check != null && current.hasPendingInputs()) {
            recheckInputs = null
            // Pending inputs interrupt Ready, so the settle window restarts after the comparison.
            readySinceNanos = null
            when (val compared = check.compare()) {
                is Refinement.Rejected -> return ReadinessStep.Finished(blocked(compared.failure))
                is Refinement.Refined -> if (compared.value == ManagedImportReuse.CURRENT) return ReadinessStep.Recheck
            }
        }
        return when (val action = preparation.observe(current)) {
            WorkspacePreparationAction.Ready -> settledReady()
            is WorkspacePreparationAction.Wait -> {
                readySinceNanos = null
                record(action.reason.document())
                ReadinessStep.Wait
            }
            is WorkspacePreparationAction.ReloadModel -> {
                readySinceNanos = null
                recheckInputs = null
                com.intellij.openapi.diagnostic.Logger.getInstance(IdeLifecycleReadiness::class.java)
                    .info(
                        "kast_model_reload_requested " +
                            Json.encodeToString(ModelReloadEvidence.serializer(), action.evidence)
                    )
                when (val result = reload()) {
                    // A completed reload warrants an immediate observation. Only a pending observation needs a poll.
                    is IdeLifecycleResult.Synced -> {
                        demand = ModelInputDemand.LastImport
                        ReadinessStep.Recheck
                    }
                    is IdeLifecycleResult.Inspected,
                    is IdeLifecycleResult.HostSettling,
                    is IdeLifecycleResult.HostSettled,
                    is IdeLifecycleResult.HostResumed,
                    is IdeLifecycleResult.HostStopRequested,
                    is IdeLifecycleResult.Pending,
                    is IdeLifecycleResult.Opened,
                    is IdeLifecycleResult.Presented,
                    is IdeLifecycleResult.Configured,
                    is IdeLifecycleResult.Released,
                    is IdeLifecycleResult.Closed,
                    is IdeLifecycleResult.Blocked -> ReadinessStep.Finished(result)
                }
            }
            is WorkspacePreparationAction.Blocked -> ReadinessStep.Finished(blocked(action.reason))
        }
    }

    /**
     * A reload observes an import that the IDE runs already, and that one can have begun before the change. It is over
     * when the first reload answers, so the second one is Kast's own.
     */
    private suspend fun reload(): IdeLifecycleResult {
        val required = blocked(IdeLifecycleFailure.MODEL_RELOAD_REQUIRED)
        return when (modelReload) {
            is ModelReload.Allowed -> {
                val first = modelReload.run()
                if (first == required) modelReload.run() else first
            }
            ModelReload.Spent -> required
        }
    }

    private fun WorkspaceCapabilityReadiness.hasPendingInputs(): Boolean =
        this is WorkspaceCapabilityReadiness.Unavailable &&
            reason == WorkspaceReadinessReason.MODEL_INCOMPLETE &&
            nextAction == WorkspaceReadinessNextAction.REFRESH_MODEL &&
            modelReloadDetail(detail) == ModelReloadDetail.PENDING_MODEL_INPUTS

    /** The deadline alone does not tell what the project did not do. */
    private fun expired() =
        IdeLifecycleResult.Blocked(
            IdeLifecycleFailure.DEADLINE_EXCEEDED,
            preparation = operation.timing().copy(waitingFor = waitingFor),
        )

    /** One line for each change, because a large project is polled for many minutes. */
    private fun record(reason: WorkspaceInspectionReadinessReason?) {
        if (reason == waitingFor) return
        waitingFor = reason
        reportWait(reason)
        com.intellij.openapi.diagnostic.Logger.getInstance(IdeLifecycleReadiness::class.java)
            .info("kast_preparation_wait reason=${reason?.name ?: "NONE"}")
    }

    private fun blocked(failure: IdeLifecycleFailure) = IdeLifecycleResult.Blocked(failure)

    private sealed interface ReadinessStep {
        data object Wait : ReadinessStep

        data object Recheck : ReadinessStep

        data class Finished(val result: IdeLifecycleResult) : ReadinessStep
    }

    /** A Ready observation finishes preparation only after Ready has held for [SETTLE_NANOS]. */
    private fun settledReady(): ReadinessStep {
        record(null)
        val now = operation.nanoTime()
        val since = readySinceNanos ?: now.also { readySinceNanos = it }
        if (now - since < SETTLE_NANOS) return ReadinessStep.Wait
        val _ = operation.enter(io.github.amichne.kast.protocol.contract.IdeLifecycleStage.ADMISSION)
        return ReadinessStep.Finished(IdeLifecycleResult.Opened(target))
    }

    private companion object {
        const val POLL_MILLIS = 100L

        /** Three consecutive Ready observations at [POLL_MILLIS]. */
        const val SETTLE_NANOS = 2 * POLL_MILLIS * 1_000_000L
    }
}
