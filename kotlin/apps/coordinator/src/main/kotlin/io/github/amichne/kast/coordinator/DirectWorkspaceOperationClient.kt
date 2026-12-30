package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostedMutationOperation
import io.github.amichne.kast.coordinator.ide.HostedPlanIdentity
import io.github.amichne.kast.coordinator.ide.ObservedHost
import io.github.amichne.kast.coordinator.ide.WorkspaceLifecycleClient
import io.github.amichne.kast.coordinator.query.PublicToolCanonical
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemand
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemandFailure
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemandResult
import io.github.amichne.kast.coordinator.runtime.WorkspacePreparationOutcome
import io.github.amichne.kast.coordinator.runtime.WorkspacePreparations
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.InstalledSavedConfigurationIngress
import io.github.amichne.kast.distribution.managed.InstalledWorkspaceConfigurationIngress
import io.github.amichne.kast.distribution.managed.SavedConfigurationIngress
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRequest
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.WorkspaceLifecycleRequest
import io.github.amichne.kast.protocol.wire.presentation.OperationPreparation
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import io.github.amichne.kast.protocol.wire.presentation.canonicalCliRequestPreparers
import java.nio.file.Path
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** The caller owns preparation jobs and closes them when its request or session ends. */
class PreparedDirectWorkspace
internal constructor(
    val client: DaemonOperationClient,
    val host: ObservedHost,
    val preparationId: String,
    private val readiness: suspend () -> Refinement<Unit, WorkspaceDemandFailure>,
) {
    /** Confirms that the current Host still serves this exact retained project target, without a semantic call. */
    fun confirmReady(): Refinement<Unit, DaemonOperationFailure> =
        when (val current = runBlocking { readiness() }) {
            is Refinement.Rejected -> Refinement.Rejected(current.failure.daemonFailure())
            is Refinement.Refined -> current
        }
}

