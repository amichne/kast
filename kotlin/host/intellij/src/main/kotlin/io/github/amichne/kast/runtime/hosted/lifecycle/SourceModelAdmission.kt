package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.runtime.hosted.HostedEndpointService
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceImportEvidence
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IdeRootMappingFailure
import io.github.amichne.kast.workspace.intellij.read.ImportedSourceRootAdmission
import io.github.amichne.kast.workspace.intellij.read.NamedGradleSourceScopeFailure
import io.github.amichne.kast.workspace.intellij.read.explanation
import io.github.amichne.kast.workspace.intellij.read.readHostedConfiguration
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The native observations of one opened project. */
internal suspend fun admitSourceModel(
    project: Project,
    root: CanonicalWorkspaceRoot,
    target: IdeProjectTarget,
    readiness: IdeLifecycleReadiness,
): IdeLifecycleResult =
    admitSourceModel(
        target = target,
        log = PathManager.getLogDir().resolve(WorkspaceImportEvidence.HOST_LOG),
        settle = {
            readiness.awaitScanned { operation ->
                lifecycleVfsFailure(project.getService(HostedEndpointService::class.java), operation)
            }
        },
        capture = { captureSourceModel(project, root) },
        refreshSourceRoots = { refreshImportedSourceRoots(project) },
    )

/**
 * A workspace is ready only when Kast can match the IDE modules with the Gradle model, because each query starts with
 * that match. Without this check a wait succeeds and each query after it is rejected.
 *
 * An import can add a source root that is on disk before IntelliJ has a file for it. One refresh covers every such
 * root, so the second match is the answer. New files start an index, so readiness settles again before that match.
 */
internal suspend fun admitSourceModel(
    target: IdeProjectTarget,
    log: Path,
    settle: suspend () -> IdeLifecycleResult,
    capture: suspend () -> Refinement<*, NamedGradleSourceScopeFailure>,
    refreshSourceRoots: suspend () -> Unit,
): IdeLifecycleResult {
    val settled = settle()
    if (settled !is IdeLifecycleResult.Opened) return settled
    val captured = capture()
    if (!captured.awaitsSourceFolder()) return sourceModelResult(captured, target, log)
    refreshSourceRoots()
    val refreshed = settle()
    return if (refreshed is IdeLifecycleResult.Opened) sourceModelResult(capture(), target, log) else refreshed
}

private fun Refinement<*, NamedGradleSourceScopeFailure>.awaitsSourceFolder(): Boolean {
    val mapping = (this as? Refinement.Rejected)?.failure as? NamedGradleSourceScopeFailure.RootMapping
    return mapping?.cause is IdeRootMappingFailure.SourceFolderUnavailable
}

/** A query names a wrong setting itself, so a rejected configuration leaves the model admitted. */
private suspend fun captureSourceModel(
    project: Project,
    root: CanonicalWorkspaceRoot,
): Refinement<*, NamedGradleSourceScopeFailure> =
    when (val configuration = readHostedConfiguration()) {
        is Refinement.Rejected -> Refinement.Refined(Unit)
        is Refinement.Refined -> ImportedSourceRootAdmission.capture(project, root, configuration.value)
    }

/** Load each source root that the IDE model names and the disk holds, but that IntelliJ has no file for. */
private suspend fun refreshImportedSourceRoots(project: Project, dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    val declared = readAction {
        if (project.isDisposed) emptyList()
        else
            ModuleManager.getInstance(project).modules.flatMap { module ->
                ModuleRootManager.getInstance(module)
                    .contentEntries
                    .flatMap { it.sourceFolders.toList() }
                    .filter { it.file == null }
                    .map { VfsUtilCore.urlToPath(it.url) }
            }
    }
    withContext(dispatcher) {
        val files = PathManager.getLogDir().fileSystem
        val present = declared.distinct().map { files.getPath(it) }.filter(Files::exists)
        if (present.isNotEmpty()) LocalFileSystem.getInstance().refreshNioFiles(present)
        Logger.getInstance(IdeLifecycleNative::class.java).info("kast_source_root_refresh roots=${present.size}")
    }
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
