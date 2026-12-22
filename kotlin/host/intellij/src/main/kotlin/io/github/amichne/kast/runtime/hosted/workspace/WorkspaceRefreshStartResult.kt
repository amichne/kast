package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.UnindexedFilesScannerExecutor
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure as PublicFailure
import io.github.amichne.kast.runtime.hosted.lifecycle.ManagedHeadlessHost
import io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessNextAction
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessReason
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** How a refresh that cannot start, or that throws while starting, reports its effect result. */
internal fun PublicFailure.startResult(): WorkspaceRefreshEffectResult =
    when (this) {
        PublicFailure.UNSAVED_DOCUMENTS -> WorkspaceRefreshEffectResult.UNSAVED_DOCUMENTS
        PublicFailure.UNLINKED_BUILD -> WorkspaceRefreshEffectResult.UNLINKED_BUILD
        PublicFailure.MODEL_RELOAD_REQUIRED,
        PublicFailure.NEWER_CHANGE -> WorkspaceRefreshEffectResult.BUSY
        PublicFailure.DISPOSED -> WorkspaceRefreshEffectResult.DISPOSED
        else -> WorkspaceRefreshEffectResult.FAILED
    }

internal fun startFailure(exception: RuntimeException): WorkspaceRefreshEffectResult =
    if (exception is ProcessCanceledException) WorkspaceRefreshEffectResult.CANCELLED
    else WorkspaceRefreshEffectResult.FAILED

internal fun observeUnsettledStart(failure: WorkspaceRefreshEffectResult) {
    // A thrown scheduling call cannot establish that partially started native work terminated.
    Logger.getInstance(IntellijWorkspaceRefreshPort::class.java)
        .info("kast_workspace_refresh_start_unsettled outcome=" + Json.encodeToString(failure))
}

internal fun WorkspaceRefreshEffectResult.refreshObservation(): String =
    "kast_vfs_refresh policy=FORCED_RECONCILIATION outcome=$name"

internal fun observeForcedRefresh(outcome: WorkspaceRefreshEffectResult) {
    Logger.getInstance(IntellijWorkspaceRefreshPort::class.java).info(outcome.refreshObservation())
}

/** In the managed Host, model readiness waits until no unindexed-file scan is queued or running. */
internal fun indexingReadiness(
    project: Project,
    readiness: WorkspaceCapabilityReadiness,
): WorkspaceCapabilityReadiness {
    if (readiness !is WorkspaceCapabilityReadiness.Ready || ManagedHeadlessHost.current() == null) return readiness
    val scanner = UnindexedFilesScannerExecutor.getInstance(project)
    return if (scanner.hasQueuedTasks || scanner.isRunning.value)
        WorkspaceCapabilityReadiness.Pending(
            readiness.identity,
            WorkspaceReadinessReason.INDEXING,
            WorkspaceReadinessNextAction.OBSERVE_AGAIN,
        )
    else readiness
}
