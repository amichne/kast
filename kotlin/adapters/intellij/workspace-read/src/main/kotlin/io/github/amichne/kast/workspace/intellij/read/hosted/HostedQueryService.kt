package io.github.amichne.kast.workspace.intellij.read.hosted

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import io.github.amichne.kast.kernel.ReadLimitFailure
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.*
import io.github.amichne.kast.workspace.intellij.read.AdmittedIdeProjectSession
import io.github.amichne.kast.workspace.intellij.read.ExistingProjectAdmission
import io.github.amichne.kast.workspace.intellij.read.ProjectReadEpochDiagnostics
import io.github.amichne.kast.workspace.intellij.read.readHostedConfiguration
import java.util.UUID
import kotlinx.coroutines.CoroutineScope

/** Explicit in-process endpoint. Construction never discovers, opens, repairs, or imports a project. */
@Service(Service.Level.PROJECT)
class HostedQueryService(
    private val project: Project,
    serviceScope: CoroutineScope,
) : Disposable {
    private val executor = HostedQueryExecutor(serviceScope, diagnostics = ::hostedReadDiagnostics)
    private val owner = Disposer.newDisposable("Kast hosted query epoch")
    val hostLifetime = IdeReadHostLifetime.fromBoundary(UUID.randomUUID())
    private val epochSignalDiagnostics =
        ProjectReadEpochDiagnostics(hostLifetime) {
            Logger.getInstance(HostedQueryService::class.java).info(it)
        }
    val readConfiguration: Refinement<ReadLimits, ReadLimitFailure> = readHostedConfiguration()
    private val configuredSession = configuredHostedSession(readConfiguration, owner, epochSignalDiagnostics)
    private val liveAuthorities = HostedLiveReadAuthoritySession(hostLifetime)
    private val epochDiagnostics = HostedEpochVfsDiagnostics(project, owner, hostLifetime)
    private val freshnessOwner = HostedReadFreshnessOwner(project, owner, liveAuthorities)
    private val namedSourceScope = HostedNamedGradleSourceScope()
    private val sourceFiles = HostedSourceFileAdmissions(project)
    // A policy is retained admission authority, not just equal metadata. Reuse its
    // original proof for every request in this endpoint lifetime.
    private val packagedCompatibility by lazy(::packagedHostedCompatibility)
    private val workspaceObservations =
        HostedWorkspaceObservationOwner(
            project,
            owner,
            hostLifetime,
            session = { configuredSession.readinessSession() },
            compatibility = { packagedCompatibility },
            settlement = executor::settlement,
        )
    val endpoint: HostedQueryEndpoint
        get() = executor.endpoint

    /** Fresh passive project admission checks; this does not enter the semantic executor or its budget. */
    fun readiness(root: CanonicalWorkspaceRoot): HostedReadinessDocument = workspaceObservations.readiness(root)

    /** Detached current preparation and settlement facts; history is informational only. */
    fun workspaceReadiness(root: CanonicalWorkspaceRoot): WorkspaceCapabilityReadiness =
        workspaceObservations.workspaceReadiness(root)

    /** One permit owns the complete plan. Each adapter owns its individual short read. */
    suspend fun <Value> read(
        endpoint: HostedQueryEndpoint,
        root: CanonicalWorkspaceRoot,
        outcome: (Value) -> HostedEvaluationOutcome = { HostedEvaluationOutcome.EVALUATED },
        executionBudget: HostedExecutionBudgetRequest = HostedExecutionBudgetRequest(),
        publication: HostedReadPublicationAdmission = HostedReadPublicationAdmission.Containment,
        completion: HostedReadCompletionPolicy = HostedReadCompletionPolicy.HOST_CONTAINMENT,
        replay: HostedReadReplayPolicy = HostedReadReplayPolicy.SINGLE_EVALUATION,
        observeReadIdentity: (HostedReadTraceIdentity) -> Unit = {},
        deadline: HostedReadDeadline? = null,
        evaluate: suspend (HostedSemanticReadContext) -> Value,
    ): HostedSemanticReadResult<Value> {
        if (
            ApplicationManager.getApplication().isReadAccessAllowed ||
                ApplicationManager.getApplication().isDispatchThread
        )
            return rejectUnadmittedHostedRead(HostedQueryFailure.WRONG_THREAD, observeReadIdentity)
        val configured =
            when (val state = configuredSession) {
                is ConfiguredHostedSession.Ready -> state
                is ConfiguredHostedSession.Rejected ->
                    return rejectUnadmittedHostedRead(state.failure, observeReadIdentity)
            }
        val session = configured.session
        return executor
            .execute(
                endpoint = endpoint,
                limits = configured.limits,
                executionBudget = executionBudget,
                publication = publication,
                completion = completion,
                observeReadIdentity = observeReadIdentity,
                deadline =
                    deadline
                        ?: HostedReadDeadline(
                            limits = configured.limits,
                            clock = System::nanoTime,
                            request = executionBudget,
                            publication = publication,
                        ),
                outcome = { result: HostedSemanticRead<Value> ->
                    when (result) {
                        is HostedSemanticRead.Rejected -> HostedDiagnosticOutcome.Rejected(result.failure)
                        is HostedSemanticRead.Resolved -> HostedDiagnosticOutcome.Evaluated(outcome(result.evidence))
                    }
                },
            ) { progress ->
                progress.diagnostics?.bindHost(hostLifetime)
                retryMovedHostedRead(replay, progress.observation, onRetry = progress::restartAfterMovedRead) {
                    val compatibility =
                        when (val admitted = packagedCompatibility) {
                            is Refinement.Refined -> admitted.value
                            is Refinement.Rejected ->
                                return@retryMovedHostedRead HostedSemanticRead.Rejected(admitted.failure)
                        }
                    progress.advance(HostedQueryStage.PROJECT_ADMISSION)
                    val admitted =
                        when (
                            val admission =
                                session.admit(
                                    project = project,
                                    expectedRoot = root,
                                    compatibilityCandidate = compatibility.candidate,
                                    compatibilityPolicy = compatibility.policy,
                                )
                        ) {
                            is ExistingProjectAdmission.Admitted -> admission.project
                            is ExistingProjectAdmission.Rejected ->
                                return@retryMovedHostedRead HostedSemanticRead.Rejected(
                                    HostedQueryFailure.ProjectAdmission(admission.failure)
                                )
                        }
                    epochDiagnostics.bind(admitted, progress.limits)
                    progress.advance(HostedQueryStage.EPOCH_OBSERVATION)
                    val admittedEpoch =
                        when (
                            val observed =
                                awaitHostedEpochAdmission(
                                    admitted::observeReadEpoch,
                                    admitted::admitVfsPassiveRead,
                                    progress.observation,
                                )
                        ) {
                            is Refinement.Refined -> observed.value
                            is Refinement.Rejected ->
                                return@retryMovedHostedRead HostedSemanticRead.Rejected(observed.failure)
                        }
                    val authority =
                        when (val current = freshnessOwner.admit(admitted, admittedEpoch.epoch, progress.observation)) {
                            is Refinement.Refined -> current.value
                            is Refinement.Rejected ->
                                return@retryMovedHostedRead HostedSemanticRead.Rejected(current.failure)
                        }
                    progress.diagnostics?.bind(authority.reference)
                    val freshnessCheck =
                        freshnessOwner.capture(
                            admitted = admitted,
                            epoch = admittedEpoch.epoch,
                            authority = authority,
                            observation = progress.observation,
                        )
                    progress.advance(HostedQueryStage.MODEL_CAPTURE)
                    val sourceScope =
                        when (
                            val captured =
                                namedSourceScope.capture(
                                    admitted = admitted,
                                    epoch = admittedEpoch.epoch,
                                    progress = progress,
                                    freshness = freshnessCheck,
                                )
                        ) {
                            is Refinement.Refined -> captured.value
                            is Refinement.Rejected ->
                                return@retryMovedHostedRead HostedSemanticRead.Rejected(captured.failure)
                        }
                    runHostedReadTransaction(progress, freshnessCheck.current) { timeAllowance ->
                        val context =
                            HostedSemanticReadContext(
                                authority = authority,
                                model = sourceScope.model,
                                sourceFiles = sourceFiles.under(authority, sourceScope, progress.observation),
                                vacantRoots = sourceScope.vacantRoots,
                                observation = progress.observation,
                                limits = progress.limits,
                                timeAllowance = timeAllowance,
                                freshness = freshnessCheck,
                                publicationEffects = progress.publicationEffects,
                                readTrace = progress.readTrace,
                            )
                        try {
                            evaluate(context)
                        } finally {
                            context.end()
                        }
                    }
                }
            }
            .semanticReadResult()
    }

    /** Original owner only: completion proves all owned requests ended and listeners disconnected. */
    suspend fun detach(): HostedQueryRetirement {
        liveAuthorities.retire()
        executor.retire()
        executor.drain()
        Disposer.dispose(owner)
        return HostedQueryRetirement.RETIRED
    }

    override fun dispose() {
        liveAuthorities.retire()
        executor.retire()
        Disposer.dispose(owner)
    }
}

