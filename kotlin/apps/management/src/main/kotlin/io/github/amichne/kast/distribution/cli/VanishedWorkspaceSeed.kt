package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement

/** What reclamation does with the container of a workspace whose root no longer exists. */
internal enum class VanishedWorkspaceSeed {
    /** The snapshot holds its index, declined it, or the storage can seed nothing. */
    RECLAIM,

    /** Its Host is not proven stopped, or the snapshot or the container is busy. A later request offers it again. */
    RETAIN,
}

/**
 * A copied workspace store (a development image or a CI cache) can hold a settled index whose workspace path does not
 * exist on this machine, and so does a removed Git worktree. The snapshot is the one store that later workspaces seed
 * from, so a vanished container offers its index to the snapshot once and is then reclaimed. Only a shared container
 * can contribute. A container whose storage does not match [runtime] can seed nothing.
 */
internal fun offerVanishedWorkspaceSeed(
    store: ContainerStore,
    owned: AdmittedWorkspace,
    runtime: AdmittedContainerRuntime?,
): VanishedWorkspaceSeed {
    if (owned.dependencySharing != WorkspaceDependencySharing.SHARED) return VanishedWorkspaceSeed.RECLAIM
    val donor =
        when (val generation = containerFiles { store.admitGeneration(owned) }) {
            is Refinement.Rejected -> return VanishedWorkspaceSeed.RECLAIM
            is Refinement.Refined -> generation.value
        }
    if (containerFiles { admitSettledIndex(donor, runtime ?: donor.runtime) } is Refinement.Rejected)
        return VanishedWorkspaceSeed.RECLAIM
    if (WorkspaceSeedSnapshots(store).holds(donor)) return VanishedWorkspaceSeed.RECLAIM
    val offered = ContainerQueryLease.whileIdle(donor) { Refinement.Refined(store.captureStoppedHostSnapshot(donor)) }
    return when (offered) {
        is Refinement.Rejected -> VanishedWorkspaceSeed.RETAIN
        is Refinement.Refined ->
            when (val capture = offered.value) {
                StoppedHostCapture.NotShared,
                StoppedHostCapture.NotSettled -> VanishedWorkspaceSeed.RECLAIM
                StoppedHostCapture.HostNotProvenStopped -> VanishedWorkspaceSeed.RETAIN
                is StoppedHostCapture.Offered -> vanishedSeedAfter(capture.outcome)
            }
    }
}

/** One offer settles the container. Only a contended snapshot lock leaves the decision for a later request. */
private fun vanishedSeedAfter(outcome: WorkspaceSeedSnapshotOutcome): VanishedWorkspaceSeed =
    when (outcome) {
        WorkspaceSeedSnapshotOutcome.Busy -> VanishedWorkspaceSeed.RETAIN
        WorkspaceSeedSnapshotOutcome.Captured,
        WorkspaceSeedSnapshotOutcome.Unchanged,
        WorkspaceSeedSnapshotOutcome.NotShared,
        is WorkspaceSeedSnapshotOutcome.Copied,
        is WorkspaceSeedSnapshotOutcome.Compacted,
        is WorkspaceSeedSnapshotOutcome.CopyLimit,
        WorkspaceSeedSnapshotOutcome.CaptureFailed -> VanishedWorkspaceSeed.RECLAIM
    }
