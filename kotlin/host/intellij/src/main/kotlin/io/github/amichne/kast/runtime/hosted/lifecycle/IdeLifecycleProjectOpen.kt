package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.Path

/** The SDK task is constructed by IdeLifecycleNative only after the project store has been admitted. */
internal class IdeLifecycleProjectOpen(
    val headless: Boolean,
    val newProject: Boolean,
    val beforeOpen: suspend (Project) -> Boolean,
)

internal fun nativeLifecycleProjectTask(
    root: CanonicalWorkspaceRoot,
    importScopes: MutableList<InitialImportScope>,
): Refinement<IdeLifecycleProjectOpen, IdeLifecycleFailure> {
    val application = com.intellij.openapi.application.ApplicationManager.getApplication()
    val directory =
        if (application.isHeadlessEnvironment) {
            val host =
                ManagedHeadlessHost.current() ?: return Refinement.Rejected(IdeLifecycleFailure.UNSUPPORTED_HOST_MODE)
            when (val storage = host.admitProjectStore(root)) {
                is Refinement.Rejected -> return storage
                is Refinement.Refined -> storage.value.directory
            }
        } else Path.of(root.value).resolve(".idea")
    return Refinement.Refined(
        IdeLifecycleProjectOpen(application.isHeadlessEnvironment, newProject = !Files.exists(directory)) { opening ->
            importScopes.add(InitialImportScope(opening, root, managedHeadless = application.isHeadlessEnvironment))
            true
        }
    )
}
