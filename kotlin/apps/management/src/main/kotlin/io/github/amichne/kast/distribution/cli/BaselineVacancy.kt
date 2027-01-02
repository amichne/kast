package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BASELINE_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.baseline.BaselineRetirement
import io.github.amichne.kast.distribution.contract.baseline.BaselineRetirementOutcome
import io.github.amichne.kast.distribution.contract.baseline.BaselineUser
import io.github.amichne.kast.distribution.contract.baseline.BaselineUserKind
import io.github.amichne.kast.distribution.contract.baseline.BaselineVacancy
import io.github.amichne.kast.evidence.sqlite.UnfinishedEditInspection
import io.github.amichne.kast.evidence.sqlite.inspectUnfinishedEdits
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import java.time.Duration

/** What a request about the users of a Gradle home may do. */
internal enum class VacancyMode {
    /** Name each process that a replacement cannot stop. */
    CHECK,

    /** Stop the idle processes of this checkout first. */
    STOP,
}

/** Whose processes prevent a replacement. */
internal enum class VacancyScope {
    /** Only the saved index and the workspace of this checkout change. */
    WORKSPACE,

    /** Files of the Gradle home move, and every project that uses it can have them open. */
    GRADLE_HOME,
}

/** Whose idle Gradle daemons end, so that files of the Gradle home can move. */
private enum class EndedDaemons {
    OF_THIS_CHECKOUT,

    /** An idle daemon serves nobody, and it can hold files that an interrupted replacement already moved. */
    OF_EACH_PROJECT,
}

internal typealias HostShutdown = (AdmittedContainer) -> Refinement<Unit, ContainerFailure>

/**
 * The processes that use the Gradle home of one checkout. A replacement may stop the idle Host and the idle Gradle
 * daemons of its own checkout. It names every other one: a process of another project, one that is busy, and one whose
 * state Kast cannot prove.
 */
