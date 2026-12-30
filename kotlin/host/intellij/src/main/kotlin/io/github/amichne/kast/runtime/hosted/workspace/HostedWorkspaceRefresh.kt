package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.WorkspacePreparationBudget
import io.github.amichne.kast.protocol.contract.WorkspacePreparationDeadline
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshCommand
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure as PublicFailure
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshResponse
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshRule
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshStage as PublicStage
import io.github.amichne.kast.runtime.hosted.HostedGradleChangeTracker
import io.github.amichne.kast.runtime.hosted.HostedVfsRefreshOutcome
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness
import io.github.amichne.kast.workspace.contract.WorkspaceModelIdentity
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessNextAction
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessReason
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The refresh port owns native effects; read admission may request only its file comparison. */
internal class HostedWorkspaceRefresh(
    project: Project,
    private val root: CanonicalWorkspaceRoot,
    private val query: HostedQueryService,
    scope: CoroutineScope,
) : Disposable {
    private val hostAdmission =
        com.intellij.openapi.application.ApplicationManager.getApplication()
            .getService(io.github.amichne.kast.runtime.hosted.lifecycle.IdeLifecycleApplication::class.java)
            .admission
    private val modelChanges = HostedGradleChangeTracker(project, root)
    private val statusLog = io.github.amichne.kast.runtime.hosted.ChangedObservationGate<RefreshObservation>()
    private val modelInputs = WorkspaceRefreshModelBoundary(modelChanges.revision)
    private val port = IntellijWorkspaceRefreshPort(project, root, query, modelInputs)
    private val service =
        WorkspaceRefreshService(
            port,
            observeDeadline = { observation ->
                Logger.getInstance(HostedWorkspaceRefresh::class.java)
                    .info(
                        "kast_refresh_deadline " +
                            Json.encodeToString(WorkspaceRefreshDeadlineObservation.serializer(), observation)
                    )
            },
        )
    private val triggers =
        WorkspaceRefreshTaskTrigger(project, root, scope) { command ->
            val _ = execute(command)
        }

    fun refreshForRead(complete: (HostedVfsRefreshOutcome) -> Unit): () -> Unit =
        refreshForRead(
            io.github.amichne.kast.kernel.ElapsedTimeAllowance.Bounded(WorkspacePreparationBudget.limit),
            complete,
        )

    fun refreshForRead(
        allowance: io.github.amichne.kast.kernel.ElapsedTimeAllowance,
        complete: (HostedVfsRefreshOutcome) -> Unit,
    ): () -> Unit {
        val admitted = hostAdmission.enter()
        if (admitted is io.github.amichne.kast.runtime.hosted.lifecycle.HostedApplicationAdmission.Admission.Fenced) {
            complete(HostedVfsRefreshOutcome.FAILED)
            return {}
        }
        check(admitted is io.github.amichne.kast.runtime.hosted.lifecycle.HostedApplicationAdmission.Admission.Admitted)
        return admitted.lease.use {
            service.refreshForRead(allowance) { status ->
                complete(
                    when (status) {
                        WorkspaceRefreshStatus.Complete -> HostedVfsRefreshOutcome.READY
                        is WorkspaceRefreshStatus.Failed ->
                            when (status.reason) {
                                WorkspaceRefreshFailure.DISPOSED -> HostedVfsRefreshOutcome.PROJECT_DISPOSED
                                WorkspaceRefreshFailure.ROOT_UNAVAILABLE -> HostedVfsRefreshOutcome.ROOT_UNAVAILABLE
                                WorkspaceRefreshFailure.UNSAVED_DOCUMENTS -> HostedVfsRefreshOutcome.UNSAVED_DOCUMENTS
                                WorkspaceRefreshFailure.DEADLINE_EXCEEDED -> HostedVfsRefreshOutcome.DEADLINE_EXCEEDED
                                else -> HostedVfsRefreshOutcome.FAILED
                            }
                        is WorkspaceRefreshStatus.ImportFailed,
                        is WorkspaceRefreshStatus.Rejected -> HostedVfsRefreshOutcome.FAILED
                        is WorkspaceRefreshStatus.Pending -> error("Only terminal refresh outcomes reach a waiter")
                    }
                )
            }
        }
    }

    suspend fun initialImport(requestId: String, deadline: WorkspacePreparationDeadline): WorkspaceRefreshResult =
        when (val prepared = withContext(Dispatchers.EDT) { port.prepareInitialLink() }) {
            is Refinement.Rejected -> prepared.failure
            is Refinement.Refined ->
                when (val remaining = deadline.remaining(System.nanoTime())) {
                    is Refinement.Rejected -> WorkspaceRefreshResult.Failed(requestId, PublicFailure.DEADLINE_EXCEEDED)
                    is Refinement.Refined ->
                        admittedRequest(
                            WorkspaceRefreshCommand.Request(
                                requestId,
                                io.github.amichne.kast.protocol.contract.WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD,
                                remaining.value.protocolMillis(),
                            )
                        )
                }
        }

    fun execute(command: WorkspaceRefreshCommand): WorkspaceRefreshResponse {
        if (command !is WorkspaceRefreshCommand.Status) {
            return when (val admitted = hostAdmission.enter()) {
                io.github.amichne.kast.runtime.hosted.lifecycle.HostedApplicationAdmission.Admission.Fenced ->
                    WorkspaceRefreshResponse(
                        root.value,
                        query.hostLifetime.value.toString(),
                        WorkspaceRefreshResult.Rejected(PublicFailure.ADMISSION_REJECTED),
                    )
                is io.github.amichne.kast.runtime.hosted.lifecycle.HostedApplicationAdmission.Admission.Admitted ->
                    admitted.lease.use { executeAdmitted(command) }
            }
        }
        return executeAdmitted(command)
    }

    private fun executeAdmitted(command: WorkspaceRefreshCommand): WorkspaceRefreshResponse {
        val result =
            when (command) {
                is WorkspaceRefreshCommand.Configure -> configure(command.rule)
                is WorkspaceRefreshCommand.Request -> admittedRequest(command)
                is WorkspaceRefreshCommand.Status -> withId(command.requestId) { service.status(it) }
            }
        val response = WorkspaceRefreshResponse(root.value, query.hostLifetime.value.toString(), result)
        // Bounded identity, stage and finite outcome only; never task text, source or native diagnostics.
        // A polled status is recorded only when it changes; requests and configuration are always recorded.
        val observation = result.observation()
        if (command !is WorkspaceRefreshCommand.Status || statusLog.admit(observation) != null)
            Logger.getInstance(HostedWorkspaceRefresh::class.java)
                .info("kast_workspace_refresh " + Json.encodeToString(observation))
        return response
    }

    private fun configure(rule: WorkspaceRefreshRule): WorkspaceRefreshResult =
        when (val admission = port.admission()) {
            is Refinement.Rejected -> WorkspaceRefreshResult.Rejected(admission.failure)
            is Refinement.Refined -> triggers.configure(rule)
        }

    private fun admittedRequest(command: WorkspaceRefreshCommand.Request): WorkspaceRefreshResult =
        // Native admission or observation of an existing import occurs when the effect reaches its turn.
        when (
            val allowance = io.github.amichne.kast.kernel.ElapsedTimeAllowance.admitMillis(command.preparationMillis)
        ) {
            is Refinement.Rejected -> WorkspaceRefreshResult.Failed(command.requestId, PublicFailure.DEADLINE_EXCEEDED)
            is Refinement.Refined -> withId(command.requestId) { service.submit(it, command.effect, allowance.value) }
        }

    private fun withId(
        raw: String,
        operation: (WorkspaceRefreshRequestId) -> WorkspaceRefreshStatus,
    ): WorkspaceRefreshResult =
        when (val id = WorkspaceRefreshRequestId.parse(raw)) {
            is Refinement.Rejected -> WorkspaceRefreshResult.Rejected(PublicFailure.INVALID_REQUEST)
            is Refinement.Refined ->
                when (val status = operation(id.value)) {
                    WorkspaceRefreshStatus.Complete -> WorkspaceRefreshResult.Complete(raw)
                    is WorkspaceRefreshStatus.Pending ->
                        WorkspaceRefreshResult.Pending(
                            raw,
                            when (status.stage) {
                                WorkspaceRefreshStage.QUEUED -> PublicStage.QUEUED
                                WorkspaceRefreshStage.EFFECT -> PublicStage.EFFECT
                                WorkspaceRefreshStage.ADMISSION -> PublicStage.ADMISSION
                            },
                        )
                    is WorkspaceRefreshStatus.Failed ->
                        WorkspaceRefreshResult.Failed(
                            raw,
                            when (status.reason) {
                                WorkspaceRefreshFailure.MODEL_RELOAD_REQUIRED -> PublicFailure.MODEL_RELOAD_REQUIRED
                                WorkspaceRefreshFailure.BUSY -> PublicFailure.NEWER_CHANGE
                                WorkspaceRefreshFailure.UNSAVED_DOCUMENTS -> PublicFailure.UNSAVED_DOCUMENTS
                                WorkspaceRefreshFailure.UNLINKED_BUILD -> PublicFailure.UNLINKED_BUILD
                                WorkspaceRefreshFailure.EFFECT_FAILED,
                                WorkspaceRefreshFailure.ROOT_UNAVAILABLE -> PublicFailure.EFFECT_FAILED
                                WorkspaceRefreshFailure.CANCELLED -> PublicFailure.CANCELLED
                                WorkspaceRefreshFailure.DISPOSED -> PublicFailure.DISPOSED
                                WorkspaceRefreshFailure.DEADLINE_EXCEEDED -> PublicFailure.DEADLINE_EXCEEDED
                            },
                            service.deadlineTiming(id.value),
                        )
                    is WorkspaceRefreshStatus.ImportFailed ->
                        WorkspaceRefreshResult.Failed(
                            raw,
                            PublicFailure.EFFECT_FAILED,
                            gradleImport = status.rejection,
                        )
                    is WorkspaceRefreshStatus.Rejected ->
                        WorkspaceRefreshResult.Rejected(
                            when (status.reason) {
                                WorkspaceRefreshRejection.INVALID_REQUEST -> PublicFailure.INVALID_REQUEST
                                WorkspaceRefreshRejection.REQUEST_CONFLICT -> PublicFailure.REQUEST_CONFLICT
                                WorkspaceRefreshRejection.CAPACITY -> PublicFailure.CAPACITY
                                WorkspaceRefreshRejection.UNKNOWN_REQUEST -> PublicFailure.UNKNOWN_REQUEST
                                WorkspaceRefreshRejection.DISPOSED -> PublicFailure.DISPOSED
                            }
                        )
                }
        }

    fun legacyReadiness(): io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadinessDocument =
        modelInputs.legacyReadiness(query.readiness(root))

    fun modelInputCoverage(demand: ModelInputDemand): ModelInputCoverage = modelInputs.coverage(demand)

    fun beginModelInputComparison(): io.github.amichne.kast.runtime.hosted.HostedGradleRevision.InputComparison =
        modelInputs.beginInputComparison()

    fun readiness(selectedRoot: CanonicalWorkspaceRoot, demand: ModelInputDemand): WorkspaceCapabilityReadiness =
        if (selectedRoot == root) port.readiness(demand)
        else
            WorkspaceCapabilityReadiness.Blocked(
                WorkspaceModelIdentity(selectedRoot, query.hostLifetime),
                WorkspaceReadinessReason.PROJECT_IDENTITY_MISMATCH,
                WorkspaceReadinessNextAction.SELECT_PROJECT,
            )

    fun hasWork(): Boolean = service.hasWork()

    fun inspection(): WorkspaceRefreshInspection = service.inspection()

    override fun dispose() {
        triggers.dispose()
        modelChanges.dispose()
        service.dispose()
    }
}

@kotlinx.serialization.Serializable
private enum class RefreshObservation {
    PENDING,
    COMPLETE,
    FAILED,
    REJECTED,
    CONFIGURED,
}

private fun WorkspaceRefreshResult.observation(): RefreshObservation =
    when (this) {
        is WorkspaceRefreshResult.Pending -> RefreshObservation.PENDING
        is WorkspaceRefreshResult.Complete -> RefreshObservation.COMPLETE
        is WorkspaceRefreshResult.Failed -> RefreshObservation.FAILED
        is WorkspaceRefreshResult.Rejected -> RefreshObservation.REJECTED
        is WorkspaceRefreshResult.Configured -> RefreshObservation.CONFIGURED
    }
