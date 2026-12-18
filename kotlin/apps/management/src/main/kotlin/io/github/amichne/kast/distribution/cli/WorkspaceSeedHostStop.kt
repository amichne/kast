package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostIndexProgress
import io.github.amichne.kast.protocol.contract.HostModelActivity
import io.github.amichne.kast.protocol.contract.HostPreparationProgress
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** A progress record nominates a Host. The lifecycle client must verify the exact live process before any request. */
class WorkspaceSeedTarget
internal constructor(
    internal val container: AdmittedContainer,
    progress: HostProgressRecord,
) {
    val runtime = container.runtime.home
    val state = container.state
    val home = container.home
    val workspace = container.workspace
    val pid = progress.hostPid
    val hostLifetime = progress.hostLifetime
}

/** Only a confirmed exit can lead to a transfer. An ambiguous reply precludes stopping a second Host. */
@Serializable
enum class WorkspaceSeedStop {
    DECLINED,
    UNCONFIRMED,
    EXITED,
}

@Serializable
private data class WorkspaceSeedStopProgress(
    val donor: String,
    val outcome: WorkspaceSeedStop,
    val event: String = "kast_workspace_seed_stop",
)

/** Avoid even asking unrelated workspaces, preparing Hosts, or a different installed runtime to stop. */
internal fun ContainerStore.idleSeedHost(
    owned: AdmittedWorkspace,
    runtime: AdmittedContainerRuntime,
    recipient: WorkspaceSeedIdentity,
): WorkspaceSeedTarget? {
    if (owned.dependencySharing != WorkspaceDependencySharing.SHARED) return null
    if (!Files.notExists(containers.resolve(".removing-${owned.id.text}.json"), NOFOLLOW_LINKS)) return null
    val admitted = admitGeneration(owned, runtime)
    if (admitted !is Refinement.Refined) return null
    val donor = admitted.value
    if (ideStopped(donor)) return null
    val progress = containerFiles {
        readContainerRecord<HostProgressRecord>(donor.state.resolve(HostProgressRecord.FILE_NAME))
    }
    if (progress !is Refinement.Refined || !progress.value.mayOfferIndex()) return null
    if (!recipient.matchesIdleDonor(donor.workspace)) return null
    return WorkspaceSeedTarget(donor, progress.value)
}

private fun HostProgressRecord.mayOfferIndex(): Boolean {
    if (schemaVersion != HostProgressRecord.SCHEMA_VERSION || hostPid <= 0) return false
    return preparation == HostPreparationProgress.Ready &&
        model == HostModelActivity.IDLE &&
        index == HostIndexProgress.Smart
}

/**
 * The caller holds the exclusive query lease through the stop and transfer. Verify the same generation and Host
 * lifetime, then require the ordinary settled-storage checks just as for a workspace that was already stopped.
 */
internal fun ContainerStore.stopIdleSeedHost(
    host: WorkspaceSeedTarget,
    recipient: WorkspaceSeedIdentity,
    probe: WorkspaceSeedHostProbe,
): WorkspaceSeedStop {
    val donor = host.container
    val current = idleSeedHost(donor.owned, donor.runtime, recipient) ?: return WorkspaceSeedStop.DECLINED
    if (current.state != host.state || current.hostLifetime != host.hostLifetime || current.pid != host.pid)
        return WorkspaceSeedStop.DECLINED
    val before = RetiringHost.inspect(donor)
    val outcome = probe.stopIfIdle(current)
    System.err.println(containerJson.encodeToString(WorkspaceSeedStopProgress(donor.id.text, outcome)))
    if (outcome != WorkspaceSeedStop.EXITED) return outcome
    if (
        !ideStopped(donor) ||
            probe.inspect(host.runtime, host.state, host.home) != WorkspaceSeedEndpoint.HOST_UNAVAILABLE
    )
        return WorkspaceSeedStop.UNCONFIRMED
    if (recordRetirement(donor, before) is Refinement.Rejected) return WorkspaceSeedStop.UNCONFIRMED
    val exit = readContainerRecord<HostExitRecord>(HostExitRecord.path(host.state))
    if (exit !is Refinement.Refined || exit.value.hostLifetime != host.hostLifetime)
        return WorkspaceSeedStop.UNCONFIRMED
    return WorkspaceSeedStop.EXITED
}
