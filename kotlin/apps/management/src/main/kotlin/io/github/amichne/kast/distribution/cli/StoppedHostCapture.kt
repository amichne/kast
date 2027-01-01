package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/** Why a stopped Host's index storage did or did not reach the snapshot. */
internal sealed interface StoppedHostCapture {
    /** A private workspace never contributes to the snapshot. */
    data object NotShared : StoppedHostCapture

    /** The last Host saved no settled index under this runtime, so the storage can seed nothing. */
    data object NotSettled : StoppedHostCapture

    /** The IDE lock or the endpoint does not prove that the Host stopped. Capture can run later. */
    data object HostNotProvenStopped : StoppedHostCapture

    /** The snapshot decided with this storage. [outcome] says what it kept. */
    data class Offered(val outcome: WorkspaceSeedSnapshotOutcome) : StoppedHostCapture
}

/**
 * Before a stopped Host restarts, its index storage refreshes the snapshot for later workspaces. The caller holds the
 * container's preparation lock, so no Host can start while the storage is cloned.
 */
internal fun captureStoppedHostSnapshot(
    store: ContainerStore,
    container: AdmittedContainer,
    probe: WorkspaceSeedHostProbe,
    clone: (Path, Path) -> WorkspaceSeedClone,
): StoppedHostCapture =
    captureIndexStorage(store, container, clone) {
        probe.inspect(container.runtime.home, container.state, container.home)
    }

/**
 * After an explicit stop, the index storage refreshes the snapshot at once, so the next start does not wait for a copy
 * of up to a gigabyte. The caller holds the container's exclusive lease, and the recorded retirement proves that the
 * endpoint is gone. A lock that a lost Host left still prevents the capture.
 */
internal fun captureRetiredHostSnapshot(
    store: ContainerStore,
    container: AdmittedContainer,
    clone: (Path, Path) -> WorkspaceSeedClone,
): StoppedHostCapture =
    captureIndexStorage(store, container, clone) {
        when (containerFiles { admitContainerRetirement(container) }) {
            is Refinement.Rejected -> WorkspaceSeedEndpoint.UNPROVEN
            is Refinement.Refined -> WorkspaceSeedEndpoint.HOST_UNAVAILABLE
        }
    }

private fun captureIndexStorage(
    store: ContainerStore,
    container: AdmittedContainer,
    clone: (Path, Path) -> WorkspaceSeedClone,
    endpoint: () -> WorkspaceSeedEndpoint,
): StoppedHostCapture {
    if (container.owned.dependencySharing != WorkspaceDependencySharing.SHARED) return StoppedHostCapture.NotShared
    if (containerFiles { admitSeedStorage(container, container.runtime) } is Refinement.Rejected)
        return StoppedHostCapture.NotSettled
    if (!ideStopped(container)) return StoppedHostCapture.HostNotProvenStopped
    return when (endpoint()) {
        WorkspaceSeedEndpoint.UNPROVEN -> StoppedHostCapture.HostNotProvenStopped
        WorkspaceSeedEndpoint.HOST_UNAVAILABLE ->
            StoppedHostCapture.Offered(WorkspaceSeedSnapshots(store).capture(container, clone))
    }
}
