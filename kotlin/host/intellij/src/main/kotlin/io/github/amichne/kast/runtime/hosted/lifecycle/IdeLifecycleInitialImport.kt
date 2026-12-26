package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.newvfs.persistent.FSRecords
import com.intellij.util.indexing.FileBasedIndex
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
    if (operation.remaining() is Refinement.Rejected)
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
 * A completed initial import still settles readiness, because the import's own completion can start another dumb cycle,
 * and making a recreated JAR visible can queue a scan. That wait allows no further model reload, since this open
 * already ran one. A remaining model obligation waits with its one reload allowed.
 */
internal suspend fun openedAfterImport(
    imported: IdeLifecycleResult,
    refreshLibraries: suspend () -> GradleLibraryRefresh = { GradleLibraryRefresh.UNCHANGED },
    awaitReady: suspend (reloadAllowed: Boolean) -> IdeLifecycleResult,
): IdeLifecycleResult {
    val reloadAllowed =
        when (imported) {
            is IdeLifecycleResult.Synced -> false
            is IdeLifecycleResult.Blocked ->
                if (imported.reason == IdeLifecycleFailure.MODEL_RELOAD_REQUIRED) true else return imported
            else -> return imported
        }
    val _ = refreshLibraries()
    return awaitReady(reloadAllowed)
}

/**
 * With file ids from a seed but no project model, the project-open scan runs before there are source roots. A later
 * link can leave those files stamped as indexed with no references. Invalidate the source roots when Gradle first
 * supplies them, before readiness. A fresh VFS and a restored project need no such repair.
 */
internal fun reindexSeededSources(project: Project) {
    if (ManagedHeadlessHost.current() == null || FSRecords.getInstance().initializationResult().vfsCreatedAnew) return
    ReadAction.run<RuntimeException> {
        if (project.isDisposed) return@run
        val roots = ProjectRootManager.getInstance(project).contentSourceRoots
        roots.forEach(FileBasedIndex.getInstance()::requestReindex)
        Logger.getInstance(InitialImportScope::class.java).info("kast_seed_source_reindex roots=${roots.size}")
    }
}
