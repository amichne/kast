package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.*
import kotlinx.coroutines.CancellationException
import org.jetbrains.plugins.gradle.service.project.GradleModuleDataIndex
import org.jetbrains.plugins.gradle.service.project.data.ExternalProjectDataCache

/**
 * Whether a capture must wait for smart mode. A semantic read answers from the indexes, so it requires them; the
 * saved-import reuse decision compares only the imported model with the IDE model, before indexing has settled.
 */
internal enum class NamedGradleCaptureIndexes {
    REQUIRED,
    NOT_REQUIRED,
}

/** Cached imported Gradle facts only. No resolver registration, sync, VFS refresh or project lookup. */
internal object LiveNamedGradleSourceScopeCapture {
    suspend fun capture(
        project: Project,
        root: CanonicalWorkspaceRoot,
        observation: IntellijReadObservation = IntellijReadObservation.None,
        limits: ReadLimits = ReadLimits.Default,
        indexes: NamedGradleCaptureIndexes = NamedGradleCaptureIndexes.REQUIRED,
    ): Refinement<NamedGradleSourceScope, NamedGradleSourceScopeFailure> {
        var stage = NamedGradleCaptureStage.PROJECT
        return try {
            readAction {
                if (project.isDisposed || !project.isOpen || !project.isInitialized) {
                    return@readAction rejected(NamedGradleSourceScopeFailure.PROJECT_UNAVAILABLE)
                }
                when (indexes) {
                    NamedGradleCaptureIndexes.REQUIRED ->
                        if (DumbService.isDumb(project))
                            return@readAction rejected(NamedGradleSourceScopeFailure.INDEXING)
                    NamedGradleCaptureIndexes.NOT_REQUIRED -> Unit
                }
                stage = NamedGradleCaptureStage.CACHE
                val cache = ExternalProjectDataCache.getInstance(project)
                val imported =
                    cache.getRootExternalProject(root.value)
                        ?: return@readAction rejected(NamedGradleSourceScopeFailure.MODEL_UNAVAILABLE)
                val index =
                    when (val captured = GradleBuildProjectIndex.capture(root, imported, observation, limits)) {
                        is Refinement.Rejected -> return@readAction captured
                        is Refinement.Refined -> captured.value
                    }
                stage = NamedGradleCaptureStage.MODULES
                val modules = ModuleManager.getInstance(project).modules
                observation.count(IntellijReadCounter.IDEA_MODULES, amount = modules.size)
                NamedGradleModuleScopeCapture(index, observation, limits)
                    .capture(
                        modules.toList(),
                        { module -> cache.findExternalProject(imported, module) },
                        kotlinSourceSetNode = GradleModuleDataIndex::findModuleNode,
                    )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cancelled: ProcessCanceledException) {
            throw cancelled
        } catch (failure: RuntimeException) {
            observation.unexpected(
                IntellijReadUnexpectedFailure.capture(IntellijReadStage.MODEL_CAPTURE, failure, limits)
            )
            rejected(NamedGradleSourceScopeFailure.ObservationFailed(stage))
        }
    }

    private fun rejected(failure: NamedGradleSourceScopeFailure) = Refinement.Rejected(failure)
}