internal class BaselineTenants(
    private val store: ContainerStore,
    private val root: Path,
    private val gradleHome: Path,
    private val shutdown: HostShutdown,
) {
    fun remaining(mode: VacancyMode, scope: VacancyScope): Refinement<List<BaselineUser>, ContainerFailure> =
        containerFiles {
            when (scope) {
                VacancyScope.WORKSPACE -> Refinement.Refined(ownHost(mode))
                VacancyScope.GRADLE_HOME ->
                    when (val entries = store.enumerate()) {
                        is Refinement.Rejected -> entries
                        // A Host starts daemons, so the Hosts come first.
                        is Refinement.Refined ->
                            Refinement.Refined(
                                ownHost(mode) +
                                    entries.value.flatMap(::otherHost) +
                                    daemons(mode, EndedDaemons.OF_THIS_CHECKOUT)
                            )
                    }
            }
        }

    /**
     * Who prevents the end of an interrupted replacement. Its files are between two states, so an idle process must not
     * hold it: this stops the idle Host of the checkout and each idle Gradle daemon. It names a busy one and each Host
     * of another project. The workspace of the checkout can be removed in part, which its own removal completes.
     */
    fun occupants(): Refinement<List<BaselineUser>, ContainerFailure> = containerFiles {
        when (val entries = store.enumerate()) {
            is Refinement.Rejected -> entries
            is Refinement.Refined ->
                Refinement.Refined(
                    hostInChange() +
                        entries.value.flatMap(::otherHost) +
                        daemons(VacancyMode.STOP, EndedDaemons.OF_EACH_PROJECT)
                )
        }
    }

    /** Another checkout can end the change of one that is gone. Its Host can use another Gradle home. */
    private fun hostInChange(): List<BaselineUser> =
        when (val container = ownGeneration()) {
            is Refinement.Rejected -> emptyList()
            is Refinement.Refined ->
                if (container.value.gradleHome != gradleHome) emptyList() else busy(root, stopOwnHost(container.value))
        }

    /** Each part finds its own completed result, so an interrupted request can run again. */
    fun retireOwnWorkspace(seeds: String): Refinement<Unit, ContainerFailure> {
        val stopped =
            when (val container = ownGeneration()) {
                is Refinement.Refined -> stopOwnHost(container.value)
                is Refinement.Rejected ->
                    if (container.failure == ContainerFailure.NOT_FOUND) Refinement.Refined(Unit) else container
            }
        if (stopped is Refinement.Rejected) return stopped
        val reclaimed = reclaimReplacedWorkspace(store, root)
        if (reclaimed is Refinement.Rejected) return reclaimed
        return WorkspaceSeedSnapshots(store).forget(seeds, ContainerId.forWorkspace(root))
    }

    /** Stops the Host of this checkout without a copy of its index, because the next workspace takes the new one. */
    private fun stopOwnHost(container: AdmittedContainer): Refinement<Unit, ContainerFailure> =
        ContainerQueryLease.whileIdle(container) {
            if (ideStopped(container) && admitContainerRetirement(container) is Refinement.Refined)
                Refinement.Refined(Unit)
            else {
                val beforeShutdown = RetiringHost.inspect(container)
                when (val retired = settleWorkspaceHost(container, shutdown(container))) {
                    is Refinement.Rejected -> retired
                    is Refinement.Refined -> store.recordRetirement(container, beforeShutdown)
                }
            }
        }

    private fun ownHost(mode: VacancyMode): List<BaselineUser> =
        when (val container = ownGeneration()) {
            is Refinement.Rejected ->
                if (container.failure == ContainerFailure.NOT_FOUND) emptyList() else host(root, container.failure.name)
            is Refinement.Refined ->
                when (val edits = inspectUnfinishedEdits(container.value.home.resolve(".kast"), root)) {
                    is UnfinishedEditInspection.Rejected -> host(root, edits.failure.name)
                    is UnfinishedEditInspection.Listed ->
                        if (edits.edits.isEmpty()) idleOwnHost(container.value, mode)
                        else host(root, ContainerFailure.EDIT_UNFINISHED.name)
                }
        }

    private fun idleOwnHost(container: AdmittedContainer, mode: VacancyMode): List<BaselineUser> =
        when (mode) {
            VacancyMode.CHECK -> busy(root, ContainerQueryLease.whileIdle(container) { Refinement.Refined(Unit) })
            VacancyMode.STOP ->
                when (val stopped = stopOwnHost(container)) {
                    is Refinement.Rejected -> busy(root, stopped)
                    is Refinement.Refined -> unremovable(container.owned)
                }
        }

    /** The workspace is removed only after the first change, so what would prevent its removal must appear now. */
    private fun unremovable(workspace: AdmittedWorkspace): List<BaselineUser> =
        when (val removable = admitReplacedWorkspace(store, workspace)) {
            is Refinement.Refined -> emptyList()
            is Refinement.Rejected ->
                when (val obstacle = removable.failure) {
                    is ReplacedWorkspaceObstacle.Store -> host(root, obstacle.failure.name)
                    is ReplacedWorkspaceObstacle.UserState -> host(root, obstacle.failure.name)
                }
        }

    private fun ownGeneration(): Refinement<AdmittedContainer, ContainerFailure> =
        when (val owned = store.workspace(root)) {
            is Refinement.Rejected -> owned
            is Refinement.Refined -> store.admitGeneration(owned.value)
        }

    private fun otherHost(entry: ContainerStoreEntry): List<BaselineUser> =
        when (entry) {
            is ContainerStoreEntry.Rejected -> host(entry.directory, entry.failure.name)
            is ContainerStoreEntry.Admitted -> {
                val owned = entry.workspace
                if (owned.workspace == root || owned.gradleHome != gradleHome) emptyList()
                else
                    when (val container = containerFiles { store.admitGeneration(owned) }) {
                        is Refinement.Rejected -> host(owned.workspace, container.failure.name)
                        is Refinement.Refined -> otherGeneration(container.value)
                    }
            }
        }

    private fun otherGeneration(container: AdmittedContainer): List<BaselineUser> {
        val running = readWorkspaceApplicationHost(container).observation.value
        return if (running == null)
            busy(container.workspace, ContainerQueryLease.whileIdle(container) { hostEnded(container) })
        else host(container.workspace, "process ${running.runtimeIdentity.pid}")
    }

    private fun busy(project: Path, idle: Refinement<Unit, ContainerFailure>): List<BaselineUser> =
        when (idle) {
            is Refinement.Refined -> emptyList()
            is Refinement.Rejected -> host(project, idle.failure.name)
        }

    private fun host(project: Path, detail: String) =
        listOf(BaselineUser(BaselineUserKind.HOST, project.toString(), detail))

    private fun daemons(mode: VacancyMode, ended: EndedDaemons): List<BaselineUser> =
        GradleDaemon.of(gradleHome)
            .flatMap { daemon ->
                val directory =
                    when (val build = daemon.build) {
                        is GradleDaemonBuild.Served -> build.directory
                        GradleDaemonBuild.None -> ""
                    }
                val stops =
                    daemon.activity == GradleDaemonActivity.IDLE &&
                        when (ended) {
                            EndedDaemons.OF_THIS_CHECKOUT -> ours(directory)
                            EndedDaemons.OF_EACH_PROJECT -> true
                        }
                when {
                    stops && mode == VacancyMode.CHECK -> emptyList()
                    stops && daemon.stopped(DAEMON_EXIT) -> emptyList()
                    else ->
                        listOf(
                            BaselineUser(
                                BaselineUserKind.GRADLE_DAEMON,
                                directory,
                                "process ${daemon.pid}, ${daemon.activity.text}",
                            )
                        )
                }
            }
            .toList()

    private fun ours(directory: String): Boolean =
        when (val path = absoluteNormalPath(directory)) {
            is Refinement.Rejected -> false
            is Refinement.Refined ->
                when (val project = indexWorkspaceRoot(IndexWorkspace.Explicit(path.value))) {
                    is Refinement.Rejected -> false
                    is Refinement.Refined -> project.value.path == root
                }
        }

    private companion object {
        val DAEMON_EXIT: Duration = Duration.ofSeconds(20)
    }
}

