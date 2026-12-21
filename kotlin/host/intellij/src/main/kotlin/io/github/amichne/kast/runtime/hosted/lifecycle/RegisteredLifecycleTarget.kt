package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import java.util.UUID

/** Resolve only a registered project whose live root still matches the requested target. */
internal suspend fun withRegisteredTarget(
    projects: Map<UUID, Project>,
    target: IdeProjectTarget,
    action: suspend (Project) -> IdeLifecycleResult,
): IdeLifecycleResult {
    val id =
        try {
            UUID.fromString(target.project)
        } catch (_: IllegalArgumentException) {
            return IdeLifecycleResult.Blocked(IdeLifecycleFailure.INVALID_REQUEST)
        }
    val stale = IdeLifecycleResult.Blocked(IdeLifecycleFailure.STALE_PROJECT)
    val project = projects[id] ?: return stale
    val root =
        when (val admitted = canonicalLifecycleRoot(project.basePath ?: return stale)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return stale
        }
    if (project.isDisposed || root.value != target.root) return stale
    return action(project)
}
