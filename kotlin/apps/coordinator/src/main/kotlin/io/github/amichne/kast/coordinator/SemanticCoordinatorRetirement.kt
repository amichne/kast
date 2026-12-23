package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.CoordinatorControlRoute
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamConnectionAdmission
import io.github.amichne.kast.coordinator.runtime.connectCodexUnixWebSocket
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class SemanticCoordinatorRetirement {
    ABSENT,
    EXITED,
    UNFENCED,
    OWNERSHIP_UNPROVEN,
    SHUTDOWN_UNOBSERVED,
    EXIT_UNOBSERVED,
}

/** The caller owns the installation transition. This holds the exact peer through the retirement exchange. */
suspend fun retireFencedSemanticCoordinator(installation: Path, home: Path): SemanticCoordinatorRetirement {
    if (InstallationLifecycleFence.observe(installation) != InstallationLifecycleStartAdmission.TRANSITION_IN_PROGRESS)
        return SemanticCoordinatorRetirement.UNFENCED
    val executable = controlRuntimeExecutable()
    // An earlier release published its readiness under a Codex-home key; that coordinator retires the same way.
    // Both records share one socket, so it is judged against the records that exist: an absent record beside a
    // recorded socket is not evidence of a foreign owner. With no record at all, the socket alone is judged.
    val readinessPaths =
        listOf(
            InstalledSemanticCoordinator.readinessPath(installation),
            InstalledSemanticCoordinator.legacyReadinessPath(installation, home),
        )
    val outcomes =
        readinessPaths
            .filterNot { Files.notExists(it, LinkOption.NOFOLLOW_LINKS) }
            .ifEmpty { readinessPaths.take(1) }
            .map { readiness -> retireAt(installation, readiness, executable) }
    outcomes
        .firstOrNull { !it.settled() }
        ?.let {
            return it
        }
    val retired =
        if (SemanticCoordinatorRetirement.EXITED in outcomes) SemanticCoordinatorRetirement.EXITED
        else SemanticCoordinatorRetirement.ABSENT
    return runInterruptible(Dispatchers.IO) {
        if (CoordinatorServiceStartLock.removeRetiredSemanticState(installation, home)) retired
        else SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN
    }
}

private suspend fun retireAt(installation: Path, readiness: Path, executable: Path): SemanticCoordinatorRetirement =
    when (val state = SemanticPublicationState.inspectOwned(installation, readiness, executable)) {
        SemanticPublicationState.Missing -> SemanticCoordinatorRetirement.ABSENT
        is SemanticPublicationState.Stale -> SemanticCoordinatorRetirement.EXITED
        is SemanticPublicationState.Published -> retirePublished(installation, state.publication)
        is SemanticPublicationState.Starting,
        is SemanticPublicationState.Rejected -> SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN
    }

/** Whether the coordinator at one readiness record no longer runs. */
private fun SemanticCoordinatorRetirement.settled(): Boolean =
    when (this) {
        SemanticCoordinatorRetirement.ABSENT,
        SemanticCoordinatorRetirement.EXITED -> true
        SemanticCoordinatorRetirement.UNFENCED,
        SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN,
        SemanticCoordinatorRetirement.SHUTDOWN_UNOBSERVED,
        SemanticCoordinatorRetirement.EXIT_UNOBSERVED -> false
    }

private suspend fun retirePublished(
    installation: Path,
    publication: SemanticPublication,
): SemanticCoordinatorRetirement {
    if (!publication.current()) return SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN
    val acknowledged =
        withTimeoutOrNull(CoordinatorOperationalLimits.managementExchange.value) {
            val connection =
                when (
                    val selected =
                        connectCodexUnixWebSocket(
                            publication.socket.path,
                            DaemonManagementProtocol.maximumBytes,
                            CoordinatorOperationalLimits.managementExchange.value,
                            CoordinatorControlRoute.MANAGEMENT,
                        )
                ) {
                    is CoordinatorUpstreamConnectionAdmission.Connected -> selected.connection
                    CoordinatorUpstreamConnectionAdmission.Rejected -> return@withTimeoutOrNull false
                }
            try {
                if (
                    InstallationLifecycleFence.observe(installation) !=
                        InstallationLifecycleStartAdmission.TRANSITION_IN_PROGRESS || !publication.current()
                )
                    return@withTimeoutOrNull false
                val reply = exchangeDaemonManagement(connection, DaemonManagementRequest.Retire(publication.generation))
                val accepted = (reply as? Refinement.Refined)?.value as? DaemonManagementResponse.Retiring
                accepted?.target?.serviceGeneration == publication.generation
            } finally {
                withContext(NonCancellable) { connection.close() }
            }
        }
    if (acknowledged != true) return SemanticCoordinatorRetirement.SHUTDOWN_UNOBSERVED
    return awaitExit(publication.peer)
}

private suspend fun awaitExit(peer: SemanticCoordinatorPeer): SemanticCoordinatorRetirement =
    withTimeoutOrNull(CoordinatorOperationalLimits.serviceRetirement.value) {
        while (peer.incarnation() == SemanticPeerIncarnation.LIVE) delay(CoordinatorOperationalLimits.servicePoll.value)
        if (peer.incarnation() == SemanticPeerIncarnation.EXITED) SemanticCoordinatorRetirement.EXITED
        else SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN
    } ?: SemanticCoordinatorRetirement.EXIT_UNOBSERVED
