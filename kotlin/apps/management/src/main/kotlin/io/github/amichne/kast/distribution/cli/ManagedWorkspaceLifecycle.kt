package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.ManagementRoot
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.EDIT_RESTORE_COMMAND
import io.github.amichne.kast.protocol.contract.editRestoreCommand
import java.nio.file.Path
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal sealed interface WorkspaceScope {
    data object Current : WorkspaceScope

    data object All : WorkspaceScope

    data class Explicit(val directory: Path) : WorkspaceScope
}

internal fun selectWorkspaceScope(workspace: String?, all: Boolean): WorkspaceScope {
    if (all && workspace != null) throw com.github.ajalt.clikt.core.CliktError("--all conflicts with --workspace")
    return when {
        all -> WorkspaceScope.All
        workspace == null -> WorkspaceScope.Current
        else ->
            try {
                WorkspaceScope.Explicit(Path.of(workspace))
            } catch (_: java.nio.file.InvalidPathException) {
                throw com.github.ajalt.clikt.core.CliktError("invalid workspace path")
            }
    }
}

internal fun scopedWorkspaces(
    store: ContainerStore,
    scope: WorkspaceScope,
    directory: Path,
): Refinement<List<ContainerStoreEntry>, ContainerFailure> =
    when (scope) {
        WorkspaceScope.All -> store.enumerate()
        WorkspaceScope.Current -> workspaceEntry(store, directory)
        is WorkspaceScope.Explicit -> workspaceEntry(store, scope.directory.toAbsolutePath())
    }

private fun workspaceEntry(
    store: ContainerStore,
    directory: Path,
): Refinement<List<ContainerStoreEntry>, ContainerFailure> =
    when (val root = FilesystemCanonicalRootDiscovery.discover(directory)) {
        is CanonicalRootDiscovery.Rejected -> Refinement.Rejected(ContainerFailure.INVALID_WORKSPACE)
        is CanonicalRootDiscovery.Discovered ->
            when (val owned = store.workspace(root.root.path)) {
                is Refinement.Rejected -> owned
                is Refinement.Refined -> Refinement.Refined(listOf(ContainerStoreEntry.Admitted(owned.value)))
            }
    }

/** One attempted workspace Host's stop result, named by its workspace. */
@Serializable
internal sealed interface WorkspaceHostStop {
    val workspace: String

    @Serializable @SerialName("STOPPED") data class Stopped(override val workspace: String) : WorkspaceHostStop

    @Serializable
    @SerialName("REJECTED")
    data class Rejected(override val workspace: String, val failure: ContainerFailure) : WorkspaceHostStop
}

/**
 * Scoped stop holds an exclusive request lease on each Host while it retires that Host, but writes no shutdown fence or
 * persistent disablement. A rejection here means no Host was attempted. Otherwise every admitted Host is attempted and
 * has its own outcome. One Host's failure or one unreadable record does not stop the others, and only a cancellation
 * ends the remaining tries.
 */
internal fun stopManagedWorkspaces(
    store: ContainerStore,
    scope: WorkspaceScope,
    directory: Path,
    retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>,
): Refinement<List<WorkspaceHostStop>, ContainerFailure> =
    when (val selected = containerFiles { admitStopScope(store, scope, directory) }) {
        is Refinement.Rejected -> selected
        is Refinement.Refined -> {
            val outcomes = mutableListOf<WorkspaceHostStop>()
            for (container in selected.value.hosts) {
                val outcome = stopWorkspaceHost(store, container, retire)
                outcomes += outcome
                if (outcome is WorkspaceHostStop.Rejected && outcome.failure in STOP_CANCELLATIONS) break
            }
            Refinement.Refined(outcomes + selected.value.unreadable)
        }
    }

/** The Hosts that a stop can attempt, and the records that name no Host. */
private data class StopSelection(
    val hosts: List<AdmittedContainer>,
    val unreadable: List<WorkspaceHostStop.Rejected>,
)

private fun admitStopScope(
    store: ContainerStore,
    scope: WorkspaceScope,
    directory: Path,
): Refinement<StopSelection, ContainerFailure> {
    val entries =
        when (val selected = scopedWorkspaces(store, scope, directory)) {
            is Refinement.Rejected -> return selected
            is Refinement.Refined -> selected.value
        }
    val hosts = mutableListOf<AdmittedContainer>()
    val unreadable = mutableListOf<WorkspaceHostStop.Rejected>()
    for (entry in entries) {
        when (val admitted = admitWorkspaceGeneration(store, entry)) {
            is Refinement.Refined -> hosts += admitted.value
            is Refinement.Rejected ->
                unreadable += WorkspaceHostStop.Rejected(entry.recorded.toString(), admitted.failure)
        }
    }
    val first = unreadable.firstOrNull()
    return if (hosts.isEmpty() && first != null) Refinement.Rejected(first.failure)
    else Refinement.Refined(StopSelection(hosts.sortedBy { it.id.text }, unreadable))
}

