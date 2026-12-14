package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshCommand
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshEffect
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult
import io.github.amichne.kast.runtime.hosted.HostedEndpointService
import io.github.amichne.kast.runtime.hosted.workspace.observeWorkspaceRefresh
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Native link selection runs on EDT; model observation and owner submission run on the background boundary. */
private suspend fun requestInitialWorkspaceImport(
    project: Project,
    endpoint: HostedEndpointService,
    root: CanonicalWorkspaceRoot,
    operation: NativeWorkspacePreparation,
): WorkspaceRefreshResult {
    val link = withContext(Dispatchers.EDT) { gradleLinkObservation(project, root) }
    return observeWorkspaceRefresh {
        when (link) {
            GradleLinkObservation.UNLINKED -> endpoint.lifecycleInitialImport(operation.requestId, operation.deadline)
            GradleLinkObservation.ROOT ->
                when (val remaining = operation.remaining()) {
                    is Refinement.Rejected ->
                        WorkspaceRefreshResult.Failed(operation.requestId, WorkspaceRefreshFailure.DEADLINE_EXCEEDED)
                    is Refinement.Refined ->
                        endpoint.lifecycleRefresh(
                            WorkspaceRefreshCommand.Request(
                                operation.requestId,
                                WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD,
                                remaining.value.protocolMillis(),
                            )
                        )
                }
            GradleLinkObservation.OTHER_ROOT -> WorkspaceRefreshResult.Rejected(WorkspaceRefreshFailure.UNLINKED_BUILD)
        }
    }
}

internal suspend fun awaitInitialWorkspaceImport(
    project: Project,
    endpoint: HostedEndpointService,
    root: CanonicalWorkspaceRoot,
    operation: NativeWorkspacePreparation,
    scopes: List<InitialImportScope>,
    await: suspend (WorkspaceRefreshResult, () -> Unit) -> IdeLifecycleResult,
): IdeLifecycleResult {
    // A delayed IntelliJ restore can replace a Gradle model that was imported before the restore finished.
    if (
        !awaitLifecycleCondition(operation.deadline, operation.nanoTime) {
            project.isDisposed || scopes.all(InitialImportScope::canImportModel)
        }
    )
        return IdeLifecycleResult.Blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED)
    if (project.isDisposed) return IdeLifecycleResult.Blocked(IdeLifecycleFailure.DISPOSED)
    val initial = requestInitialWorkspaceImport(project, endpoint, root, operation)
    val resume = { scopes.forEach(InitialImportScope::resumeScanning) }
    return try {
        await(initial, resume)
    } finally {
        resume()
    }
}

/**
 * A completed initial import still settles readiness, because the import's own completion can start another dumb cycle.
 * That wait allows no further model reload, since this open already ran one. A remaining model obligation waits with
 * its one reload allowed.
 */
internal suspend fun openedAfterImport(
    imported: IdeLifecycleResult,
    awaitReady: suspend (reloadAllowed: Boolean) -> IdeLifecycleResult,
): IdeLifecycleResult =
    when (imported) {
        is IdeLifecycleResult.Synced -> awaitReady(false)
        is IdeLifecycleResult.Blocked ->
            if (imported.reason == IdeLifecycleFailure.MODEL_RELOAD_REQUIRED) awaitReady(true) else imported
        else -> imported
    }
