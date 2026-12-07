package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshInspectionDocument
import io.github.amichne.kast.runtime.hosted.lifecycle.HostedApplicationAdmission
import io.github.amichne.kast.runtime.hosted.lifecycle.inspectionDocument
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryResult
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryWire
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal enum class HostedEndpointStage {
    BIND,
    RECLAMATION_ADMISSION,
    RECLAMATION_DESCRIPTOR,
    RECLAMATION_RETIREMENT,
    ACCEPT,
    REQUEST,
    READINESS,
    RETIREMENT,
}

@Serializable
internal enum class HostedEndpointOutcome {
    STARTED,
    COMPLETED,
    QUALIFIED,
    REJECTED,
    CANCELLED,
}

internal fun interface HostedEndpointObserver {
    fun observe(stage: HostedEndpointStage, outcome: HostedEndpointOutcome)

    fun transport(observation: HostedTransportObservation) = Unit

    fun smartModeWait(observation: HostedCorrelatedSmartModeWait) = Unit

    fun readIdentity(observation: HostedCorrelatedReadIdentity) = Unit

    fun responded(response: HostedResponse) {
        when (response) {
            is HostedResponse.Rejected -> rejected(HostedEndpointStage.REQUEST, response.failure)
            else ->
                observe(
                    HostedEndpointStage.REQUEST,
                    when (response.outcome) {
                        io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome.EVALUATED,
                        io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome.COMPLETE ->
                            HostedEndpointOutcome.COMPLETED
                        io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome.QUALIFIED ->
                            HostedEndpointOutcome.QUALIFIED
                        io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome.REJECTED ->
                            HostedEndpointOutcome.REJECTED
                    },
                )
        }
    }

    fun rejected(stage: HostedEndpointStage, failure: HostedEndpointFailure) {
        observe(stage, HostedEndpointOutcome.REJECTED)
    }
}

/** Project-owned carrier composing passive reads and an explicitly requested workspace lifecycle. */
@Service(Service.Level.PROJECT)
class HostedEndpointService(private val project: Project, private val scope: CoroutineScope) : Disposable {
    private val hostAdmission =
        com.intellij.openapi.application.ApplicationManager.getApplication()
            .getService(io.github.amichne.kast.runtime.hosted.lifecycle.IdeLifecycleApplication::class.java)
            .admission

    private enum class EndpointRetirement {
        LIVE,
        RETIRED,
    }

    private val endpointRetirement = java.util.concurrent.atomic.AtomicReference(EndpointRetirement.LIVE)

    internal fun lifecycleEndpointRetired(): Boolean = endpointRetirement.get() == EndpointRetirement.RETIRED

    internal val lifecycleAdmission = io.github.amichne.kast.runtime.hosted.lifecycle.HostedProjectAdmission()

    private sealed interface RefreshOwner {
        data object Starting : RefreshOwner

        data class Available(val value: io.github.amichne.kast.runtime.hosted.workspace.HostedWorkspaceRefresh) :
            RefreshOwner

        data class Retired(val value: io.github.amichne.kast.runtime.hosted.workspace.HostedWorkspaceRefresh) :
            RefreshOwner
    }

    private val refreshOwner = java.util.concurrent.atomic.AtomicReference<RefreshOwner>(RefreshOwner.Starting)

    internal fun lifecycleReadiness(
        root: CanonicalWorkspaceRoot
    ): io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness? =
        when (val owner = refreshOwner.get()) {
            RefreshOwner.Starting -> null
            is RefreshOwner.Available -> owner.value.readiness(root)
            is RefreshOwner.Retired -> owner.value.readiness(root)
        }

    internal suspend fun lifecycleVfsRefresh(
        allowance: io.github.amichne.kast.kernel.ElapsedTimeAllowance
    ): HostedVfsRefreshOutcome =
        when (val owner = refreshOwner.get()) {
            is RefreshOwner.Available ->
                awaitHostedVfsRefresh(
                    project,
                    { complete -> owner.value.refreshForRead(allowance, complete) },
                    allowance,
                )
            else -> HostedVfsRefreshOutcome.FAILED
        }

    internal suspend fun lifecycleInitialImport(
        requestId: String,
        deadline: io.github.amichne.kast.protocol.contract.WorkspacePreparationDeadline,
    ): io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult =
        when (val owner = refreshOwner.get()) {
            is RefreshOwner.Available -> owner.value.initialImport(requestId, deadline)
            else ->
                io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult.Rejected(
                    io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure.ADMISSION_REJECTED
                )
        }

    internal fun lifecycleHasWork(): Boolean =
        when (val owner = refreshOwner.get()) {
            RefreshOwner.Starting -> true
            is RefreshOwner.Retired -> false
            is RefreshOwner.Available -> owner.value.hasWork()
        }

    internal fun lifecycleRefreshReady(): Boolean = refreshOwner.get() is RefreshOwner.Available

