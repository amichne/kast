package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.coordinator.CoordinatorOperationExecutor
import io.github.amichne.kast.coordinator.CoordinatorOperationRequest
import io.github.amichne.kast.coordinator.CoordinatorRequestExecutor
import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.DaemonOperationProtocolFailure
import io.github.amichne.kast.coordinator.DaemonOperationResult
import io.github.amichne.kast.coordinator.WorkspaceOperationAdmission
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemandCause
import io.github.amichne.kast.coordinator.workspaceAdmission
import io.github.amichne.kast.distribution.cli.ControlStage
import io.github.amichne.kast.distribution.cli.ControlStageOutcome
import io.github.amichne.kast.distribution.cli.ControlStageTrace
import io.github.amichne.kast.distribution.cli.WorkspaceQueryEnvironment
import io.github.amichne.kast.distribution.contract.HostSettingsComparison
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Each root has one retained binding and its own permit: reads share it, and a change or a close runs alone.
 * Preparation belongs to the coordinator.
 */
internal class ManagedCoordinatorOperations(
    private val environment: Map<String, String>,
    private val acquisition: ManagedWorkspaceAcquisition,
) : CoordinatorOperationExecutor, CoordinatorRequestExecutor, AutoCloseable {
    constructor(context: InstalledClientContext) : this(context.environment, InstalledWorkspaceAcquisition(context))

    private val monitor = Any()
    private val entries = mutableMapOf<CanonicalRoot, WorkspaceSlot>()
    private val preparations = SupervisorJob()
    private val preparationScope = CoroutineScope(preparations + Dispatchers.IO)
    private val hostCleanup = SupervisorJob()
    private val hostCleanupScope = CoroutineScope(hostCleanup + Dispatchers.IO)
    private var closed = false

    override suspend fun execute(root: CanonicalRoot, operation: DaemonOperationCall): DaemonOperationResult =
        execute(root, WorkspaceSettings.explicit(environment), operation)

    override suspend fun execute(request: CoordinatorOperationRequest): DaemonOperationResult =
        execute(
            request.root,
            WorkspaceSettings.explicit(
                request.settings.environmentOver(environment),
                request.settings.gradleImportEnvironment,
            ),
            request.call,
        )

    suspend fun execute(
        root: CanonicalRoot,
        settings: WorkspaceSettings,
        operation: DaemonOperationCall,
    ): DaemonOperationResult {
        val request = settings.applyTo(environment)
        return when (operation.workspaceAdmission()) {
            WorkspaceOperationAdmission.RUNNING_HOST,
            WorkspaceOperationAdmission.EXISTING_AUTHORITY -> existing(root, request, operation)
            WorkspaceOperationAdmission.PREPARE -> {
                val result = preparedRead(root, settings, request, operation)
                if (result.workspaceRejection()?.cause?.reprepares(operation) == true)
                    preparedRead(root, settings, request, operation)
                else result
            }
        }
    }

    private suspend fun existing(
        root: CanonicalRoot,
        request: WorkspaceQueryEnvironment,
        operation: DaemonOperationCall,
    ): DaemonOperationResult {
        val slot = synchronized(monitor) { entries[root] }
        suspend fun read(): DaemonOperationResult {
            if (synchronized(monitor) { closed || entries[root] !== slot || slot?.state is WorkspaceEntry.Draining })
                return rejectedOperation(lifecycleTransition)
            val ready = synchronized(monitor) { slot?.state as? WorkspaceEntry.Ready }
            return runInterruptible(Dispatchers.IO) {
                acquisition.existing(root, request, operation, ready?.binding?.identity)
            }
        }
        return if (slot == null) read() else slot.permit.use(operation.workspaceUse()) { read() }
    }

    private suspend fun preparedRead(
        root: CanonicalRoot,
        settings: WorkspaceSettings,
        request: WorkspaceQueryEnvironment,
        operation: DaemonOperationCall,
    ): DaemonOperationResult {
        val (slot, ready) =
            when (val prepared = prepared(root, settings)) {
                is Refinement.Rejected -> return rejectedOperation(prepared.failure)
                is Refinement.Refined -> prepared.value
            }
        val result = slot.permit.use(operation.workspaceUse()) { read(root, request, operation, slot, ready) }
        val failure = result.workspaceRejection()?.takeIf { it.cause.invalidatesBinding() } ?: return result
        // The binding closes before this caller returns, and only after every other read of it has finished.
        if (revoke(slot, ready, failure))
            withContext(NonCancellable) {
                slot.permit.use(WorkspaceUse.EXCLUSIVE) {
                    runInterruptible(Dispatchers.IO) { ready.binding.close() }
                }
            }
        return result
    }

    private tailrec suspend fun prepared(
        root: CanonicalRoot,
        settings: WorkspaceSettings,
    ): Refinement<WorkspaceReadiness, DaemonOperationFailure> {
        val ticket =
            when (val admitted = prepareFor(root, settings)) {
                is Refinement.Rejected -> return admitted
                is Refinement.Refined -> admitted.value
            }
        return when (val selected = ticket.await(settings)) {
            is Refinement.Refined -> Refinement.Refined(WorkspaceReadiness(ticket.slot, selected.value))
            is Refinement.Rejected -> if (ticket.answers(selected.failure)) selected else prepared(root, settings)
        }
    }

    private suspend fun read(
        root: CanonicalRoot,
        request: WorkspaceQueryEnvironment,
        operation: DaemonOperationCall,
        slot: WorkspaceSlot,
        ready: WorkspaceEntry.Ready,
    ): DaemonOperationResult {
        val invalid =
            synchronized(monitor) {
                when {
                    closed -> lifecycleTransition
                    slot.state === ready -> null
                    else -> (slot.state as? WorkspaceEntry.Failed)?.reason ?: lifecycleTransition
                }
            }
        if (invalid != null) return rejectedOperation(invalid)
        val result =
            runInterruptible(Dispatchers.IO) {
                when (
                    val leased =
                        acquisition.withRequestLease(root, request, ready.binding.identity) {
                            ready.binding.execute(root, operation)
                        }
                ) {
                    is Refinement.Rejected -> rejectedOperation(leased.failure)
                    is Refinement.Refined -> leased.value
                }
            }
        return result
    }

    /** Only the first caller to see [ready] fail records the failure; that caller owns closing its binding. */
    private fun revoke(slot: WorkspaceSlot, ready: WorkspaceEntry.Ready, failure: DaemonOperationFailure): Boolean =
        synchronized(monitor) {
            if (slot.state !== ready) false
            else {
                slot.state = WorkspaceEntry.Failed(failure)
                true
            }
        }

    private fun prepareFor(
        root: CanonicalRoot,
        settings: WorkspaceSettings,
    ): Refinement<WorkspaceTicket, DaemonOperationFailure> =
        synchronized(monitor) {
            if (closed) return@synchronized Refinement.Rejected(lifecycleTransition)
            val slot = entries[root] ?: return@synchronized Refinement.Refined(beginPreparation(root, null, settings))
            when (val entry = slot.state) {
                is WorkspaceEntry.Failed -> Refinement.Refined(beginPreparation(root, slot, settings))
                is WorkspaceEntry.Draining -> Refinement.Rejected(lifecycleTransition)
                is WorkspaceEntry.Ready -> Refinement.Refined(WorkspaceTicket(slot, entry, PreparationOrigin.SHARED))
                is WorkspaceEntry.Preparing -> joinPreparation(root, slot, entry, settings.host)
            }
        }

    private fun joinPreparation(
        root: CanonicalRoot,
        slot: WorkspaceSlot,
        entry: WorkspaceEntry.Preparing,
        requested: WorkspaceSettingsIdentity,
    ): Refinement<WorkspaceTicket, DaemonOperationFailure> {
        if (entry.settings == requested) {
            ControlStageTrace.record(
                ControlStage.WORKSPACE_PREPARATION_JOIN,
                ControlStageOutcome.REUSED,
                System.nanoTime(),
            )
            return Refinement.Refined(WorkspaceTicket(slot, entry, PreparationOrigin.SHARED))
        }
        val conflict =
            hostSettingsConflict(
                HostSettingsComparison.PREPARING,
                root,
                requested = requested.values,
                prepared = entry.settings.values,
                homeChanged = false,
                delegatedChanged = requested.delegated != entry.settings.delegated,
            )
        return Refinement.Rejected(DaemonOperationFailure.ManagedWorkspace(conflict))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun beginPreparation(
        root: CanonicalRoot,
        retainedSlot: WorkspaceSlot?,
        settings: WorkspaceSettings,
    ): WorkspaceTicket {
        val preparing = WorkspaceEntry.Preparing(settings.host, CompletableDeferred())
        val slot = retainedSlot ?: WorkspaceSlot(preparing).also { entries[root] = it }
        slot.state = preparing
        // An atomic start settles a job cancelled before dispatch. runInterruptible discards a value returned while
        // cancellation is pending, so the assignment keeps a returned binding for the drain that closes it.
        preparationScope.launch(start = CoroutineStart.ATOMIC) {
            var returned: Refinement<PreparedWorkspaceBinding, DaemonOperationFailure>? = null
            try {
                runInterruptible { returned = acquisition.prepare(root, settings.applyTo(environment, emptyMap())) }
            } finally {
                val prepared = returned?.takeIf { isActive || it is Refinement.Refined }
                finishPreparation(slot, preparing, prepared ?: Refinement.Rejected(lifecycleTransition))
            }
        }
        return WorkspaceTicket(slot, preparing, PreparationOrigin.OWN)
    }

    private fun finishPreparation(
        slot: WorkspaceSlot,
        preparing: WorkspaceEntry.Preparing,
        prepared: Refinement<PreparedWorkspaceBinding, DaemonOperationFailure>,
    ) {
        val result =
            when (prepared) {
                is Refinement.Rejected -> prepared
                is Refinement.Refined -> Refinement.Refined(WorkspaceEntry.Ready(preparing.settings, prepared.value))
            }
        val ready = (result as? Refinement.Refined)?.value
        synchronized(monitor) {
            if (slot.state === preparing)
                slot.state =
                    when (result) {
                        is Refinement.Refined -> result.value
                        is Refinement.Rejected -> WorkspaceEntry.Failed(result.failure)
                    }
            ready?.let { watchHost(slot, it) }
            preparing.result.complete(result)
        }
    }

    private fun watchHost(slot: WorkspaceSlot, ready: WorkspaceEntry.Ready) {
        val authority = ready.binding.authority ?: return
        authority.host.exit.thenAccept { exit ->
            recordCoordinatorHostExit(exit)
            val failure =
                DaemonOperationFailure.Workspace(
                    authority.preparationId,
                    WorkspaceDemandCause.Lifecycle(IdeLifecycleFailure.HOST_UNAVAILABLE),
                )
            if (revoke(slot, ready, failure))
                hostCleanupScope.launch {
                    slot.permit.use(WorkspaceUse.EXCLUSIVE) { runInterruptible { ready.binding.close() } }
                }
        }
    }

    fun phase(root: CanonicalRoot): WorkspacePhase? = synchronized(monitor) { entries[root]?.state?.phase }

    suspend fun drain(root: CanonicalRoot): WorkspaceDrain {
        val ticket =
            synchronized(monitor) {
                val slot = entries[root] ?: return WorkspaceDrain.NOT_REGISTERED
                val state = slot.state
                if (state is WorkspaceEntry.Draining) DrainTicket.Join(state)
                else {
                    val draining = WorkspaceEntry.Draining(state, CompletableDeferred())
                    slot.state = draining
                    DrainTicket.Own(slot, draining)
                }
            }
        when (ticket) {
            is DrainTicket.Join -> ticket.state.finished.await()
            is DrainTicket.Own -> finishDrain(root, ticket)
        }
        return WorkspaceDrain.DRAINED
    }

    private suspend fun finishDrain(root: CanonicalRoot, ticket: DrainTicket.Own) =
        withContext(NonCancellable) {
            try {
                val binding = (ticket.state.prior as? WorkspaceEntry.Available)?.await()
                ticket.slot.permit.use(WorkspaceUse.EXCLUSIVE) {
                    if (binding is Refinement.Refined)
                        runInterruptible(Dispatchers.IO) { binding.value.binding.close() }
                }
            } finally {
                synchronized(monitor) { entries.remove(root, ticket.slot) }
                ticket.state.finished.complete(Unit)
            }
        }

    /**
     * Interrupts every preparation, which settles its Preparing result, and then drains each slot behind its permit.
     * Host-exit cleanup jobs are not cancelled, so each revoked binding still closes.
     */
    override fun close() {
        val interrupted = Thread.interrupted()
        try {
            val roots =
                synchronized(monitor) {
                    closed = true
                    entries.keys.toList()
                }
            preparations.cancel()
            runBlocking(NonCancellable) {
                roots.forEach {
                    val _ = drain(it)
                }
                preparations.join()
                hostCleanup.complete()
                hostCleanup.join()
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}

private fun DaemonOperationResult.workspaceRejection(): DaemonOperationFailure.Workspace? {
    val rejection = (this as? DaemonOperationResult.Rejected)?.failure as? DaemonOperationClientRejection.Server
    return rejection?.failure as? DaemonOperationFailure.Workspace
}

private fun WorkspaceDemandCause.invalidatesBinding(): Boolean =
    this == hostUnavailable || this == WorkspaceDemandCause.HostChanged

/** A workspace wait sends no semantic operation, so a stale project target may be prepared once more. */
private fun WorkspaceDemandCause.reprepares(operation: DaemonOperationCall): Boolean =
    this == hostUnavailable ||
        (operation == DaemonOperationCall.PrepareWorkspace && this == WorkspaceDemandCause.HostChanged)

// A HostChanged result can also follow a readiness retry. Revoke its binding without replaying the operation.
private val hostUnavailable = WorkspaceDemandCause.Lifecycle(IdeLifecycleFailure.HOST_UNAVAILABLE)
private val lifecycleTransition = DaemonOperationFailure.Protocol(DaemonOperationProtocolFailure.LIFECYCLE_TRANSITION)
