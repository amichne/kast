package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.coordinator.ide.HostAttempt
import io.github.amichne.kast.coordinator.ide.HostClient
import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostIncarnationFailure
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostedPresemanticRecovery
import io.github.amichne.kast.coordinator.ide.ObservedHost
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import io.github.amichne.kast.protocol.contract.WorkspaceInspectionReadinessReason
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal fun interface WorkspaceDemand {
    suspend fun query(root: CanonicalRoot, operation: HostOperation): WorkspaceDemandResult
}

/** Explicit existing-host adapter retained for direct callers and narrow provider fixtures. */
internal class ExistingWorkspaceDemand(
    private val client: HostClient,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : WorkspaceDemand {
    override suspend fun query(root: CanonicalRoot, operation: HostOperation): WorkspaceDemandResult =
        WorkspaceDemandResult.Native(runInterruptible(dispatcher) { client.query(root, operation) })
}

/** Asks the running Host first. Only a Host that needs a newer model gets an import and the operation again. */
internal class RunningHostDemand(
    private val existing: WorkspaceDemand,
    private val prepared: PreparedWorkspaceDemand,
) : WorkspaceDemand {
    override suspend fun query(root: CanonicalRoot, operation: HostOperation): WorkspaceDemandResult {
        val answer = existing.query(root, operation)
        return when (val retry = answer.retry(HostAttempt.First(operation))) {
            HostRetry.None -> answer
            is HostRetry.Again ->
                when (val attempt = retry.attempt) {
                    is HostAttempt.AfterImport -> prepared.queryAfterImport(root, attempt)
                    is HostAttempt.First,
                    is HostAttempt.AfterMove -> answer
                }
        }
    }
}

internal sealed interface WorkspaceDemandResult {
    data class Native(val exchange: HostExchange) : WorkspaceDemandResult

    data class Rejected(val failure: WorkspaceDemandFailure) : WorkspaceDemandResult
}

internal sealed interface WorkspaceDemandFailure {
    data class Admission(val root: CanonicalRoot, val failure: WorkspacePreparationFailure) : WorkspaceDemandFailure

    data class Operation(val id: WorkspacePreparationId, val root: CanonicalRoot, val cause: WorkspaceDemandCause) :
        WorkspaceDemandFailure
}

@Serializable
sealed interface WorkspaceDemandCause {
    @Serializable
    @SerialName("preparation")
    data class Preparation(
        val failure: WorkspacePreparationFailure,
        /** What the Host last waited for when the time of the preparation ended. */
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val waitingFor: WorkspaceInspectionReadinessReason? = null,
    ) : WorkspaceDemandCause

    @Serializable
    @SerialName("lifecycle")
    data class Lifecycle(
        val reason: IdeLifecycleFailure,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val gradleJvm: GradleJvmRejection? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val gradleImport: GradleImportRejection? = null,
        /** What the preparation still waited for when its time ended. */
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val waitingFor: WorkspaceInspectionReadinessReason? = null,
    ) : WorkspaceDemandCause

    @Serializable @SerialName("host_changed") data object HostChanged : WorkspaceDemandCause

    @Serializable
    @SerialName("host_incarnation")
    data class HostIncarnation(val reason: HostIncarnationFailure) : WorkspaceDemandCause
}

/** [confirmReady] inspects the current Host for this exact retained target. It sends no semantic operation. */
internal data class PreparedWorkspaceAuthority(
    val demand: WorkspaceDemand,
    val host: ObservedHost,
    val preparationId: WorkspacePreparationId,
    val confirmReady: suspend () -> Refinement<Unit, WorkspaceDemandFailure>,
)

internal class PreparedWorkspaceDemand(
    private val preparations: WorkspacePreparations,
    private val inspect: suspend () -> IdeLifecycleResult,
    private val invoke: suspend (PreparedWorkspace, HostAttempt) -> HostExchange,
) : WorkspaceDemand {
    override suspend fun query(root: CanonicalRoot, operation: HostOperation): WorkspaceDemandResult {
        val ready =
            when (val prepared = prepareReady(root)) {
                is Refinement.Rejected -> return WorkspaceDemandResult.Rejected(prepared.failure)
                is Refinement.Refined -> prepared.value
            }
        val attempt = HostAttempt.First(operation)
        val first = queryReady(ready.entry, ready.workspace, attempt)
        val failure = (first as? WorkspaceDemandResult.Rejected)?.failure as? WorkspaceDemandFailure.Operation
        // No semantic operation was sent when inspection found a changed or exited host, so a fresh preparation may
        // launch or select its replacement. A mutation is never replayed against another Host incarnation.
        return if (failure?.cause in REPREPARABLE && operation !is HostOperation.Mutation) queryOnce(root, operation)
        else retryPrepared(ready, attempt, first)
    }

    private suspend fun queryOnce(root: CanonicalRoot, operation: HostOperation): WorkspaceDemandResult =
        when (val ready = prepareReady(root)) {
            is Refinement.Rejected -> WorkspaceDemandResult.Rejected(ready.failure)
            is Refinement.Refined -> queryHeld(ready.value, HostAttempt.First(operation))
        }

    /** Another client sent the first attempt, so this one starts with the attempt that follows an import. */
    suspend fun queryAfterImport(root: CanonicalRoot, attempt: HostAttempt.AfterImport): WorkspaceDemandResult =
        when (val ready = prepareReady(root)) {
            is Refinement.Rejected -> WorkspaceDemandResult.Rejected(ready.failure)
            is Refinement.Refined -> queryHeld(ready.value, attempt)
        }

    /** Captures exact authority. Readiness recovery cannot substitute a different Host or project. */
    suspend fun prepare(root: CanonicalRoot): Refinement<WorkspaceDemand, WorkspaceDemandFailure> =
        when (val ready = prepareReady(root)) {
            is Refinement.Rejected -> ready
            is Refinement.Refined -> Refinement.Refined(capture(root, ready.value))
        }

    suspend fun prepareWithHost(
        root: CanonicalRoot,
        observeHost: suspend (IdeProjectTarget) -> Refinement<ObservedHost, HostIncarnationFailure>,
    ): Refinement<PreparedWorkspaceAuthority, WorkspaceDemandFailure> {
        val ready =
            when (val prepared = prepareReady(root)) {
                is Refinement.Rejected -> return prepared
                is Refinement.Refined -> prepared.value
            }
        val host =
            when (val observed = observeHost(ready.workspace.target)) {
                is Refinement.Rejected ->
                    return Refinement.Rejected(
                        WorkspaceDemandFailure.Operation(
                            ready.entry.id,
                            root,
                            WorkspaceDemandCause.HostIncarnation(observed.failure),
                        )
                    )
                is Refinement.Refined -> observed.value
            }
        return Refinement.Refined(
            PreparedWorkspaceAuthority(capture(root, ready), host, ready.entry.id) {
                confirmReady(ready.entry, ready.workspace)
            }
        )
    }

    private fun capture(root: CanonicalRoot, ready: Ready) = WorkspaceDemand { selected, operation ->
        if (selected != root)
            WorkspaceDemandResult.Rejected(
                WorkspaceDemandFailure.Admission(selected, WorkspacePreparationFailure.ROOT_REJECTED)
            )
        else queryPrepared(ready, operation)
    }

    private data class Ready(val entry: WorkspacePreparation, val workspace: PreparedWorkspace)

    private suspend fun prepareReady(root: CanonicalRoot): Refinement<Ready, WorkspaceDemandFailure> {
        val entry =
            when (val admitted = preparations.prepareForDemand(root)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected ->
                    return Refinement.Rejected(WorkspaceDemandFailure.Admission(root, admitted.failure))
            }
        return when (val outcome = entry.state.filterIsInstance<WorkspacePreparationOutcome.Terminal>().first()) {
            is WorkspacePreparationOutcome.Complete -> Refinement.Refined(Ready(entry, outcome.workspace))
            is WorkspacePreparationOutcome.Rejected ->
                Refinement.Rejected(WorkspaceDemandFailure.Operation(entry.id, root, outcome.demandCause()))
            is WorkspacePreparationOutcome.Blocked ->
                Refinement.Rejected(WorkspaceDemandFailure.Operation(entry.id, root, outcome.demandCause()))
        }
    }

    /** Each held operation starts from the current completed record for the same exact target. */
    private suspend fun queryPrepared(held: Ready, operation: HostOperation): WorkspaceDemandResult {
        val (entry, workspace) = preparations.current(held.entry, held.workspace)
        return queryHeld(Ready(entry, workspace), HostAttempt.First(operation))
    }

    private suspend fun queryHeld(ready: Ready, attempt: HostAttempt): WorkspaceDemandResult =
        retryPrepared(ready, attempt, queryReady(ready.entry, ready.workspace, attempt))

    /** A Host that asks for a newer model evaluated nothing, so at most two attempts evaluate the operation. */
    private suspend fun retryPrepared(
        ready: Ready,
        attempt: HostAttempt,
        answer: WorkspaceDemandResult,
    ): WorkspaceDemandResult =
        when (val retry = answer.retry(attempt)) {
            HostRetry.None -> answer
            is HostRetry.Again -> {
                preparations.invalidate(ready.entry.id, ready.workspace)
                when (val refreshed = prepareReady(ready.workspace.root)) {
                    is Refinement.Rejected -> WorkspaceDemandResult.Rejected(refreshed.failure)
                    is Refinement.Refined ->
                        if (refreshed.value.workspace.target == ready.workspace.target)
                            queryHeld(refreshed.value, retry.attempt)
                        else rejected(ready.entry, WorkspaceDemandCause.HostChanged)
                }
            }
        }

    private suspend fun queryReady(
        entry: WorkspacePreparation,
        workspace: PreparedWorkspace,
        attempt: HostAttempt,
    ): WorkspaceDemandResult =
        when (val current = confirmReady(entry, workspace)) {
            is Refinement.Rejected -> WorkspaceDemandResult.Rejected(current.failure)
            is Refinement.Refined -> {
                val exchange = invoke(workspace, attempt)
                if (exchange is HostExchange.HostRejected && exchange.recovery is HostedPresemanticRecovery.ModelReload)
                    preparations.invalidate(entry.id, workspace)
                WorkspaceDemandResult.Native(exchange)
            }
        }

    /** Admits only the same Host with exactly this project target; a stale or exited target invalidates [entry]. */
    private suspend fun confirmReady(
        entry: WorkspacePreparation,
        workspace: PreparedWorkspace,
    ): Refinement<Unit, WorkspaceDemandFailure> =
        when (val observed = inspect()) {
            is IdeLifecycleResult.Inspected -> {
                val exact = observed.projects.filter { it.target.root == workspace.root.path.toString() }
                if (observed.host == workspace.host.toString() && exact.singleOrNull()?.target == workspace.target)
                    Refinement.Refined(Unit)
                else {
                    preparations.invalidate(entry.id, workspace)
                    Refinement.Rejected(failure(entry, WorkspaceDemandCause.HostChanged))
                }
            }
            is IdeLifecycleResult.Blocked -> {
                // An exited Host, such as one stopped by idle shutdown, never answers this preparation again.
                if (observed.reason == IdeLifecycleFailure.HOST_UNAVAILABLE)
                    preparations.invalidate(entry.id, workspace)
                Refinement.Rejected(failure(entry, WorkspacePreparationOutcome.Blocked(observed).demandCause()))
            }
            is IdeLifecycleResult.HostSettling,
            is IdeLifecycleResult.HostSettled,
            is IdeLifecycleResult.HostResumed,
            is IdeLifecycleResult.HostStopRequested,
            is IdeLifecycleResult.Pending,
            is IdeLifecycleResult.Opened,
            is IdeLifecycleResult.Presented,
            is IdeLifecycleResult.Synced,
            is IdeLifecycleResult.Configured,
            is IdeLifecycleResult.Released,
            is IdeLifecycleResult.Closed ->
                Refinement.Rejected(
                    failure(entry, WorkspaceDemandCause.Preparation(WorkspacePreparationFailure.RESPONSE_REJECTED))
                )
        }

    private fun rejected(entry: WorkspacePreparation, cause: WorkspaceDemandCause) =
        WorkspaceDemandResult.Rejected(failure(entry, cause))

    private fun failure(entry: WorkspacePreparation, cause: WorkspaceDemandCause) =
        WorkspaceDemandFailure.Operation(entry.id, entry.root, cause)

    private companion object {
        val REPREPARABLE: Set<WorkspaceDemandCause> =
            setOf(
                WorkspaceDemandCause.HostChanged,
                WorkspaceDemandCause.Lifecycle(IdeLifecycleFailure.HOST_UNAVAILABLE),
            )
    }
}

private sealed interface HostRetry {
    data object None : HostRetry

    data class Again(val attempt: HostAttempt) : HostRetry
}

private fun WorkspaceDemandResult.retry(attempt: HostAttempt): HostRetry =
    when (this) {
        is WorkspaceDemandResult.Rejected -> HostRetry.None
        is WorkspaceDemandResult.Native ->
            when (val exchange = exchange) {
                is HostExchange.HostRejected -> exchange.retry(attempt)
                is HostExchange.Received,
                is HostExchange.Semantic,
                is HostExchange.Rejected -> HostRetry.None
            }
    }

private fun HostExchange.HostRejected.retry(attempt: HostAttempt): HostRetry =
    when (val operation = attempt.operation) {
        is HostOperation.ModelReader ->
            when (val recovery = recovery) {
                is HostedPresemanticRecovery.ModelReload -> attempt.afterImport(operation, recovery.needs)
                HostedPresemanticRecovery.None ->
                    if (isMovedHostedRead(document.value)) attempt.afterMove(operation) else HostRetry.None
            }
        is HostOperation.Mutation,
        HostOperation.Status -> HostRetry.None
    }

private fun HostAttempt.afterImport(operation: HostOperation.ModelReader, needs: ModelInputRevision): HostRetry =
    when (this) {
        is HostAttempt.First,
        is HostAttempt.AfterMove ->
            HostRetry.Again(HostAttempt.AfterImport(operation, needs, HostAttempt.Preparation.MAY_SHARE_AN_IMPORT))
        is HostAttempt.AfterImport ->
            when (preparation) {
                HostAttempt.Preparation.MAY_SHARE_AN_IMPORT ->
                    HostRetry.Again(
                        HostAttempt.AfterImport(operation, needs, HostAttempt.Preparation.BEGAN_AFTER_THE_CHANGE)
                    )
                HostAttempt.Preparation.BEGAN_AFTER_THE_CHANGE -> HostRetry.None
            }
    }

private fun HostAttempt.afterMove(operation: HostOperation.ModelReader): HostRetry =
    when (operation) {
        is HostOperation.Read ->
            when (this) {
                is HostAttempt.First -> HostRetry.Again(HostAttempt.AfterMove(operation))
                is HostAttempt.AfterMove,
                is HostAttempt.AfterImport -> HostRetry.None
            }
        is HostOperation.Plan,
        is HostOperation.Restore,
        is HostOperation.Cleanup -> HostRetry.None
    }

/** Refine only the exact schema-admitted read rejection, not text or generic semantic failures. */
fun isMovedHostedRead(document: String): Boolean =
    try {
        readinessJson.decodeFromString<MovedRead>(document).schemaVersion == 1
    } catch (_: SerializationException) {
        false
    }

@Serializable
private data class MovedRead(
    val schemaVersion: Int,
    val outcome: MovedReadOutcome,
    val failure: MovedReadFailure,
    val detail: MovedReadDetail,
    val stage: MovedReadStage,
)

@Serializable
private enum class MovedReadOutcome {
    @SerialName("rejected") REJECTED
}

@Serializable
private enum class MovedReadFailure {
    FRESHNESS_REJECTED
}

@Serializable
private enum class MovedReadDetail {
    MOVED
}

/** The stages from which a Host restarts a moved read (HostedQueryProgress.restartAfterMovedRead). */
@Serializable
private enum class MovedReadStage {
    EPOCH_OBSERVATION,
    MODEL_CAPTURE,
    CONTENT_REVALIDATION,
}

private val readinessJson = Json { ignoreUnknownKeys = true }
