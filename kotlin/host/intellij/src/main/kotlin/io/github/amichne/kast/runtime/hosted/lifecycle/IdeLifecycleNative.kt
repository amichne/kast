package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.TrustedPaths
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.wm.WindowManager
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeLifecycleStage
import io.github.amichne.kast.protocol.contract.IdeProjectDescription
import io.github.amichne.kast.protocol.contract.IdeProjectOwnership
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.ImpactSemanticBasisDocument
import io.github.amichne.kast.protocol.contract.WorkspacePreparationDeadline
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshCommand
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshEffect
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult
import io.github.amichne.kast.runtime.hosted.HostedEndpointService
import io.github.amichne.kast.runtime.hosted.saveProjectDocuments
import io.github.amichne.kast.runtime.hosted.workspace.observeWorkspaceRefresh
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadResult
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Native IDEA effects preserve trust and normal project closure. */
@Suppress("LargeClass") // One owner retains the native project and lifecycle effect order.
internal class IdeLifecycleNative(
    private val state: IdeLifecycleState,
    private val observePreparation: (NativePreparationObservation) -> Unit = {},
) {
    private val projects = java.util.concurrent.ConcurrentHashMap<UUID, Project>()

    fun hasActivePreparation(): Boolean {
        val processing = ExternalSystemProcessingManager.getInstance()
        return ProjectManager.getInstance().openProjects.any { project ->
            processing.hasTaskOfTypeInProgress(ExternalSystemTaskType.RESOLVE_PROJECT, project) ||
                project.getServiceIfCreated(HostedEndpointService::class.java)?.lifecycleHasWork() == true
        }
    }

    fun settlement(): HostNativeSettlement = inspectHostNativeSettlement(::hasActivePreparation)

    /** Registration selects an observation only; the associated project adapter supplies all readiness evidence. */
    fun inspectProjects(): List<IdeProjectDescription> =
        state.inspectionSelections().map { selection ->
            val project = projects[selection.project] ?: return@map selection.description
            inspectLifecycleProject(project, selection)
        }

    private fun observeOwned(
        project: Project,
        root: CanonicalWorkspaceRoot,
        ownership: IdeProjectOwnership,
    ): ObservedLifecycleProject {
        val id = project.getService(HostedQueryService::class.java).hostLifetime.value
        projects[id] = project
        return state.observeOwned(id, root, ownership)
    }

    fun retire(project: Project) {
        projects.entries
            .filter { it.value === project }
            .forEach {
                state.retire(it.key)
                projects.remove(it.key, project)
            }
    }

    /** Only already registered peers are eligible; the helper has no lifecycle mutation capability. */
    suspend fun <Value> withRegisteredPeer(
        expected: ImpactSemanticBasisDocument.Live,
        action: suspend (Project, CanonicalWorkspaceRoot) -> HostedSemanticReadResult<Value>,
    ): HostedSemanticReadResult<Value> = readRegisteredPeer(projects, expected, ::canonicalLifecycleRoot, action)

    suspend fun execute(command: IdeLifecycleCommand, admittedAtNanos: Long = System.nanoTime()): IdeLifecycleResult =
        when (command) {
            is IdeLifecycleCommand.Open ->
                prepareNativeWorkspace(
                    command.requestId,
                    command.preparationMillis,
                    admittedAtNanos,
                    observePreparation,
                ) {
                    open(command, it)
                }
            is IdeLifecycleCommand.Present ->
                if (com.intellij.openapi.application.ApplicationManager.getApplication().isHeadlessEnvironment)
                    blocked(IdeLifecycleFailure.UNSUPPORTED_HOST_MODE)
                else
                    withTarget(command.target) { project ->
                        withContext(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) {
                            val frame = WindowManager.getInstance().getFrame(project)
                            if (frame == null) blocked(IdeLifecycleFailure.PLATFORM_UNAVAILABLE)
                            else {
                                frame.isVisible = true
                                frame.toFront()
                                IdeLifecycleResult.Presented(command.target)
                            }
                        }
                    }
            is IdeLifecycleCommand.Sync ->
                prepareNativeWorkspace(
                    command.requestId,
                    io.github.amichne.kast.protocol.contract.WorkspacePreparationBudget.limit.value,
                    admittedAtNanos,
                    observePreparation,
                ) { operation ->
                    withTarget(command.target) { sync(it, command.target, operation, command.effect) }
                }
            is IdeLifecycleCommand.ConfigureSync ->
                withTarget(command.target) { project ->
                    withContext(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) {
                        configureLifecycleRefresh(project, command.target, command.rule)
                    }
                }
            is IdeLifecycleCommand.Close -> withTarget(command.target) { close(it, command.target) }
            else -> blocked(IdeLifecycleFailure.INVALID_REQUEST)
        }

    private suspend fun open(
        command: IdeLifecycleCommand.Open,
        operation: NativeWorkspacePreparation,
    ): IdeLifecycleResult {
        val root =
            when (val admitted = canonicalLifecycleRoot(command.root)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return blocked(admitted.failure)
            }
        if (
            ManagedHeadlessHost.current() != null &&
                TrustedPaths.getInstance().state.trustedPaths != mapOf(root.value to true)
        )
            return blocked(IdeLifecycleFailure.TRUST_REQUIRED)
        val existing = existingProjects(root)
        if (existing.size > 1) return blocked(IdeLifecycleFailure.PROJECT_BUSY)
        if (existing.size == 1) return openExisting(existing.single(), root, operation)
        return openNew(root, operation)
    }

    private suspend fun openExisting(
        project: Project,
        root: CanonicalWorkspaceRoot,
        operation: NativeWorkspacePreparation,
    ): IdeLifecycleResult {
        val observed = observeOwned(project, root, IdeProjectOwnership.BORROWED)
        val target = observed.target
        val endpoint = project.getService(HostedEndpointService::class.java)
        openingVfsFailure(project, endpoint, operation)?.let {
            return blocked(it)
        }
        val link = withContext(Dispatchers.EDT) { gradleLinkObservation(project, root) }
        return when (existingProjectPreparation(observed.ownership, link)) {
            ExistingProjectPreparation.AWAIT_READY -> awaitReady(project, target, operation)
            ExistingProjectPreparation.INITIAL_LINK -> {
                state.progress(LifecycleRequest(operation.requestId), operation.enter(IdeLifecycleStage.IMPORTING))
                val imported =
                    awaitInitialWorkspaceImport(project, endpoint, root, operation, emptyList()) { initial, resume ->
                        awaitRefresh(endpoint, target, operation, initial, resume)
                    }
                openedAfterImport(imported) { awaitReady(project, target, operation, reloadAllowed = it) }
            }
        }
    }

    private fun existingProjects(root: CanonicalWorkspaceRoot): List<Project> =
        ProjectManager.getInstance().openProjects.filter {
            !it.isDisposed && it.basePath?.let(::canonicalLifecycleRoot) == Refinement.Refined(root)
        }

    // The SDK's OpenProjectTask { ... } inlines Java 25 bytecode. Keep its defaults via the non-inline factory.
    fun projectOpenOptions(task: NativeProjectTask): OpenProjectTask =
        OpenProjectTask.build()
            .copy(
                forceOpenInNewFrame = !task.headless,
                forceReuseFrame = false,
                projectToClose = null,
                showWelcomeScreen = false,
                // Leave runConfigurators at its SDK default. The cache-empty override is independent of this option.
                runConversionBeforeOpen = false,
                isNewProject = task.newProject,
                beforeOpenTasks = listOf(task.beforeOpen),
                useDefaultProjectAsTemplate = false,
            )

    private suspend fun openNative(
        root: CanonicalWorkspaceRoot,
        importScopes: MutableList<InitialImportScope>,
    ): Refinement<Project, IdeLifecycleFailure> {
        val task =
            when (val admitted = nativeLifecycleProjectTask(root, importScopes)) {
                is Refinement.Refined -> projectOpenOptions(admitted.value)
                is Refinement.Rejected -> return admitted
            }
        val project = ProjectManagerEx.getInstanceEx().openProjectAsync(Path.of(root.value), task)
        return if (project == null) Refinement.Rejected(IdeLifecycleFailure.OPEN_FAILED) else managedProjectJbr(project)
    }

    private suspend fun openNew(
        root: CanonicalWorkspaceRoot,
        operation: NativeWorkspacePreparation,
    ): IdeLifecycleResult {
        if (!TrustedProjects.isProjectTrusted(Path.of(root.value))) return blocked(IdeLifecycleFailure.TRUST_REQUIRED)
        if (!withContext(Dispatchers.EDT) { saveProjectDocuments(root) })
            return blocked(IdeLifecycleFailure.UNSAVED_DOCUMENTS)
        val importScopes = mutableListOf<InitialImportScope>()
        try {
            if (operation.remaining() is Refinement.Rejected) return blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED)
            relocateSeededGradleModelBeforeOpen(root)
            val project =
                when (val opened = openNative(root, importScopes)) {
                    is Refinement.Refined -> opened.value
                    is Refinement.Rejected -> return blocked(opened.failure)
                }
            val target = observeOwned(project, root, IdeProjectOwnership.MANAGED).target
            val endpoint = project.getService(HostedEndpointService::class.java)
            openingVfsFailure(project, endpoint, operation, project::isInitialized)?.let {
                return blocked(it)
            }
            state.progress(LifecycleRequest(operation.requestId), operation.enter(IdeLifecycleStage.IMPORTING))
            when (awaitImportedModelRestore(project, operation, importScopes)) {
                ImportedModelRestore.RESTORED -> Unit
                ImportedModelRestore.DISPOSED -> return blocked(IdeLifecycleFailure.DISPOSED)
                ImportedModelRestore.DEADLINE_EXCEEDED -> return blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED)
            }
            val reuse = admitManagedImportReuse(project, root, endpoint)
            if (reuse == ManagedImportReuse.CURRENT) {
                closeInitialImportScopes(importScopes)
                val recheckInputs = managedInputRecheck(project, root, endpoint, operation)
                return awaitReady(project, target, operation, recheckInputs)
            }
            val imported =
                awaitInitialWorkspaceImport(project, endpoint, root, operation, importScopes) { initial, resume ->
                    awaitRefresh(endpoint, target, operation, initial, resume)
                }
            val refreshLibraries: suspend () -> GradleLibraryRefresh = {
                if (reuse == ManagedImportReuse.NO_IMPORTED_MODEL) GradleLibraryRefresh.UNCHANGED
                else refreshManagedGradleLibraries(project, root)
            }
            closeInitialImportScopes(importScopes)
            return openedAfterImport(imported, refreshLibraries) {
                awaitReady(project, target, operation, reloadAllowed = it)
            }
        } finally {
            closeInitialImportScopes(importScopes)
        }
    }

    private suspend fun awaitReady(
        project: Project,
        target: IdeProjectTarget,
        operation: NativeWorkspacePreparation,
        recheckInputs: ManagedInputRecheck? = null,
        reloadAllowed: Boolean = true,
    ): IdeLifecycleResult {
        if (!TrustedProjects.isProjectTrusted(project)) return blocked(IdeLifecycleFailure.TRUST_REQUIRED)
        val root =
            when (val admitted = canonicalLifecycleRoot(target.root)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return blocked(admitted.failure)
            }
        state.progress(LifecycleRequest(operation.requestId), operation.enter(IdeLifecycleStage.IMPORTING))
        return IdeLifecycleReadiness(
                isDisposed = { project.isDisposed },
                target,
                observe = {
                    project.getService(HostedEndpointService::class.java).lifecycleReadiness(root)
                        ?: project.getService(HostedQueryService::class.java).workspaceReadiness(root)
                },
                reloadModel = {
                    // This open already ran its one Kast-owned import; another obligation ends preparation.
                    if (!reloadAllowed) blocked(IdeLifecycleFailure.MODEL_RELOAD_REQUIRED)
                    else
                        sync(
                                project,
                                target,
                                operation,
                                WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD,
                                UUID.randomUUID().toString(),
                            )
                            .also { if (it is IdeLifecycleResult.Synced) refreshManagedGradleLibraries(project, root) }
                },
                operation = operation,
                recheckInputs = recheckInputs,
            )
            .await()
    }

    private suspend fun sync(
        project: Project,
        target: IdeProjectTarget,
        operation: NativeWorkspacePreparation,
        effect: WorkspaceRefreshEffect,
        refreshRequestId: String = operation.requestId,
    ): IdeLifecycleResult {
        if (!TrustedProjects.isProjectTrusted(project)) return blocked(IdeLifecycleFailure.TRUST_REQUIRED)
        val requestId = refreshRequestId
        operation.enter(IdeLifecycleStage.IMPORTING)
        val endpoint = project.getService(HostedEndpointService::class.java)
        return awaitRefresh(
            endpoint,
            target,
            operation,
            observeWorkspaceRefresh {
                when (val remaining = operation.remaining()) {
                    is Refinement.Rejected ->
                        WorkspaceRefreshResult.Failed(requestId, WorkspaceRefreshFailure.DEADLINE_EXCEEDED)
                    is Refinement.Refined ->
                        endpoint.lifecycleRefresh(
                            WorkspaceRefreshCommand.Request(requestId, effect, remaining.value.protocolMillis())
                        )
                }
            },
        )
    }

    private suspend fun awaitRefresh(
        endpoint: HostedEndpointService,
        target: IdeProjectTarget,
        operation: NativeWorkspacePreparation,
        initial: WorkspaceRefreshResult,
        resumeScanning: () -> Unit = {},
    ): IdeLifecycleResult =
        awaitLifecycleRefresh(
            target,
            operation,
            initial,
            status = { endpoint.lifecycleRefresh(WorkspaceRefreshCommand.Status(it)) },
            progress = { state.progress(LifecycleRequest(operation.requestId), it) },
            effectSettled = resumeScanning,
        )

    private suspend fun close(project: Project, target: IdeProjectTarget): IdeLifecycleResult {
        val root =
            when (val admitted = canonicalLifecycleRoot(target.root)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return blocked(IdeLifecycleFailure.STALE_PROJECT)
            }
        val endpoint = project.getService(HostedEndpointService::class.java)
        if (endpoint.lifecycleHasWork()) return blocked(IdeLifecycleFailure.PROJECT_BUSY)
        if (!endpoint.lifecycleAdmission.beginClose()) return blocked(IdeLifecycleFailure.PROJECT_BUSY)
        try {
            val result =
                withContext(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) {
                    when {
                        endpoint.lifecycleHasWork() -> blocked(IdeLifecycleFailure.PROJECT_BUSY)
                        project.isDisposed -> blocked(IdeLifecycleFailure.DISPOSED)
                        com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType.entries.any {
                            com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager
                                .getInstance()
                                .hasTaskOfTypeInProgress(it, project)
                        } -> blocked(IdeLifecycleFailure.PROJECT_BUSY)
                        !saveProjectDocuments(root) -> blocked(IdeLifecycleFailure.UNSAVED_DOCUMENTS)
                        !ProjectManager.getInstance().closeAndDispose(project) ->
                            blocked(IdeLifecycleFailure.CLOSE_VETOED)
                        else -> IdeLifecycleResult.Closed(target)
                    }
                }
            if (result !is IdeLifecycleResult.Closed) return result
            val closeLimit =
                when (val admitted = io.github.amichne.kast.kernel.ElapsedTimeLimitMillis.parse(120_000)) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> error("Invalid close retirement bound")
                }
            val closeDeadline = WorkspacePreparationDeadline.start(closeLimit, System.nanoTime())
            if (!awaitLifecycleCondition(closeDeadline) { project.isDisposed && endpoint.lifecycleEndpointRetired() })
                return blocked(IdeLifecycleFailure.CLOSE_RETIREMENT_PENDING)
            return result
        } finally {
            if (!project.isDisposed) endpoint.lifecycleAdmission.restore()
        }
    }

    private suspend fun withTarget(
        target: IdeProjectTarget,
        action: suspend (Project) -> IdeLifecycleResult,
    ): IdeLifecycleResult {
        val id =
            try {
                UUID.fromString(target.project)
            } catch (_: IllegalArgumentException) {
                return blocked(IdeLifecycleFailure.INVALID_REQUEST)
            }
        val project = projects[id] ?: return blocked(IdeLifecycleFailure.STALE_PROJECT)
        val root =
            when (
                val admitted =
                    canonicalLifecycleRoot(project.basePath ?: return blocked(IdeLifecycleFailure.STALE_PROJECT))
            ) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return blocked(IdeLifecycleFailure.STALE_PROJECT)
            }
        if (project.isDisposed || root.value != target.root) return blocked(IdeLifecycleFailure.STALE_PROJECT)
        return action(project)
    }

    private fun blocked(reason: IdeLifecycleFailure) = IdeLifecycleResult.Blocked(reason)
}