/** Names who prevents a replacement now. An unreadable store prevents it also, and no process can be named then. */
internal fun BaselineInstallation.vacate(request: BaselineRequest.Vacate, shutdown: HostShutdown): BaselineVacancy =
    vacancy(tenants(shutdown).remaining(request.mode, request.scope))

/** Names who prevents the end of an interrupted replacement in the Gradle home that it changes. */
internal fun BaselineInstallation.occupants(shutdown: HostShutdown): BaselineVacancy =
    vacancy(tenants(shutdown).occupants())

private fun vacancy(users: Refinement<List<BaselineUser>, ContainerFailure>): BaselineVacancy =
    when (users) {
        is Refinement.Rejected -> throw ManagementRejected("baseline", users.failure.name)
        is Refinement.Refined -> BaselineVacancy(BASELINE_SCHEMA_VERSION, users.value)
    }

/**
 * Removes the workspace of this checkout and the indexes that its Hosts saved, so that the next one starts from the
 * imported index. The baseline journal prevents a new workspace until the change is complete.
 */
internal fun BaselineInstallation.retire(shutdown: HostShutdown): BaselineRetirement =
    retirement(
        tenants(shutdown).retireOwnWorkspace(WorkspaceSeedSnapshots.snapshotKey(target.storage, target.gradleHome))
    )

/** Removes the saved index that an undone replacement imported. One that another workspace saved stays. */
internal fun BaselineInstallation.discard(): BaselineRetirement {
    val snapshots = WorkspaceSeedSnapshots(store)
    val key = WorkspaceSeedSnapshots.snapshotKey(target.storage, target.gradleHome)
    return when (val kept = snapshots.setAside(key)) {
        is Refinement.Rejected -> retirement(kept)
        is Refinement.Refined -> retirement(snapshots.discardShared(key))
    }
}

private fun BaselineInstallation.tenants(shutdown: HostShutdown) =
    BaselineTenants(store = store, root = root, gradleHome = target.gradleHome, shutdown = shutdown)

private fun retirement(outcome: Refinement<Unit, ContainerFailure>): BaselineRetirement =
    when (outcome) {
        is Refinement.Refined -> BaselineRetirement(BASELINE_SCHEMA_VERSION, BaselineRetirementOutcome.RETIRED, "")
        is Refinement.Rejected ->
            BaselineRetirement(BASELINE_SCHEMA_VERSION, BaselineRetirementOutcome.BUSY, outcome.failure.name)
    }

/**
 * Whether no Host uses [container]. A Host that ended without a stop leaves its IDE lock, as on a saved disk. Then only
 * the proof of [settleWorkspaceHost] shows its end.
 */
internal fun hostEnded(container: AdmittedContainer): Refinement<Unit, ContainerFailure> =
    if (ideStopped(container)) Refinement.Refined(Unit)
    else settleWorkspaceHost(container, Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)) { _, _ -> }