/** The workspace that an entry records, or its directory in the store when the record is not readable. */
private val ContainerStoreEntry.recorded: Path
    get() =
        when (this) {
            is ContainerStoreEntry.Admitted -> workspace.workspace
            is ContainerStoreEntry.Rejected -> directory
        }

private fun stopWorkspaceHost(
    store: ContainerStore,
    container: AdmittedContainer,
    retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>,
): WorkspaceHostStop {
    val stopped = containerFiles {
        ContainerQueryLease.whileIdle(container) {
            val beforeShutdown = RetiringHost.inspect(container)
            when (val retired = settleWorkspaceHost(container, retire(container))) {
                is Refinement.Rejected -> retired
                is Refinement.Refined ->
                    store.recordRetirement(container, beforeShutdown).also { recorded ->
                        // The stop is complete here. What the snapshot kept does not change its result.
                        if (recorded is Refinement.Refined) store.captureRetiredHostSnapshot(container)
                    }
            }
        }
    }
    val workspace = container.workspace.toString()
    return when (stopped) {
        is Refinement.Refined -> WorkspaceHostStop.Stopped(workspace)
        is Refinement.Rejected -> WorkspaceHostStop.Rejected(workspace, stopped.failure)
    }
}

private val STOP_CANCELLATIONS = setOf(ContainerFailure.CANCELLED_INTERRUPT, ContainerFailure.CANCELLED_TERMINATE)

@Serializable
internal sealed interface WorkspaceStopOutcome {
    @Serializable @SerialName("STOPPED") data class Stopped(val workspaces: List<String>) : WorkspaceStopOutcome

    /**
     * At least one attempted Host did not stop. [hosts] holds each attempted Host's outcome; a cancellation leaves the
     * Hosts after it unattempted and unlisted. [failure] is that cancellation, or else the first Host's rejection.
     */
    @Serializable
    @SerialName("INCOMPLETE")
    data class Incomplete(val failure: ContainerFailure, val hosts: List<WorkspaceHostStop>) : WorkspaceStopOutcome

    /** No Host was attempted. */
    @Serializable @SerialName("REJECTED") data class Rejected(val failure: ContainerFailure) : WorkspaceStopOutcome
}

internal fun workspaceStopOutcome(result: Refinement<List<WorkspaceHostStop>, ContainerFailure>): WorkspaceStopOutcome =
    when (result) {
        is Refinement.Rejected -> WorkspaceStopOutcome.Rejected(result.failure)
        is Refinement.Refined -> {
            val rejected = result.value.filterIsInstance<WorkspaceHostStop.Rejected>()
            if (rejected.isEmpty()) WorkspaceStopOutcome.Stopped(result.value.map { it.workspace })
            else
                WorkspaceStopOutcome.Incomplete(
                    rejected.lastOrNull { it.failure in STOP_CANCELLATIONS }?.failure ?: rejected.first().failure,
                    result.value,
                )
        }
    }

internal fun executeWorkspaceStop(
    root: Path,
    command: ManagementCommand.Stop,
    environment: Map<String, String>,
) {
    val session = OwnedChildSession()
    val result =
        when (val store = containerStore(ManagementRoot.of(root).share.workspaceStore)) {
            is Refinement.Rejected -> store
            is Refinement.Refined ->
                stopManagedWorkspaces(store.value, command.scope, Path.of("").toAbsolutePath()) {
                    shutdownContainerHost(it, environment, session)
                }
        }
    val document = workspaceStopOutcome(result)
    if (command.json) println(managementJson.encodeToString<WorkspaceStopOutcome>(document))
    else
        when (document) {
            is WorkspaceStopOutcome.Stopped -> println(workspaceStopReport(document))
            is WorkspaceStopOutcome.Incomplete -> {
                println(workspaceStopReport(document))
                System.err.println(workspaceStopFailure(document.failure, command.scope))
            }
            is WorkspaceStopOutcome.Rejected ->
                System.err.println(workspaceStopFailure(document.failure, command.scope))
        }
    when (document) {
        is WorkspaceStopOutcome.Stopped -> Unit
        is WorkspaceStopOutcome.Incomplete -> kotlin.system.exitProcess(document.failure.exit)
        is WorkspaceStopOutcome.Rejected -> kotlin.system.exitProcess(document.failure.exit)
    }
}

