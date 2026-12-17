package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.runtime.hosted.HostedEndpointService
import io.github.amichne.kast.runtime.hosted.HostedVfsRefreshOutcome

/** Only a newly opened project needs to wait for native initialization before refreshing its workspace. */
internal suspend fun openingVfsFailure(
    project: Project,
    endpoint: HostedEndpointService,
    operation: NativeWorkspacePreparation,
    initialized: () -> Boolean = { true },
): IdeLifecycleFailure? {
    val ready =
        awaitLifecycleCondition(operation.deadline, operation.nanoTime) {
            project.isDisposed || (initialized() && endpoint.lifecycleRefreshReady())
        }
    if (!ready) return IdeLifecycleFailure.DEADLINE_EXCEEDED
    if (project.isDisposed) return IdeLifecycleFailure.DISPOSED
    return lifecycleVfsFailure(endpoint, operation)
}

/** Project VFS readiness projected into the finite lifecycle failure contract. */
internal suspend fun lifecycleVfsFailure(
    endpoint: HostedEndpointService,
    operation: NativeWorkspacePreparation,
): IdeLifecycleFailure? {
    val remaining =
        when (val admitted = operation.remaining()) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return IdeLifecycleFailure.DEADLINE_EXCEEDED
        }
    return when (endpoint.lifecycleVfsRefresh(remaining)) {
        HostedVfsRefreshOutcome.READY -> null
        HostedVfsRefreshOutcome.UNSAVED_DOCUMENTS -> IdeLifecycleFailure.UNSAVED_DOCUMENTS
        HostedVfsRefreshOutcome.DEADLINE_EXCEEDED -> IdeLifecycleFailure.DEADLINE_EXCEEDED
        HostedVfsRefreshOutcome.PROJECT_DISPOSED -> IdeLifecycleFailure.DISPOSED
        HostedVfsRefreshOutcome.ROOT_UNAVAILABLE,
        HostedVfsRefreshOutcome.FAILED -> IdeLifecycleFailure.PLATFORM_UNAVAILABLE
    }
}