class DirectWorkspaceOperationClient
internal constructor(
    private val delegate: DaemonOperationClient,
    private val preparations: WorkspacePreparations?,
    private val lifecycle: WorkspaceLifecycleClient = WorkspaceLifecycleClient.Unavailable,
    private val preparationWait: io.github.amichne.kast.kernel.ElapsedTimeAllowance =
        io.github.amichne.kast.kernel.ElapsedTimeAllowance.Bounded(
            io.github.amichne.kast.protocol.contract.WorkspacePreparationBudget.limit
        ),
    private val managed: InstalledWorkspacePreparation? = null,
) : DaemonOperationClient by delegate, AutoCloseable {
    /** The returned client retains this exact ready incarnation and cannot prepare a replacement. */
    suspend fun prepared(root: CanonicalRoot): Refinement<PreparedDirectWorkspace, DaemonOperationFailure> =
        when (val owner = managed) {
            null -> Refinement.Rejected(DaemonOperationFailure.Host(HostFailure.CONFIGURATION_REJECTED))
            else ->
                when (val ready = owner.demand.prepareWithHost(root, owner::observeHost)) {
                    is Refinement.Rejected -> Refinement.Rejected(ready.failure.daemonFailure())
                    is Refinement.Refined ->
                        Refinement.Refined(
                            PreparedDirectWorkspace(
                                directDemandClient(ready.value.demand),
                                ready.value.host,
                                ready.value.preparationId.value.toString(),
                                ready.value.confirmReady,
                            )
                        )
                }
        }

    override fun close() {
        val interrupted = Thread.interrupted()
        try {
            runBlocking(NonCancellable) { preparations?.close() }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    /** Explicit session lifecycle effect; semantic reads never call this path. */
    fun lifecycle(request: WorkspaceLifecycleRequest): IdeLifecycleResult = lifecycle.execute(request, "kast-cli")

    fun preparationAllowance(): Refinement<io.github.amichne.kast.kernel.ElapsedTimeAllowance, DaemonOperationFailure> =
        if (preparations == null) Refinement.Rejected(DaemonOperationFailure.Host(HostFailure.CONFIGURATION_REJECTED))
        else Refinement.Refined(preparationWait)

    /** Submit the native operation synchronously; the persistent IDE owns it after this client exits. */
    fun beginPreparation(root: CanonicalRoot): Refinement<IdeLifecycleResult, DaemonOperationFailure> {
        if (preparations == null)
            return Refinement.Rejected(DaemonOperationFailure.Host(HostFailure.CONFIGURATION_REJECTED))
        val requestId = java.util.UUID.randomUUID().toString()
        val result =
            lifecycle.execute(
                WorkspaceLifecycleRequest.Open(root.path.toString(), requestId, preparationWait.protocolMillis()),
                "kast-hook",
            )
        return if (result is IdeLifecycleResult.Pending && result.requestId != requestId)
            Refinement.Rejected(DaemonOperationFailure.Protocol(DaemonOperationProtocolFailure.RESPONSE_REJECTED))
        else Refinement.Refined(result)
    }

    fun start(root: CanonicalRoot): Refinement<Unit, DaemonOperationFailure> {
        val owner =
            preparations ?: return Refinement.Rejected(DaemonOperationFailure.Host(HostFailure.CONFIGURATION_REJECTED))
        return when (val admission = owner.prepare(root)) {
            is Refinement.Refined -> Refinement.Refined(Unit)
            is Refinement.Rejected -> Refinement.Rejected(DaemonOperationFailure.Preparation(admission.failure))
        }
    }

    /** Health waits for the existing preparation owner before it inspects native readiness. */
    suspend fun awaitPreparation(root: CanonicalRoot): Refinement<Unit, DaemonOperationFailure> {
        val owner =
            preparations ?: return Refinement.Rejected(DaemonOperationFailure.Host(HostFailure.CONFIGURATION_REJECTED))
        val entry =
            when (val admitted = owner.prepare(root)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected ->
                    return Refinement.Rejected(DaemonOperationFailure.Preparation(admitted.failure))
            }
        return when (val outcome = entry.state.filterIsInstance<WorkspacePreparationOutcome.Terminal>().first()) {
            is WorkspacePreparationOutcome.Complete -> Refinement.Refined(Unit)
            is WorkspacePreparationOutcome.Rejected ->
                Refinement.Rejected(DaemonOperationFailure.Preparation(outcome.failure))
            is WorkspacePreparationOutcome.Blocked ->
                Refinement.Rejected(
                    DaemonOperationFailure.Workspace(
                        entry.id.value.toString(),
                        outcome.demandCause(),
                    )
                )
        }
    }
}

/** Session-owned direct tool adapter. The Host retains semantic authority. */
fun directWorkspaceOperationClient(home: Path, environment: Map<String, String>): DirectWorkspaceOperationClient =
    configuredDirectWorkspaceOperationClient(home, InstalledSavedConfigurationIngress.load(environment))

/** Explicit workspace waiting includes that physical workspace's saved configuration overlay. */
fun directWorkspaceOperationClient(
    home: Path,
    environment: Map<String, String>,
    installation: Path,
    workspace: CanonicalRoot,
): DirectWorkspaceOperationClient =
    configuredDirectWorkspaceOperationClient(
        home,
        InstalledWorkspaceConfigurationIngress.load(installation, workspace.path, environment),
    )

@Suppress("LongMethod")
private fun configuredDirectWorkspaceOperationClient(
    home: Path,
    saved: SavedConfigurationIngress,
): DirectWorkspaceOperationClient {
    val sources =
        when (saved) {
            is SavedConfigurationIngress.Loaded -> saved.sources
            is SavedConfigurationIngress.Rejected -> return rejectedDirectConfiguration()
        }
    val config =
        when (val resolved = ResolvedKastConfiguration.resolve(sources)) {
            is Refinement.Refined -> resolved.value
            is Refinement.Rejected -> return rejectedDirectConfiguration()
        }
    val preparation = InstalledWorkspacePreparation(home, config, "kast-cli")
    val delegate = DaemonOperationClient { root, call ->
        val operation =
            when (val admitted = directOperation(call)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected ->
                    return@DaemonOperationClient DaemonOperationResult.Rejected(
                        DaemonOperationClientRejection.Server(DaemonOperationFailure.Host(admitted.failure))
                    )
            }
        val selected =
            when (call.workspaceAdmission()) {
                WorkspaceOperationAdmission.PREPARE -> preparation.demand
                WorkspaceOperationAdmission.RUNNING_HOST -> preparation.running
                WorkspaceOperationAdmission.EXISTING_AUTHORITY -> preparation.existing
            }
        runBlocking { selected.query(root, operation) }.daemonResult()
    }
    return DirectWorkspaceOperationClient(
        delegate,
        preparation.operations,
        preparation.lifecycle,
        config.workspacePreparationWait,
        preparation,
    )
}

private fun directDemandClient(demand: WorkspaceDemand): DaemonOperationClient = DaemonOperationClient { root, call ->
    when (val operation = directOperation(call)) {
        is Refinement.Rejected ->
            DaemonOperationResult.Rejected(
                DaemonOperationClientRejection.Server(DaemonOperationFailure.Host(operation.failure))
            )
        is Refinement.Refined -> runBlocking { demand.query(root, operation.value) }.daemonResult()
    }
}

private fun WorkspaceDemandResult.daemonResult(): DaemonOperationResult =
    when (this) {
        is WorkspaceDemandResult.Native -> directResult(exchange)
        is WorkspaceDemandResult.Rejected ->
            DaemonOperationResult.Rejected(DaemonOperationClientRejection.Server(failure.daemonFailure()))
    }

internal fun WorkspaceDemandFailure.daemonFailure(): DaemonOperationFailure =
    when (this) {
        is WorkspaceDemandFailure.Admission -> DaemonOperationFailure.Preparation(failure)
        is WorkspaceDemandFailure.Operation -> DaemonOperationFailure.Workspace(id.value.toString(), cause)
    }

private fun rejectedDirectConfiguration() =
    DirectWorkspaceOperationClient(
        DaemonOperationClient { _, _ ->
            DaemonOperationResult.Rejected(
                DaemonOperationClientRejection.Server(DaemonOperationFailure.Host(HostFailure.CONFIGURATION_REJECTED))
            )
        },
        null,
        WorkspaceLifecycleClient.Unavailable,
    )

private val directPreparers = canonicalCliRequestPreparers()

@Suppress("CognitiveComplexMethod", "LongMethod")
internal fun directOperation(call: DaemonOperationCall): Refinement<HostOperation, HostFailure> {
    val prepared =
        when (call) {
            is DaemonOperationCall.PublicTool ->
                when (val canonical = call.tool.canonical) {
                    is PublicToolCanonical.Query -> directPreparers.queryRun.prepare(canonical.request)
                    is PublicToolCanonical.Source -> directPreparers.sourceRead.prepare(canonical.request)
                    is PublicToolCanonical.Diagnostics -> directPreparers.diagnosticCheck.prepare(canonical.request)
                    is PublicToolCanonical.Change -> return Refinement.Rejected(HostFailure.OPERATION_UNSUPPORTED)
                }
            is DaemonOperationCall.Canonical ->
                when (val read = call.read) {
                    is DaemonCanonicalRead.SourceRead -> directPreparers.sourceRead.prepare(read.request)
                    DaemonCanonicalRead.DeclaredEffectsCheck ->
                        directPreparers.declaredEffectsCheck.prepare(DeclaredEffectsCheckRequest)
                    is DaemonCanonicalRead.CallReplacementPlan ->
                        directPreparers.callReplacementPlan.prepare(read.request)
                    is DaemonCanonicalRead.InspectionRun -> directPreparers.inspectionRun.prepare(read.request)
                }
            DaemonOperationCall.WorkspaceStatus -> return Refinement.Refined(HostOperation.Status)
            DaemonOperationCall.PrepareWorkspace -> return Refinement.Rejected(HostFailure.OPERATION_UNSUPPORTED)
            is DaemonOperationCall.Change ->
                when (val action = call.action) {
                    is DaemonChangeAction.Plan -> directPreparers.changePlan.prepare(action.request)
                    is DaemonChangeAction.Apply -> directPreparers.changeApply.prepare(action.request)
                    is DaemonChangeAction.Recover -> directPreparers.changeRecover.prepare(action.request)
                    is DaemonChangeAction.Restore -> directPreparers.changeRestore.prepare(action.request)
                    is DaemonChangeAction.Cleanup -> directPreparers.changeCleanup.prepare(action.request)
                }
        }
    val request =
        when (prepared) {
            is OperationPreparation.Prepared -> prepared.request
            is OperationPreparation.Rejected -> return Refinement.Rejected(HostFailure.INVALID_REQUEST)
        }
    return when (call) {
        is DaemonOperationCall.Change ->
            when (val action = call.action) {
                is DaemonChangeAction.Plan -> HostOperation.Plan.admit(request)
                is DaemonChangeAction.Restore -> HostOperation.Restore.admit(request)
                is DaemonChangeAction.Cleanup -> HostOperation.Cleanup.admit(request)
                is DaemonChangeAction.Apply ->
                    directMutation(
                        request,
                        HostedMutationOperation.CHANGE_APPLY,
                        action.request.planIdentity.value,
                    )
                is DaemonChangeAction.Recover ->
                    directMutation(
                        request,
                        HostedMutationOperation.CHANGE_RECOVER,
                        action.request.planIdentity.value,
                    )
            }
        is DaemonOperationCall.PublicTool,
        is DaemonOperationCall.Canonical,
        DaemonOperationCall.WorkspaceStatus,
        DaemonOperationCall.PrepareWorkspace -> HostOperation.Read.admit(request)
    }
}

private fun directMutation(
    request: io.github.amichne.kast.protocol.wire.presentation.PreparedOperationRequest,
    kind: HostedMutationOperation,
    identity: String,
): Refinement<HostOperation, HostFailure> {
    val plan =
        when (val parsed = HostedPlanIdentity.parse(identity)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> return parsed
        }
    return HostOperation.Mutation.admit(request, kind, plan)
}

private fun directResult(exchange: HostExchange): DaemonOperationResult =
    when (exchange) {
        is HostExchange.Received -> DaemonOperationResult.Complete(exchange.document)
        is HostExchange.HostRejected -> DaemonOperationResult.OperationRejected(exchange.document)
        is HostExchange.Rejected ->
            DaemonOperationResult.Rejected(
                DaemonOperationClientRejection.Server(DaemonOperationFailure.Host(exchange.failure))
            )
        is HostExchange.Semantic ->
            when (val outcome = exchange.outcome) {
                is ProjectedOperationOutcome.Complete -> DaemonOperationResult.Complete(outcome.document)
                is ProjectedOperationOutcome.Qualified -> DaemonOperationResult.Qualified(outcome.document)
                is ProjectedOperationOutcome.Rejected -> DaemonOperationResult.OperationRejected(outcome.document)
            }
    }
