package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceImportEvidence
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.ImportedSourceRootAdmission
import io.github.amichne.kast.workspace.intellij.read.NamedGradleSourceScopeFailure
import io.github.amichne.kast.workspace.intellij.read.explanation
import io.github.amichne.kast.workspace.intellij.read.readHostedConfiguration
import java.nio.file.Path

/**
 * A workspace is ready only when Kast can match the IDE modules with the Gradle model, because each query starts with
 * that match. Without this check a wait succeeds and each query after it is rejected.
 */
internal suspend fun admitSourceModel(
    project: Project,
    root: CanonicalWorkspaceRoot,
    target: IdeProjectTarget,
): IdeLifecycleResult =
    when (val configuration = readHostedConfiguration()) {
        // A query names the wrong setting itself.
        is Refinement.Rejected -> IdeLifecycleResult.Opened(target)
        is Refinement.Refined ->
            sourceModelResult(
                ImportedSourceRootAdmission.capture(project, root, configuration.value),
                target,
                PathManager.getLogDir().resolve(WorkspaceImportEvidence.HOST_LOG),
            )
    }

internal fun sourceModelResult(
    captured: Refinement<*, NamedGradleSourceScopeFailure>,
    target: IdeProjectTarget,
    log: Path,
): IdeLifecycleResult =
    when (captured) {
        is Refinement.Refined -> IdeLifecycleResult.Opened(target)
        is Refinement.Rejected ->
            when (val failure = captured.failure) {
                NamedGradleSourceScopeFailure.INDEXING -> IdeLifecycleResult.Opened(target)
                NamedGradleSourceScopeFailure.PROJECT_UNAVAILABLE ->
                    IdeLifecycleResult.Blocked(IdeLifecycleFailure.DISPOSED)
                NamedGradleSourceScopeFailure.MODEL_UNAVAILABLE,
                NamedGradleSourceScopeFailure.IDE_ROOT_INCOHERENT,
                NamedGradleSourceScopeFailure.OWNER_UNAVAILABLE,
                NamedGradleSourceScopeFailure.CAPTURE_LIMIT,
                is NamedGradleSourceScopeFailure.ModelRejected,
                is NamedGradleSourceScopeFailure.ObservationFailed,
                is NamedGradleSourceScopeFailure.ModuleOwnership,
                is NamedGradleSourceScopeFailure.RootMapping ->
                    IdeLifecycleResult.Blocked(
                        IdeLifecycleFailure.IMPORT_FAILED,
                        gradleImport =
                            GradleImportRejection(
                                cause = GradleImportFailureCause.SOURCE_MODEL_REJECTED,
                                log = log.toString(),
                                message = failure.explanation(),
                            ),
                    )
            }
    }
