package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManager
import com.intellij.openapi.project.Project
import java.util.concurrent.atomic.AtomicBoolean

internal enum class ImportedModelRestore {
    RESTORED,
    DISPOSED,
    DEADLINE_EXCEEDED,
}

/**
 * IntelliJ restores Gradle data and applies the cached project model independently. The latter can invalidate an
 * immediate read or replace a new import, so both must settle before choosing whether to reuse the model.
 */
internal suspend fun awaitImportedModelRestore(
    project: Project,
    operation: NativeWorkspacePreparation,
    scopes: List<InitialImportScope>,
): ImportedModelRestore =
    awaitImportedModelRestore(
        operation = operation,
        isDisposed = project::isDisposed,
        projectModelApplied = { scopes.all(InitialImportScope::canImportModel) },
    ) { restored ->
        ExternalProjectsManager.getInstance(project).runWhenInitializedInBackground(restored)
    }

internal suspend fun awaitImportedModelRestore(
    operation: NativeWorkspacePreparation,
    isDisposed: () -> Boolean,
    projectModelApplied: () -> Boolean,
    whenRestored: (() -> Unit) -> Unit,
): ImportedModelRestore {
    val restored = AtomicBoolean(false)
    whenRestored { restored.set(true) }
    val settled =
        awaitLifecycleCondition(operation.deadline, operation.nanoTime) {
            isDisposed() || (restored.get() && projectModelApplied())
        }
    return when {
        isDisposed() -> ImportedModelRestore.DISPOSED
        settled -> ImportedModelRestore.RESTORED
        else -> ImportedModelRestore.DEADLINE_EXCEEDED
    }
}