/** Names every stopped workspace so a broad stop shows which Hosts the next request must start again. */
internal fun workspaceStopReport(outcome: WorkspaceStopOutcome.Stopped): String = buildString {
    append("Stopped ${outcome.workspaces.size} workspace Hosts; the next semantic request may start them.")
    for (workspace in outcome.workspaces) append("\n  ").append(workspace)
}

/** Names every attempted workspace with its outcome, so the Hosts that still run are visible. */
internal fun workspaceStopReport(outcome: WorkspaceStopOutcome.Incomplete): String = buildString {
    val stopped = outcome.hosts.filterIsInstance<WorkspaceHostStop.Stopped>()
    append("Stopped ${stopped.size} of ${outcome.hosts.size} attempted workspace Hosts.")
    for (host in outcome.hosts) {
        append("\n  ")
        when (host) {
            is WorkspaceHostStop.Stopped -> append("STOPPED  ").append(host.workspace)
            is WorkspaceHostStop.Rejected -> {
                append(host.failure).append("  ").append(host.workspace)
                if (host.failure == ContainerFailure.EDIT_UNFINISHED)
                    append("\n    An edit did not finish. Run: ").append(editRestoreCommand(host.workspace))
            }
        }
    }
}

/** The next step names a cause the user can act on; it never repeats the selection that just failed. */
internal fun workspaceStopFailure(failure: ContainerFailure, scope: WorkspaceScope): String {
    val next =
        when (failure) {
            ContainerFailure.PROFILE_LOCK_UNPROVEN ->
                "status checks for a running Host. Stop also needs proof that the profile lock is stale. " +
                    "Leave the lock and endpoints in place. After any active Host exits, retry " +
                    "kast stop --workspace PATH. If it still fails, report the code and Kast version"
            ContainerFailure.SHUTDOWN_FAILED ->
                "the Host diagnostic above names the cause; retry that workspace with kast stop --workspace PATH"
            ContainerFailure.EDIT_UNFINISHED ->
                "an edit of that workspace did not finish, so its Host still runs. Run $EDIT_RESTORE_COMMAND " +
                    "--workspace PATH, then stop that workspace again"
            ContainerFailure.BUSY -> "a request is running in that workspace; retry after it finishes"
            ContainerFailure.CANCELLED_INTERRUPT,
            ContainerFailure.CANCELLED_TERMINATE -> "stop was cancelled; run it again to attempt the remaining Hosts"
            ContainerFailure.NOT_FOUND,
            ContainerFailure.INVALID_WORKSPACE ->
                when (scope) {
                    WorkspaceScope.All -> null
                    WorkspaceScope.Current,
                    is WorkspaceScope.Explicit -> "select a recorded workspace with --workspace PATH, or use --all"
                }
            ContainerFailure.INVALID_NAME,
            ContainerFailure.INVALID_ID,
            ContainerFailure.INVALID_GRADLE_HOME,
            ContainerFailure.UNSUPPORTED_PLATFORM,
            ContainerFailure.AMBIGUOUS_WORKSPACE,
            ContainerFailure.NAME_EXISTS,
            ContainerFailure.WORKSPACE_EXISTS,
            ContainerFailure.INVALID_RECORD,
            ContainerFailure.FOREIGN_STATE,
            ContainerFailure.FILESYSTEM_UNAVAILABLE,
            ContainerFailure.FENCE_REJECTED,
            ContainerFailure.LEASE_CLOSED,
            ContainerFailure.PREPARATION_WAIT_EXPIRED,
            ContainerFailure.INVALID_CONFIGURATION,
            ContainerFailure.CONFIGURATION_CONFLICT,
            ContainerFailure.BASELINE_INCOMPLETE,
            ContainerFailure.CAPACITY_EXCEEDED,
            ContainerFailure.STOPPED,
            ContainerFailure.RUNTIME_UNAVAILABLE,
            ContainerFailure.RUNTIME_MISMATCH,
            ContainerFailure.INVALID_ARCHIVE,
            ContainerFailure.DIGEST_MISMATCH,
            ContainerFailure.DOWNLOAD_FAILED,
            ContainerFailure.PREPARATION_FAILED -> null
        }
    return if (next == null) "kast: stop: $failure" else "kast: stop: $failure; $next"
}