    /** Only an available refresh owner can compare Gradle inputs; a retired or starting one keeps its pending changes. */
    internal fun lifecycleModelInputComparison(): Refinement<HostedGradleRevision.InputComparison, IdeLifecycleFailure> =
        when (val owner = refreshOwner.get()) {
            RefreshOwner.Starting -> Refinement.Rejected(IdeLifecycleFailure.HOST_UNAVAILABLE)
            is RefreshOwner.Retired -> Refinement.Rejected(IdeLifecycleFailure.DISPOSED)
            is RefreshOwner.Available -> Refinement.Refined(owner.value.beginModelInputComparison())
        }

    /** Read the existing owner without starting an endpoint or another refresh lifecycle. */
    internal fun lifecycleRefreshInspection(): WorkspaceRefreshInspectionDocument =
        when (val owner = refreshOwner.get()) {
            RefreshOwner.Starting -> WorkspaceRefreshInspectionDocument.Unknown
            is RefreshOwner.Available -> owner.value.inspection().inspectionDocument()
            is RefreshOwner.Retired -> owner.value.inspection().inspectionDocument()
        }

    internal fun lifecycleRefresh(
        command: io.github.amichne.kast.protocol.contract.WorkspaceRefreshCommand
    ): io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult =
        when (val owner = refreshOwner.get()) {
            RefreshOwner.Starting ->
                io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult.Rejected(
                    io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure.ADMISSION_REJECTED
                )
            is RefreshOwner.Retired ->
                io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult.Rejected(
                    io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure.DISPOSED
                )
            is RefreshOwner.Available -> owner.value.execute(command).result
        }

    private val query = project.getService(HostedQueryService::class.java)
    private val changes = HostedChangeCoordinator(project, query)
    private val observer = LoggingHostedEndpointObserver
    private val job =
        scope.launch(Dispatchers.IO) {
            observer.observe(HostedEndpointStage.BIND, HostedEndpointOutcome.STARTED)
            val limits =
                when (val configuration = query.readConfiguration) {
                    is Refinement.Refined -> configuration.value
                    is Refinement.Rejected -> {
                        Logger.getInstance(HostedEndpointService::class.java)
                            .info("kast_hosted stage=CONFIGURATION outcome=REJECTED failure=${configuration.failure}")
                        observer.observe(HostedEndpointStage.BIND, HostedEndpointOutcome.REJECTED)
                        return@launch
                    }
                }
            val root =
                try {
                    val basePath = project.basePath
                    if (basePath == null) {
                        observer.observe(HostedEndpointStage.BIND, HostedEndpointOutcome.REJECTED)
                        return@launch
                    }
                    when (val admitted = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of(basePath))) {
                        is Refinement.Refined -> admitted.value
                        is Refinement.Rejected -> {
                            observer.observe(HostedEndpointStage.BIND, HostedEndpointOutcome.REJECTED)
                            return@launch
                        }
                    }
                } catch (_: java.nio.file.InvalidPathException) {
                    observer.observe(HostedEndpointStage.BIND, HostedEndpointOutcome.REJECTED)
                    return@launch
                }
            val owner =
                when (
                    val opened =
                        OwnedHostedEndpoint.open(
                            directory = OwnedHostedEndpoint.directory(Path.of(System.getProperty("user.home")), root),
                            root = root,
                            host = query.hostLifetime,
                            application =
                                if (
                                    io.github.amichne.kast.runtime.hosted.lifecycle.ManagedHeadlessHost.current() ==
                                        null
                                )
                                    null
                                else
                                    ApplicationManager.getApplication()
                                        .getService(
                                            io.github.amichne.kast.runtime.hosted.lifecycle
                                                    .IdeLifecycleApplication::class
                                                .java
                                        )
                                        .advertisement,
                            observer = observer,
                            limits = limits,
                        )
                ) {
                    is Refinement.Refined -> opened.value
                    is Refinement.Rejected -> {
                        observer.rejected(HostedEndpointStage.BIND, opened.failure)
                        return@launch
                    }
                }
            val refresh =
                io.github.amichne.kast.runtime.hosted.workspace.HostedWorkspaceRefresh(project, root, query, scope)
            refreshOwner.set(RefreshOwner.Available(refresh))
            observer.observe(HostedEndpointStage.BIND, HostedEndpointOutcome.COMPLETED)
            try {
                serveHostedListener(owner.server, observer, limits) { request, trace ->
                    when (val admitted = hostAdmission.enter()) {
                        HostedApplicationAdmission.Admission.Fenced ->
                            HostedResponse.Rejected(HostedEndpointFailure.PLATFORM_UNAVAILABLE)
                        is HostedApplicationAdmission.Admission.Admitted ->
                            admitted.lease.use {
                                if (!lifecycleAdmission.enter())
                                    HostedResponse.Rejected(HostedEndpointFailure.PLATFORM_UNAVAILABLE)
                                else
                                    try {
                                        dispatch(
                                            root = root,
                                            request = request,
                                            limits = limits,
                                            refresh = refresh,
                                            trace = trace,
                                        )
                                    } finally {
                                        lifecycleAdmission.leave()
                                    }
                            }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    observer.observe(HostedEndpointStage.RETIREMENT, HostedEndpointOutcome.STARTED)
                    try {
                        try {
                            refreshOwner.set(RefreshOwner.Retired(refresh))
                            refresh.dispose()
                            query.detach()
                        } finally {
                            owner.close()
                            endpointRetirement.set(EndpointRetirement.RETIRED)
                        }
                        observer.observe(HostedEndpointStage.RETIREMENT, HostedEndpointOutcome.COMPLETED)
                    } catch (_: java.io.IOException) {
                        observer.observe(HostedEndpointStage.RETIREMENT, HostedEndpointOutcome.REJECTED)
                    }
                }
            }
        }

