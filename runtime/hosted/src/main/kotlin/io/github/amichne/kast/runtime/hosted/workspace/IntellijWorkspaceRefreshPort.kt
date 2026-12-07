package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshEffect
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure as PublicFailure
import io.github.amichne.kast.runtime.hosted.ProjectDocumentPreparation
import io.github.amichne.kast.runtime.hosted.lifecycle.ManagedHeadlessHost
import io.github.amichne.kast.runtime.hosted.lifecycle.prepareProjectJbr
import io.github.amichne.kast.runtime.hosted.prepareProjectDocuments
import io.github.amichne.kast.runtime.hosted.saveProjectDocuments
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.plugins.gradle.service.GradleInstallationManager
import org.jetbrains.plugins.gradle.service.execution.GradleDaemonJvmHelper
import org.jetbrains.plugins.gradle.service.project.open.setupGradleSettings
import org.jetbrains.plugins.gradle.settings.GradleDefaultProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.validateGradleJavaHome

/** Effect boundary for exactly the existing project's linked root; never opens or links a project. */
internal class IntellijWorkspaceRefreshPort(
    private val project: Project,
    private val root: CanonicalWorkspaceRoot,
    private val query: HostedQueryService,
    private val modelInputs: WorkspaceRefreshModelBoundary,
) : WorkspaceRefreshPort {
    private sealed interface LinkState {
        data object Existing : LinkState

        data class Initial(val settings: org.jetbrains.plugins.gradle.settings.GradleProjectSettings) : LinkState
    }

    private var linkState: LinkState = LinkState.Existing

    /** Granted only for a newly created managed Project, never from semantic request admission. */
    fun prepareInitialLink(): Refinement<Unit, PublicFailure> {
        com.intellij.openapi.application.ApplicationManager.getApplication().assertIsDispatchThread()
        if (project.isDisposed) return Refinement.Rejected(PublicFailure.DISPOSED)
        if (!TrustedProjects.isProjectTrusted(project)) return Refinement.Rejected(PublicFailure.UNLINKED_BUILD)
        if (!saveProjectDocuments(root)) return Refinement.Rejected(PublicFailure.UNSAVED_DOCUMENTS)
        if (ExternalSystemApiUtil.getSettings(project, GRADLE).linkedProjectsSettings.isNotEmpty())
            return Refinement.Rejected(PublicFailure.UNLINKED_BUILD)
        val headless = ManagedHeadlessHost.current()
        if (headless != null) {
            when (val jbr = headless.prepareProjectJbr(project)) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return jbr
            }
        }
        val path = java.nio.file.Path.of(root.value)
        val settings =
            if (headless == null) org.jetbrains.plugins.gradle.service.project.open.createLinkSettings(path, project)
            else
                when (val selected = privateGradleSettings(headless, path)) {
                    is Refinement.Refined -> selected.value
                    is Refinement.Rejected -> return selected
                }
        linkState = LinkState.Initial(settings)
        return Refinement.Refined(Unit)
    }

    private fun privateGradleSettings(
        headless: ManagedHeadlessHost,
        root: Path,
    ): Refinement<GradleProjectSettings, PublicFailure> {
        GradleSettings.getInstance(project).setupGradleSettings()
        val settings = GradleDefaultProjectSettings.createProjectSettings(root.toString())
        val version = GradleInstallationManager.guessGradleVersion(settings)
        if (version == null)
            return rejectPrivateGradleJvmSettings(PrivateGradleJvmFailure.GRADLE_DISTRIBUTION_UNAVAILABLE)
        if (GradleDaemonJvmHelper.isProjectUsingDaemonJvmCriteria(root, version)) {
            recordPrivateGradleJvm(PrivateGradleJvmObservation.DaemonCriteria)
            return Refinement.Refined(settings)
        }
        val declaration = privateGradleJvmDeclaration(project, root)
        val bundledHome = headless.environment.gradleJavaHome.toString()
        val observations = linkedMapOf<String, GradleJavaHomeCompatibility>()
        for (home in privateGradleJvmHomes(declaration, bundledHome) { discoverPrivateGradleJvms(project) }) {
            val compatibility =
                try {
                    validateGradleJavaHome(project, version, home).privateGradleCompatibility()
                } catch (_: InvalidPathException) {
                    GradleJavaHomeCompatibility.INVALID_HOME
                }
            observations[home] = compatibility
            if (compatibility == GradleJavaHomeCompatibility.COMPATIBLE) break
        }
        return when (val binding = privateGradleJvmBinding(declaration, bundledHome, observations)) {
            is Refinement.Rejected -> rejectPrivateGradleJvmSettings(binding.failure)
            is Refinement.Refined -> {
                settings.gradleJvm = binding.value.sdkReference
                recordPrivateGradleJvm(PrivateGradleJvmObservation.Selected(binding.value.authority))
                Refinement.Refined(settings)
            }
        }
    }

    fun admission(): Refinement<Unit, PublicFailure> {
        if (project.isDisposed) return Refinement.Rejected(PublicFailure.DISPOSED)
        if (project.basePath != root.value || !TrustedProjects.isProjectTrusted(project))
            return Refinement.Rejected(PublicFailure.UNLINKED_BUILD)
        if (
            com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager.getInstance()
                .hasTaskOfTypeInProgress(
                    com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType.RESOLVE_PROJECT,
                    project,
                )
        )
            return Refinement.Rejected(PublicFailure.NEWER_CHANGE)
        val settings = ExternalSystemApiUtil.getSettings(project, GRADLE)
        if (
            linkState == LinkState.Existing &&
                settings.linkedProjectsSettings.none { it.externalProjectPath == root.value }
        )
            return Refinement.Rejected(PublicFailure.UNLINKED_BUILD)
        if (!saveProjectDocuments(root)) return Refinement.Rejected(PublicFailure.UNSAVED_DOCUMENTS)
        return Refinement.Refined(Unit)
    }

    override fun start(effect: WorkspaceRefreshEffect, complete: (WorkspaceRefreshEffectResult) -> Unit) {
        ApplicationManager.getApplication().invokeLater {
            startOnEdt(effect, complete)
        }
    }

    private fun startOnEdt(effect: WorkspaceRefreshEffect, complete: (WorkspaceRefreshEffectResult) -> Unit) {
        val observedComplete: (WorkspaceRefreshEffectResult) -> Unit =
            if (effect == WorkspaceRefreshEffect.FILE_REFRESH) {
                { outcome ->
                    observeForcedRefresh(outcome)
                    complete(outcome)
                }
            } else complete
        val boundary = WorkspaceRefreshStartBoundary()
        boundary.run(::startFailure, observedComplete, ::observeUnsettledStart) {
            if (observeExisting(effect, observedComplete, boundary)) return@run
            val admitted = admission()
            if (admitted is Refinement.Rejected) {
                observedComplete(admitted.failure.startResult())
                return@run
            }
            when (effect) {
                WorkspaceRefreshEffect.FILE_REFRESH -> refreshFiles(observedComplete, boundary)
                WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD -> reloadModel(observedComplete, boundary)
            }
        }
    }

    private fun observeExisting(
        effect: WorkspaceRefreshEffect,
        complete: (WorkspaceRefreshEffectResult) -> Unit,
        boundary: WorkspaceRefreshStartBoundary,
    ): Boolean {
        if (effect != WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD || linkState != LinkState.Existing) return false
        if (project.isDisposed || project.basePath != root.value || !TrustedProjects.isProjectTrusted(project))
            return false
        val linked =
            ExternalSystemApiUtil.getSettings(project, GRADLE).linkedProjectsSettings.any {
                it.externalProjectPath == root.value
            }
        if (!linked) return false
        return observeExistingWorkspaceImport(project, root, complete, boundary::mayHaveStarted)
    }

    private fun observeUnsettledStart(failure: WorkspaceRefreshEffectResult) {
        // A thrown scheduling call cannot establish that partially started native work terminated.
        Logger.getInstance(IntellijWorkspaceRefreshPort::class.java)
            .info("kast_workspace_refresh_start_unsettled outcome=" + Json.encodeToString(failure))
    }

    override fun readiness(): WorkspaceCapabilityReadiness {
        val readiness = modelInputs.readiness(query.workspaceReadiness(root))
        if (readiness !is WorkspaceCapabilityReadiness.Ready || ManagedHeadlessHost.current() == null) return readiness
        val scanner = com.intellij.openapi.project.UnindexedFilesScannerExecutor.getInstance(project)
        return if (scanner.hasQueuedTasks || scanner.isRunning.value)
            WorkspaceCapabilityReadiness.Pending(
                readiness.identity,
                io.github.amichne.kast.workspace.contract.WorkspaceReadinessReason.INDEXING,
                io.github.amichne.kast.workspace.contract.WorkspaceReadinessNextAction.OBSERVE_AGAIN,
            )
        else readiness
    }

    fun needsModelReload(): Boolean = modelInputs.needsModelReload()

    private fun refreshFiles(
        complete: (WorkspaceRefreshEffectResult) -> Unit,
        boundary: WorkspaceRefreshStartBoundary,
    ) {
        val directory = LocalFileSystem.getInstance().findFileByPath(root.value)
        if (directory == null) {
            complete(WorkspaceRefreshEffectResult.FAILED)
            return
        }
        // Explicit disk refresh cannot depend on the native watcher having reported the change yet.
        VfsUtil.markDirty(true, false, directory)
        val queue = RefreshQueue.getInstance()
        boundary.mayHaveStarted()
        queue.refresh(
            true,
            true,
            { completeFileRefresh(complete) },
            directory,
        )
    }

    /** Automatic read admission waits for an imported-scope refresh without forcing every descendant dirty. */
    override fun startIncremental(complete: (WorkspaceRefreshEffectResult) -> Unit) {
        ApplicationManager.getApplication().invokeLater {
            val boundary = WorkspaceRefreshStartBoundary()
            boundary.run(::startFailure, complete, ::observeUnsettledStart) {
                startIncrementalOnEdt(complete, boundary)
            }
        }
    }

    private fun startIncrementalOnEdt(
        complete: (WorkspaceRefreshEffectResult) -> Unit,
        boundary: WorkspaceRefreshStartBoundary,
    ) {
        if (project.isDisposed) {
            complete(WorkspaceRefreshEffectResult.DISPOSED)
            return
        }
        if (!saveProjectDocuments(root)) {
            complete(WorkspaceRefreshEffectResult.UNSAVED_DOCUMENTS)
            return
        }
        val directory = LocalFileSystem.getInstance().findFileByPath(root.value)
        if (directory == null) {
            complete(WorkspaceRefreshEffectResult.ROOT_UNAVAILABLE)
            return
        }
        val sessions = importedRefreshSessions(project, root, directory)
        sessions.forEach(::loadCoveredChildren)
        val pending = java.util.concurrent.atomic.AtomicInteger(sessions.size)
        val settled = Runnable { if (pending.decrementAndGet() == 0) completeFileRefresh(complete) }
        val queue = RefreshQueue.getInstance()
        boundary.mayHaveStarted()
        for (session in sessions) queue.refresh(true, session.recursive, settled, *session.roots.toTypedArray())
    }

    private fun completeFileRefresh(complete: (WorkspaceRefreshEffectResult) -> Unit) {
        // Refresh callbacks can hold write access. Commit PSI in a separate EDT turn before completion.
        ApplicationManager.getApplication().invokeLater {
            WorkspaceRefreshStartBoundary().run(::startFailure, complete, ::observeUnsettledStart) {
                complete(
                    if (project.isDisposed) WorkspaceRefreshEffectResult.DISPOSED
                    else
                        when (prepareProjectDocuments(project, root)) {
                            ProjectDocumentPreparation.READY -> WorkspaceRefreshEffectResult.SUCCEEDED
                            ProjectDocumentPreparation.UNSAVED_DOCUMENTS ->
                                WorkspaceRefreshEffectResult.UNSAVED_DOCUMENTS
                        }
                )
            }
        }
    }

    private fun observeForcedRefresh(outcome: WorkspaceRefreshEffectResult) {
        Logger.getInstance(IntellijWorkspaceRefreshPort::class.java).info(outcome.refreshObservation())
    }

    private fun reloadModel(complete: (WorkspaceRefreshEffectResult) -> Unit, boundary: WorkspaceRefreshStartBoundary) {
        when (val link = linkState) {
            LinkState.Existing -> importModel(link, complete)
            is LinkState.Initial -> {
                val manager =
                    com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManager.getInstance(
                        project
                    )
                boundary.mayHaveStarted()
                manager.runWhenInitialized {
                    ApplicationManager.getApplication().invokeLater {
                        val initialBoundary = WorkspaceRefreshStartBoundary()
                        initialBoundary.run(::startFailure, complete, ::observeUnsettledStart) {
                            when (val admitted = admission()) {
                                is Refinement.Rejected ->
                                    complete(
                                        when (admitted.failure) {
                                            PublicFailure.UNSAVED_DOCUMENTS ->
                                                WorkspaceRefreshEffectResult.UNSAVED_DOCUMENTS
                                            PublicFailure.DISPOSED -> WorkspaceRefreshEffectResult.DISPOSED
                                            PublicFailure.MODEL_RELOAD_REQUIRED,
                                            PublicFailure.NEWER_CHANGE -> WorkspaceRefreshEffectResult.BUSY
                                            else -> WorkspaceRefreshEffectResult.UNLINKED_BUILD
                                        }
                                    )
                                is Refinement.Refined -> importModel(link, complete)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun importModel(link: LinkState, complete: (WorkspaceRefreshEffectResult) -> Unit) {
        val boundary = WorkspaceRefreshStartBoundary()
        var callback: WorkspaceRefreshImportCallback? = null
        val importTicket =
            java.util.concurrent.atomic.AtomicReference<
                io.github.amichne.kast.runtime.hosted.HostedGradleRevision.ImportTicket?
            >(
                null
            )
        boundary.run(
            ::startFailure,
            { outcome ->
                callback?.abortBeforeStart()
                complete(outcome)
            },
            { outcome -> callback?.failedStartCall(outcome) ?: observeUnsettledStart(outcome) },
        ) {
            val preparedCallback =
                WorkspaceRefreshImportCallback(project, root) { outcome ->
                    if (outcome == WorkspaceRefreshEffectResult.SUCCEEDED)
                        io.github.amichne.kast.runtime.hosted.lifecycle.recordManagedGradleImport(project, root)
                    importTicket.get()?.settled(outcome)
                    complete(outcome)
                }
            callback = preparedCallback
            val spec =
                quietWorkspaceImport(
                    project,
                    preparedCallback.nativeCompletion,
                    managedHeadless = ManagedHeadlessHost.current() != null,
                )
            importTicket.set(modelInputs.beginOwnedImport())
            boundary.mayHaveStarted()
            when (link) {
                LinkState.Existing -> ExternalSystemUtil.refreshProject(root.value, spec)
                is LinkState.Initial -> {
                    linkState = LinkState.Existing
                    ExternalSystemUtil.linkExternalProject(link.settings, spec)
                }
            }
        }
    }

    private fun startFailure(exception: RuntimeException): WorkspaceRefreshEffectResult =
        if (exception is ProcessCanceledException) WorkspaceRefreshEffectResult.CANCELLED
        else WorkspaceRefreshEffectResult.FAILED

    companion object {
        val GRADLE = ProjectSystemId("GRADLE")
    }
}

internal fun WorkspaceRefreshEffectResult.refreshObservation(): String =
    "kast_vfs_refresh policy=FORCED_RECONCILIATION outcome=$name"

/** Gradle arguments of every managed import; a change to them invalidates a saved imported model. */
internal const val MANAGED_GRADLE_IMPORT_ARGUMENTS =
    "-Dorg.gradle.isolated-projects=false -Didea.gradle.download.sources.force=false"

/** One policy for initial linking and subsequent reload; never changes IDE preferences. */
internal fun quietWorkspaceImport(
    project: Project,
    completion: java.util.concurrent.CompletableFuture<Void>,
    managedHeadless: Boolean = false,
): ImportSpecBuilder =
    ImportSpecBuilder(project, IntellijWorkspaceRefreshPort.GRADLE)
        .use(ProgressExecutionMode.IN_BACKGROUND_ASYNC)
        .withImportProjectData(true)
        .withActivateToolWindowOnStart(false)
        .withActivateToolWindowOnFailure(false)
        .dontNavigateToError()
        .withCallback(completion)
        .apply {
            // JetGradlePlugin mutates excluded tasks after settings evaluation during IDE import.
            // Scope compatibility to the managed import; saved Gradle settings stay authoritative elsewhere.
            if (managedHeadless)
                withArguments(MANAGED_GRADLE_IMPORT_ARGUMENTS)
        }

private fun PublicFailure.startResult(): WorkspaceRefreshEffectResult =
    when (this) {
        PublicFailure.UNSAVED_DOCUMENTS -> WorkspaceRefreshEffectResult.UNSAVED_DOCUMENTS
        PublicFailure.UNLINKED_BUILD -> WorkspaceRefreshEffectResult.UNLINKED_BUILD
        PublicFailure.MODEL_RELOAD_REQUIRED,
        PublicFailure.NEWER_CHANGE -> WorkspaceRefreshEffectResult.BUSY
        PublicFailure.DISPOSED -> WorkspaceRefreshEffectResult.DISPOSED
        else -> WorkspaceRefreshEffectResult.FAILED
    }
