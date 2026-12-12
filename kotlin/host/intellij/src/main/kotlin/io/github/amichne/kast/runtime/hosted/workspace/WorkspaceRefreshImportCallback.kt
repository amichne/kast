package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.build.events.MessageEvent
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationEvent
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemBuildEvent
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemResolveProjectTask
import com.intellij.openapi.externalSystem.service.notification.ExternalSystemProgressNotificationManager
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.util.concurrent.CompletableFuture
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What an imported project structure proves about the build at its root. */
internal enum class ImportedRootBuild {
    NO_STRUCTURE,

    /**
     * The root build stopped during configuration. Its included builds configure first, so their modules can still be
     * present; queries need the root build's model.
     */
    ROOT_MODULE_MISSING,
    IMPORTED,
}

/**
 * A build that stops during configuration still reaches the success callback. Every imported Gradle build has its root
 * module, the module linked to the project's own path.
 */
internal fun importedRootBuild(structure: DataNode<ProjectData>?): ImportedRootBuild {
    if (structure == null) return ImportedRootBuild.NO_STRUCTURE
    val root = structure.data.linkedExternalProjectPath
    return if (
        ExternalSystemApiUtil.getChildren(structure, ProjectKeys.MODULE).any {
            it.data.linkedExternalProjectPath == root
        }
    )
        ImportedRootBuild.IMPORTED
    else ImportedRootBuild.ROOT_MODULE_MISSING
}

internal fun importedModelResult(structure: DataNode<ProjectData>?): WorkspaceRefreshEffectResult =
    when (importedRootBuild(structure)) {
        ImportedRootBuild.NO_STRUCTURE,
        ImportedRootBuild.ROOT_MODULE_MISSING -> WorkspaceRefreshEffectResult.FAILED
        ImportedRootBuild.IMPORTED -> WorkspaceRefreshEffectResult.SUCCEEDED
    }

/** The import callback omits cancellation; the task listener supplies that terminal signal after native work ends. */
internal class WorkspaceRefreshImportCallback(
    private val project: Project,
    private val root: CanonicalWorkspaceRoot,
    complete: (WorkspaceRefreshEffectResult) -> Unit,
) : Disposable {
    // IntelliJ keeps its callback in build history. Its future adapter releases our dependent after completion.
    val nativeCompletion = CompletableFuture<Void>()
    private var abortedBeforeStart = false
    private val manager = ExternalSystemProgressNotificationManager.getInstance()

    // The import task, its failure and its sync errors explain an IMPORT_FAILED in the Host log.
    @Volatile private var importTask: ExternalSystemTaskId? = null
    @Volatile private var importFailure: Exception? = null
    private val syncErrors = WorkspaceImportSyncErrors()
    private val listener: ExternalSystemTaskNotificationListener =
        object : ExternalSystemTaskNotificationListener {
            override fun onStart(id: ExternalSystemTaskId, workingDir: String) {
                if (
                    id.projectSystemId != IntellijWorkspaceRefreshPort.GRADLE ||
                        id.type != ExternalSystemTaskType.RESOLVE_PROJECT ||
                        id.findProject() !== project
                )
                    return
                val task =
                    ExternalSystemProcessingManager.getInstance().findTask(id) as? ExternalSystemResolveProjectTask
                        ?: return
                if (task.externalProjectPath == root.value) {
                    importTask = id
                    completion.started(id)
                }
            }

            override fun onStatusChange(event: ExternalSystemTaskNotificationEvent) {
                val message = (event as? ExternalSystemBuildEvent)?.buildEvent as? MessageEvent ?: return
                if (event.id == importTask && message.kind == MessageEvent.Kind.ERROR)
                    syncErrors.record(message.message)
            }

            override fun onFailure(id: ExternalSystemTaskId, e: Exception) {
                if (id == importTask) importFailure = e
            }

            override fun onCancel(id: ExternalSystemTaskId) = completion.cancelled(id)

            override fun onEnd(id: ExternalSystemTaskId) = completion.ended(id)
        }
    private val completion: WorkspaceRefreshImportCompletion<ExternalSystemTaskId> =
        WorkspaceRefreshImportCompletion(
            complete = { result ->
                if (result != WorkspaceRefreshEffectResult.RETIRED) {
                    nativeCompletion.cancel(false)
                    manager.removeNotificationListener(listener)
                    if (!Disposer.isDisposed(this)) Disposer.dispose(this)
                }
                complete(result)
            },
            observe = { observation ->
                Logger.getInstance(WorkspaceRefreshImportCallback::class.java)
                    .info("kast_workspace_import " + Json.encodeToString(observation))
            },
        )

    init {
        nativeCompletion.whenComplete { _, failure ->
            val result =
                when {
                    project.isDisposed -> WorkspaceRefreshEffectResult.DISPOSED
                    failure != null -> WorkspaceRefreshEffectResult.FAILED
                    // This is the same model source that ExternalSystemUtil reads before its success callback.
                    else ->
                        importedModelResult(
                            ProjectDataManager.getInstance()
                                .getExternalProjectData(project, IntellijWorkspaceRefreshPort.GRADLE, root.value)
                                ?.externalProjectStructure
                        )
                }
            // The task's own failure is unwrapped; the callback's can arrive wrapped, or not at all.
            if (result == WorkspaceRefreshEffectResult.FAILED) observeFailure(importFailure ?: failure)
            completion.finished(result)
        }
        manager.addNotificationListener(listener)
        if (!Disposer.tryRegister(project, this)) dispose()
    }

    private fun observeFailure(failure: Throwable?) {
        val observation = importFailureObservation(failure, java.nio.file.Path.of(root.value), syncErrors)
        Logger.getInstance(WorkspaceRefreshImportCallback::class.java)
            .info("kast_workspace_import_failure " + Json.encodeToString(observation))
    }

    fun failedStartCall(result: WorkspaceRefreshEffectResult) = completion.finished(result)

    fun abortBeforeStart() {
        abortedBeforeStart = true
        nativeCompletion.cancel(false)
        manager.removeNotificationListener(listener)
        if (!Disposer.isDisposed(this)) Disposer.dispose(this)
    }

    override fun dispose() {
        if (!abortedBeforeStart) completion.retired()
    }
}