private fun rejectUnadmittedHostedRead(
    failure: HostedQueryFailure,
    observeReadIdentity: (HostedReadTraceIdentity) -> Unit,
): HostedSemanticReadResult.Rejected {
    val diagnostics = hostedReadDiagnostics()
    observeReadIdentity(diagnostics.identity)
    diagnostics.finish(HostedDiagnosticOutcome.Rejected(failure))
    return HostedSemanticReadResult.Rejected(failure, HostedQueryStage.REQUEST_ADMISSION)
}

enum class HostedQueryRetirement {
    RETIRED
}

private fun configuredHostedSession(
    configuration: Refinement<ReadLimits, ReadLimitFailure>,
    owner: Disposable,
    diagnostics: ProjectReadEpochDiagnostics,
): ConfiguredHostedSession =
    when (val settings = configuration) {
        is Refinement.Refined ->
            ConfiguredHostedSession.Ready(
                settings.value,
                AdmittedIdeProjectSession(owner, settings.value, diagnostics::record),
            )
        is Refinement.Rejected -> ConfiguredHostedSession.Rejected(HostedQueryFailure.Configuration(settings.failure))
    }

private fun ConfiguredHostedSession.readinessSession():
    Refinement<AdmittedIdeProjectSession, HostedQueryFailure.Configuration> =
    when (this) {
        is ConfiguredHostedSession.Ready -> Refinement.Refined(session)
        is ConfiguredHostedSession.Rejected -> Refinement.Rejected(failure)
    }

private sealed interface ConfiguredHostedSession {
    data class Ready(val limits: ReadLimits, val session: AdmittedIdeProjectSession) : ConfiguredHostedSession

    data class Rejected(val failure: HostedQueryFailure.Configuration) : ConfiguredHostedSession
}