    @Suppress("LongMethod") // Keep explicit request dispatch and phase evidence together.
    private suspend fun dispatch(
        root: CanonicalWorkspaceRoot,
        request: HostedRequest,
        limits: io.github.amichne.kast.kernel.ReadLimits,
        refresh: io.github.amichne.kast.runtime.hosted.workspace.HostedWorkspaceRefresh,
        trace: HostedTransportTrace,
    ): HostedResponse {
        if (request.root != root) {
            return HostedResponse.Rejected(HostedEndpointFailure.WRONG_ROOT)
        }
        if (request !is HostedRequest.Describe && request !is HostedRequest.Refresh) {
            val refreshFailure = awaitHostedVfsRefresh(project, refresh::refreshForRead).failure()
            if (refreshFailure != null) return HostedResponse.Rejected(refreshFailure)
            if (refresh.needsModelReload()) {
                observer.rejected(HostedEndpointStage.READINESS, HostedEndpointFailure.MODEL_REFRESH_REQUIRED)
                return HostedResponse.Rejected(HostedEndpointFailure.MODEL_REFRESH_REQUIRED)
            }
        }
        return when (request) {
            is HostedRequest.Refresh -> HostedResponse.Completed(Json.encodeToString(refresh.execute(request.command)))
            is HostedRequest.ApplyChange ->
                observeHostedChange(
                    HostedChangeStage.ADMISSION,
                    deadline =
                        limits[io.github.amichne.kast.kernel.ReadLimitParameter.HOST_CONNECTION_MILLIS]
                            .value
                            .milliseconds,
                ) {
                    changes.apply(request)
                }
            is HostedRequest.RecoverChange -> changes.recover(request)
            is HostedRequest.Describe ->
                HostedResponse.Completed(
                    Json { encodeDefaults = true }
                        .encodeToString(
                            HostedDescriptionDocument(
                                root = root.value,
                                hostPid = ProcessHandle.current().pid(),
                                host = query.hostLifetime.value.toString(),
                                querySchema = HostedReadCapabilities.querySchema,
                                operations = HostedEndpointCapabilities.operations,
                                readiness = observeEndpointReadiness(observer) { refresh.legacyReadiness() },
                            )
                        )
                )
            is HostedRequest.Classes ->
                when (val result = query.lookup(query.endpoint, request.lookup)) {
                    is io.github.amichne.kast.workspace.intellij.read.hosted.HostedIndexResult.Rejected ->
                        HostedResponse.ReadRejected(result.failure, result.stage)
                    is io.github.amichne.kast.workspace.intellij.read.hosted.HostedIndexResult.Published ->
                        HostedResponse.Completed(HostedQueryWire.encode(result, limits))
                }
            is HostedRequest.Supertype ->
                when (val result = query.query(query.endpoint, request.selection)) {
                    is HostedQueryResult.Rejected -> HostedResponse.ReadRejected(result.failure, result.stage)
                    is HostedQueryResult.Published -> HostedResponse.Completed(HostedQueryWire.encode(result))
                }
            is HostedRequest.PlanChange ->
                observeHostedChange(HostedChangeStage.PLANNING) { planHostedChange(project, query, request) }
            is HostedRequest.Read -> query.dispatchRead(project, request, trace, limits)
        }
    }

    override fun dispose() {
        query.dispose()
        job.cancel()
    }
}

class HostedEndpointStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        project.getService(HostedEndpointService::class.java)
    }
}

@Serializable
private data class HostedDescriptionDocument(
    val root: String,
    val hostPid: Long,
    val host: String,
    val querySchema: String,
    val operations: List<String>,
    val readiness: io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadinessDocument,
    val compatibility: io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument =
        HostedCompatibilityMetadata.document,
    val type: String = "KAST_IDE_HOST",
    val protocol: Int = HostedEndpointCapabilities.protocol,
    val indexAuthority: String = "existing_ide_kotlin_stub_index",
)

/** Readiness telemetry reports only the finite outcome of passive admission observation. */
internal fun observeEndpointReadiness(
    observer: HostedEndpointObserver,
    observe: () -> io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadinessDocument,
): io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadinessDocument {
    observer.observe(HostedEndpointStage.READINESS, HostedEndpointOutcome.STARTED)
    return observe().also { result ->
        observer.observe(
            HostedEndpointStage.READINESS,
            when (result) {
                io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadinessDocument.AdmissionReady ->
                    HostedEndpointOutcome.COMPLETED
                is io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadinessDocument.Unavailable ->
                    HostedEndpointOutcome.REJECTED
            },
        )
    }
}
