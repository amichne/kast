package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.util.concurrency.AppExecutorUtil
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshEffect
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure as PublicFailure
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult
import io.github.amichne.kast.runtime.hosted.ProjectDocumentPreparation
import io.github.amichne.kast.runtime.hosted.lifecycle.ManagedHeadlessHost
import io.github.amichne.kast.runtime.hosted.lifecycle.beforeImport
import io.github.amichne.kast.runtime.hosted.lifecycle.prepareProjectJbr
import io.github.amichne.kast.runtime.hosted.lifecycle.removeModulesLeftByACrash
import io.github.amichne.kast.runtime.hosted.prepareProjectDocuments
import io.github.amichne.kast.runtime.hosted.saveProjectDocuments
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import java.nio.file.InvalidPathException
import java.nio.file.Path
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

    private val refreshPlans = WorkspaceRefreshPlanCache()
    private val libraryRefresh = LibraryRefresh()
    private val restoredIndex = RestoredIndexCoverage(project)
    private val watchFreshness = NativeWatchFreshness()

    /** Granted only for a newly created managed Project, never from semantic request admission. */
    fun prepareInitialLink(): Refinement<Unit, WorkspaceRefreshResult.Rejected> {
        com.intellij.openapi.application.ApplicationManager.getApplication().assertIsDispatchThread()
        if (project.isDisposed) return Refinement.Rejected(WorkspaceRefreshResult.Rejected(PublicFailure.DISPOSED))
        if (!TrustedProjects.isProjectTrusted(project))
            return Refinement.Rejected(WorkspaceRefreshResult.Rejected(PublicFailure.UNLINKED_BUILD))
        if (!saveProjectDocuments(root))
            return Refinement.Rejected(WorkspaceRefreshResult.Rejected(PublicFailure.UNSAVED_DOCUMENTS))
        if (ExternalSystemApiUtil.getSettings(project, GRADLE).linkedProjectsSettings.isNotEmpty())
            return Refinement.Rejected(WorkspaceRefreshResult.Rejected(PublicFailure.UNLINKED_BUILD))
        val headless = ManagedHeadlessHost.current()
        if (headless != null) {
            when (val jbr = headless.prepareProjectJbr(project)) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return Refinement.Rejected(WorkspaceRefreshResult.Rejected(jbr.failure))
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
    ): Refinement<GradleProjectSettings, WorkspaceRefreshResult.Rejected> {
        GradleSettings.getInstance(project).setupGradleSettings()
        val settings = GradleDefaultProjectSettings.createProjectSettings(root.toString())
        val version = GradleInstallationManager.guessGradleVersion(settings)
        if (version == null)
            return rejectPrivateGradleJvmSettings(
                PrivateGradleJvmFailure.GRADLE_DISTRIBUTION_UNAVAILABLE,
                PrivateGradleJvmDeclaration.Unspecified,
            )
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
            is Refinement.Rejected -> rejectPrivateGradleJvmSettings(binding.failure, declaration)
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

    override fun start(effect: WorkspaceRefreshEffect, complete: (WorkspaceRefreshSettlement) -> Unit) {
        when (effect) {
            WorkspaceRefreshEffect.FILE_REFRESH -> {
                val observed: (WorkspaceRefreshEffectResult) -> Unit = { outcome ->
                    observeForcedRefresh(outcome)
                    complete(outcome)
                }
                startLater(observed) { refreshFiles(observed, it) }
            }
            // The read of the build logic must not block the EDT.
            WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD ->
                AppExecutorUtil.getAppExecutorService().execute {
                    WorkspaceRefreshStartBoundary().run(::startFailure, complete, ::observeUnsettledStart) {
                        val owned = OwnedModelImport(project, root, beforeImport(project, root))
                        startLater(complete, existing = { observeExisting(complete, it) }) {
                            reloadModel(owned, complete, it)
                        }
                    }
                }
        }
    }

    private fun startLater(
        complete: (WorkspaceRefreshEffectResult) -> Unit,
        existing: (WorkspaceRefreshStartBoundary) -> Boolean = { false },
        admitted: (WorkspaceRefreshStartBoundary) -> Unit,
    ) =
        ApplicationManager.getApplication().invokeLater {
            val boundary = WorkspaceRefreshStartBoundary()
            boundary.run(::startFailure, complete, ::observeUnsettledStart) {
                if (existing(boundary)) return@run
                when (val admission = admission()) {
                    is Refinement.Rejected -> complete(admission.failure.startResult())
                    is Refinement.Refined -> admitted(boundary)
                }
            }
        }

    private fun observeExisting(
        complete: (WorkspaceRefreshSettlement) -> Unit,
        boundary: WorkspaceRefreshStartBoundary,
    ): Boolean {
        if (linkState != LinkState.Existing) return false
        if (project.isDisposed || project.basePath != root.value || !TrustedProjects.isProjectTrusted(project))
            return false
        val linked =
            ExternalSystemApiUtil.getSettings(project, GRADLE).linkedProjectsSettings.any {
                it.externalProjectPath == root.value
            }
        if (!linked) return false
        return observeExistingWorkspaceImport(project, root, complete, boundary::mayHaveStarted)
    }

    override fun changesSoFar(): ModelInputDemand.Before = modelInputs.changesSoFar()

    override fun readiness(demand: ModelInputDemand): WorkspaceCapabilityReadiness =
        indexingReadiness(project, modelInputs.readiness(query.workspaceReadiness(root), demand))

    private fun refreshFiles(
        complete: (WorkspaceRefreshEffectResult) -> Unit,
        boundary: WorkspaceRefreshStartBoundary,
    ) {
        val directory =
            LocalFileSystem.getInstance().findFileByPath(root.value)
                ?: return complete(WorkspaceRefreshEffectResult.FAILED)
        // Explicit disk refresh cannot depend on the native watcher having reported the change yet.
        VfsUtil.markDirty(true, false, directory)
        val plan = refreshPlans.plan(project, root, directory)
        boundary.mayHaveStarted()
        RefreshQueue.getInstance().refresh(true, true, { completeForcedRefresh(plan, complete) }, directory)
    }

    /** The finish callback holds the write lock, which the refresh of these files must not. */
    private fun completeForcedRefresh(plan: WorkspaceRefreshPlan, complete: (WorkspaceRefreshEffectResult) -> Unit) {
        AppExecutorUtil.getAppExecutorService().execute {
            WorkspaceRefreshStartBoundary().run(::startFailure, complete, ::observeUnsettledStart) {
                plan.refreshOutsideSessions(libraryRefresh)
                completeFileRefresh(complete)
            }
        }
    }

    /** Automatic read admission waits for an imported-scope refresh without forcing every descendant dirty. */
    override fun startIncremental(complete: (WorkspaceRefreshSettlement) -> Unit) {
        watchFreshness.sync { watched ->
            ApplicationManager.getApplication().invokeLater {
                val boundary = WorkspaceRefreshStartBoundary()
                boundary.run(::startFailure, complete, ::observeUnsettledStart) {
                    startIncrementalOnEdt(complete, boundary, watched)
                }
            }
        }
    }

    private fun startIncrementalOnEdt(
        complete: (WorkspaceRefreshEffectResult) -> Unit,
        boundary: WorkspaceRefreshStartBoundary,
        watched: WatchedStart,
    ) {
        if (project.isDisposed) {
            complete(WorkspaceRefreshEffectResult.DISPOSED)
            return
        }
        if (!saveProjectDocuments(root)) {
            complete(WorkspaceRefreshEffectResult.UNSAVED_DOCUMENTS)
            return
        }
        val directory =
            LocalFileSystem.getInstance().findFileByPath(root.value)
                ?: return complete(WorkspaceRefreshEffectResult.ROOT_UNAVAILABLE)
        val plan = refreshPlans.plan(project, root, directory)
        restoredIndex.load(plan.coveredSessions, plan.libraries)
        val rescan = watchFreshness.decide(watched, plan.sessions)
        boundary.mayHaveStarted()
        AppExecutorUtil.getAppExecutorService().execute {
            boundary.run(::startFailure, complete, ::observeUnsettledStart) {
                refreshPlannedRoots(plan.sessions, rescan)
                plan.refreshOutsideSessions(libraryRefresh)
                rescan.scanned { completeFileRefresh(complete) }
            }
        }
    }

    /**
     * Refreshes every planned root before it returns, off the EDT and outside a read action. No session has a finish
     * callback: the platform runs it in a write action even when no file changed, which restarts every read in flight.
     */
    private fun refreshPlannedRoots(sessions: List<RefreshSessionRoots>, rescan: NativeWatchRescan) {
        // A full rescan cannot rely on the watcher: mark every planned root dirty, as the platform does without one.
        if (rescan.full) sessions.forEach { VfsUtil.markDirty(true, false, *it.roots.toTypedArray()) }
        markReportedChanges(rescan.reported, sessions)
        val queue = RefreshQueue.getInstance()
        for (session in sessions) queue.refresh(false, session.recursive, null, *session.roots.toTypedArray())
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

    private fun reloadModel(
        owned: OwnedModelImport,
        complete: (WorkspaceRefreshSettlement) -> Unit,
        boundary: WorkspaceRefreshStartBoundary,
    ) {
        when (val link = linkState) {
            LinkState.Existing -> importModel(link, owned, complete)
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
                                is Refinement.Rejected -> complete(admitted.failure.startResult())
                                is Refinement.Refined -> importModel(link, owned, complete)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun importModel(link: LinkState, owned: OwnedModelImport, complete: (WorkspaceRefreshSettlement) -> Unit) {
        val boundary = WorkspaceRefreshStartBoundary()
        var callback: WorkspaceRefreshImportCallback? = null
        boundary.run(
            ::startFailure,
            { outcome ->
                callback?.abortBeforeStart()
                complete(outcome)
            },
            { outcome -> callback?.failedStartCall(outcome) ?: observeUnsettledStart(outcome) },
        ) {
            val preparedCallback =
                WorkspaceRefreshImportCallback(project, root) { settlement ->
                    owned.settle(settlement, initial = link is LinkState.Initial, complete)
                }
            callback = preparedCallback
            val spec =
                quietWorkspaceImport(
                    project = project,
                    completion = preparedCallback.nativeCompletion,
                    managedHeadless = ManagedHeadlessHost.current() != null,
                    trustStore =
                        if (ManagedHeadlessHost.current() != null) managedGradleTrustStore(Path.of(root.value))
                        else ManagedGradleTrustStore.Absent,
                    reads = owned.observer,
                )
            removeModulesLeftByACrash(project)
            owned.started(modelInputs.beginOwnedImport())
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

    companion object {
        val GRADLE = ProjectSystemId("GRADLE")
    }
}

/** One policy for initial linking and subsequent reload; never changes IDE preferences. */
internal fun quietWorkspaceImport(
    project: Project,
    completion: java.util.concurrent.CompletableFuture<Void>,
    managedHeadless: Boolean = false,
    trustStore: ManagedGradleTrustStore = ManagedGradleTrustStore.Absent,
    reads: BuildReadObserver = BuildReadObserver.Absent,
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
            // The trust store and the observer stay out of the saved import identity: they do not change the model.
            if (managedHeadless)
                withArguments((listOf(managedGradleImportArguments(trustStore)) + reads.arguments).joinToString(" "))
        }
