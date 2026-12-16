package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitIndexState
import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** Endpoint observation alone proves neither process exit nor flushed storage. */
enum class WorkspaceSeedEndpoint {
    HOST_UNAVAILABLE,
    UNPROVEN,
}

/** The CLI supplies its existing lifecycle transport; distribution owns donor selection and the lease. */
fun interface WorkspaceSeedHostProbe {
    fun inspect(runtime: Path, state: Path, home: Path): WorkspaceSeedEndpoint
}

internal fun seedWorkspace(
    store: ContainerStore,
    staged: StagedContainerCreation,
    probe: WorkspaceSeedHostProbe,
    clone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone = ::cloneWorkspaceSystem,
): Refinement<Unit, ContainerFailure> = containerFiles {
    val result =
        when (staged.creation.dependencySharing) {
            WorkspaceDependencySharing.PRIVATE -> WorkspaceSeedResult.NotRequested
            WorkspaceDependencySharing.SHARED -> selectWorkspaceSeed(store, staged, probe, clone)
        }
    recordWorkspaceSeed(staged.staging, result)
}

/**
 * A rebuilt generation starts from the index and project storage of its own retired one, under any sharing policy, so
 * it keeps the imported Gradle model when its inputs still match. Retirement proves that the exact Host stopped, and
 * the preparation lock excludes another reader. The snapshot for other workspaces keeps index storage only.
 */
internal fun seedGeneration(
    store: ContainerStore,
    previous: AdmittedContainer,
    runtime: AdmittedContainerRuntime,
    staging: Path,
    clone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone,
): Refinement<Unit, ContainerFailure> = containerFiles {
    val donor = containerFiles { admitSeedStorage(previous, runtime) }
    val result =
        when (donor) {
            is Refinement.Rejected -> WorkspaceSeedResult.NoEligibleDonor
            is Refinement.Refined ->
                if (ideStopped(previous))
                    cloneSeed(previous, staging, WorkspaceSeedScope.WORKSPACE, WorkspaceSeedAffinity.SAME_WORKSPACE) {
                            source,
                            destination ->
                            clone(source, destination, WorkspaceSeedScope.WORKSPACE)
                        }
                        .also {
                            WorkspaceSeedSnapshots(store).capture(previous) { source, destination ->
                                clone(source, destination, WorkspaceSeedScope.INDEX)
                            }
                        }
                else WorkspaceSeedResult.NoEligibleDonor
        }
    recordWorkspaceSeed(staging, result)
}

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
): StoppedHostCapture {
    if (container.owned.dependencySharing != WorkspaceDependencySharing.SHARED) return StoppedHostCapture.NotShared
    if (containerFiles { admitSeedStorage(container, container.runtime) } is Refinement.Rejected)
        return StoppedHostCapture.NotSettled
    if (!ideStopped(container)) return StoppedHostCapture.HostNotProvenStopped
    if (
        probe.inspect(container.runtime.home, container.state, container.home) != WorkspaceSeedEndpoint.HOST_UNAVAILABLE
    )
        return StoppedHostCapture.HostNotProvenStopped
    return StoppedHostCapture.Offered(WorkspaceSeedSnapshots(store).capture(container, clone))
}

private fun recordWorkspaceSeed(staging: Path, result: WorkspaceSeedResult): Refinement<Unit, ContainerFailure> {
    when (result) {
        is WorkspaceSeedResult.CloneFailed -> {
            val cleanup = containerFiles { discardWorkspaceSeed(staging.resolve("state/system")) }
            when (cleanup) {
                is Refinement.Rejected -> {
                    System.err.println(
                        containerJson.encodeToString(
                            WorkspaceSeedProgress(WorkspaceSeedResult.CleanupRejected(cleanup.failure))
                        )
                    )
                    return cleanup
                }
                is Refinement.Refined -> Unit
            }
        }
        is WorkspaceSeedResult.Seeded,
        is WorkspaceSeedResult.SnapshotSeeded,
        WorkspaceSeedResult.NotRequested,
        WorkspaceSeedResult.NoEligibleDonor,
        WorkspaceSeedResult.DonorsBusy,
        is WorkspaceSeedResult.SelectionRejected,
        is WorkspaceSeedResult.CleanupRejected -> Unit
    }
    // Persist only after successful cleanup. A partial clone can never reach publication.
    writeContainerRecord(staging.resolve("state/workspace-seed.json"), WorkspaceSeedRecord(result))
    System.err.println(containerJson.encodeToString(WorkspaceSeedProgress(result)))
    return Refinement.Refined(Unit)
}

@Serializable
internal sealed interface WorkspaceSeedResult {
    @Serializable @SerialName("NOT_REQUESTED") data object NotRequested : WorkspaceSeedResult

    /** [affinity] is the rank that chose the donor: how much of its work this workspace reuses. */
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    @SerialName("SEEDED")
    data class Seeded(
        val donor: String,
        val transfer: WorkspaceSeedTransfer,
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        val affinity: WorkspaceSeedAffinity = WorkspaceSeedAffinity.UNRECORDED,
    ) : WorkspaceSeedResult

    /**
     * The snapshot supplied the storage. A prepared snapshot for this exact checkout takes precedence over a stopped
     * donor that can supply only indexes.
     */
    @Serializable
    @SerialName("SNAPSHOT_SEEDED")
    data class SnapshotSeeded(val donor: String, val transfer: WorkspaceSeedTransfer) : WorkspaceSeedResult

    @Serializable @SerialName("NO_ELIGIBLE_DONOR") data object NoEligibleDonor : WorkspaceSeedResult

    @Serializable @SerialName("DONORS_BUSY") data object DonorsBusy : WorkspaceSeedResult

    @Serializable
    @SerialName("CLONE_FAILED")
    data class CloneFailed(val stage: WorkspaceSeedCloneStage) : WorkspaceSeedResult

    @Serializable
    @SerialName("SELECTION_REJECTED")
    data class SelectionRejected(val failure: ContainerFailure) : WorkspaceSeedResult

    @Serializable
    @SerialName("CLEANUP_REJECTED")
    data class CleanupRejected(val failure: ContainerFailure) : WorkspaceSeedResult
}

/** How a recipient received its storage. A copy holds its own disk blocks; a clone shares the donor's. */
@Serializable
internal sealed interface WorkspaceSeedTransfer {
    @Serializable @SerialName("CLONED") data object Cloned : WorkspaceSeedTransfer

    /** The filesystem could not clone for `cause`, so the storage was copied byte for byte. */
    @Serializable
    @SerialName("COPIED")
    data class Copied(val cause: WorkspaceSeedCloneUnsupported) : WorkspaceSeedTransfer
}

/**
 * Gives an unpublished recipient the seed storage at [source]. A filesystem that cannot clone gets a byte copy after
 * the partial clone is discarded. The separate, optional snapshot copy limit never restricts a recipient.
 */
internal fun transferSeed(
    source: Path,
    destination: Path,
    scope: WorkspaceSeedScope,
    clone: (Path, Path) -> WorkspaceSeedClone,
    seeded: (WorkspaceSeedTransfer) -> WorkspaceSeedResult,
): WorkspaceSeedResult =
    when (val cloned = clone(source, destination)) {
        WorkspaceSeedClone.Completed -> seeded(WorkspaceSeedTransfer.Cloned)
        is WorkspaceSeedClone.Failed -> WorkspaceSeedResult.CloneFailed(cloned.stage)
        is WorkspaceSeedClone.Unsupported ->
            when (val discarded = containerFiles { discardWorkspaceSeed(destination) }) {
                is Refinement.Rejected -> WorkspaceSeedResult.CleanupRejected(discarded.failure)
                is Refinement.Refined ->
                    when (val copied = copyWorkspaceSystem(source, destination, scope)) {
                        is Refinement.Rejected -> WorkspaceSeedResult.CloneFailed(copied.failure)
                        is Refinement.Refined -> seeded(WorkspaceSeedTransfer.Copied(cloned.cause))
                    }
            }
    }

@Serializable
internal data class WorkspaceSeedRecord(val result: WorkspaceSeedResult, @Required val schemaVersion: Int = 1)

@Serializable
private data class WorkspaceSeedProgress(val result: WorkspaceSeedResult, val event: String = "kast_workspace_seed")

private class WorkspaceSeedCandidate(val container: AdmittedContainer, val modified: FileTime)

/** A candidate with the rank that orders it: the work it saves first, then the newest exit record. */
private class RankedSeedCandidate(val candidate: WorkspaceSeedCandidate, val affinity: WorkspaceSeedAffinity)

private fun selectWorkspaceSeed(
    store: ContainerStore,
    staged: StagedContainerCreation,
    probe: WorkspaceSeedHostProbe,
    clone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone,
): WorkspaceSeedResult {
    val entries =
        when (val read = store.enumerate()) {
            is Refinement.Rejected -> return WorkspaceSeedResult.SelectionRejected(read.failure)
            is Refinement.Refined -> read.value
        }
    val compatible =
        entries
            .filterIsInstance<ContainerStoreEntry.Admitted>()
            .map { it.workspace }
            .filter { it.gradleHome == staged.creation.gradleHome }
    val candidates =
        rankSeedCandidates(
            seedCandidates(store, compatible, staged.container.runtime),
            WorkspaceSeedIdentity.of(staged.creation.workspace),
        )
    val snapshots = WorkspaceSeedSnapshots(store)
    if (candidates.isNotEmpty())
        snapshots.seed(staged, clone, projectOnly = true)?.let {
            return it
        }
    val indexClone = clone.scoped(WorkspaceSeedScope.INDEX)
    var busy = false
    for (ranked in candidates) {
        val selected =
            ContainerQueryLease.whileIdle(ranked.candidate.container) {
                containerFiles {
                    seedFromStoppedDonor(
                        store,
                        ranked.candidate.container.owned,
                        staged,
                        probe,
                        indexClone,
                        ranked.affinity,
                    )
                }
            }
        when (selected) {
            is Refinement.Refined -> if (selected.value != WorkspaceSeedResult.NoEligibleDonor) return selected.value
            is Refinement.Rejected -> busy = busy || selected.failure == ContainerFailure.BUSY
        }
    }
    return snapshots.seed(staged, clone)
        ?: if (busy) WorkspaceSeedResult.DonorsBusy else WorkspaceSeedResult.NoEligibleDonor
}

private fun seedCandidates(
    store: ContainerStore,
    compatible: List<AdmittedWorkspace>,
    runtime: AdmittedContainerRuntime,
): List<WorkspaceSeedCandidate> = buildList {
    for (owned in compatible) {
        when (val read = containerFiles { seedCandidate(store, owned, runtime) }) {
            is Refinement.Rejected -> Unit
            is Refinement.Refined -> add(read.value)
        }
    }
}

/**
 * Orders donors by the work each saves the recipient, then by the newest exit record and the container id. Each donor's
 * checkout is read once; a checkout that is gone or unreadable ranks as [WorkspaceSeedAffinity.COMPATIBLE].
 */
private fun rankSeedCandidates(
    candidates: List<WorkspaceSeedCandidate>,
    recipient: WorkspaceSeedIdentity,
): List<RankedSeedCandidate> =
    candidates
        .map { RankedSeedCandidate(it, recipient.affinity(WorkspaceSeedIdentity.of(it.container.workspace))) }
        .sortedWith(
            compareBy<RankedSeedCandidate> { it.affinity.ordinal }
                .thenByDescending { it.candidate.modified }
                .thenBy { it.candidate.container.id.text }
        )

private fun seedFromStoppedDonor(
    store: ContainerStore,
    owned: AdmittedWorkspace,
    staged: StagedContainerCreation,
    probe: WorkspaceSeedHostProbe,
    clone: (Path, Path) -> WorkspaceSeedClone,
    affinity: WorkspaceSeedAffinity,
): Refinement<WorkspaceSeedResult, ContainerFailure> {
    // Lease acquisition re-admits durable ownership; re-read the generation and exit record too.
    val donor =
        when (val current = seedCandidate(store, owned, staged.container.runtime)) {
            is Refinement.Rejected -> return current
            is Refinement.Refined -> current.value.container
        }
    if (
        !ideStopped(donor) ||
            probe.inspect(donor.runtime.home, donor.state, donor.home) != WorkspaceSeedEndpoint.HOST_UNAVAILABLE
    )
        return Refinement.Refined(WorkspaceSeedResult.NoEligibleDonor)
    val seeded = cloneSeed(donor, staged.staging, WorkspaceSeedScope.INDEX, affinity, clone)
    WorkspaceSeedSnapshots(store).capture(donor, clone)
    return Refinement.Refined(seeded)
}

private fun cloneSeed(
    donor: AdmittedContainer,
    staging: Path,
    scope: WorkspaceSeedScope,
    affinity: WorkspaceSeedAffinity,
    clone: (Path, Path) -> WorkspaceSeedClone,
): WorkspaceSeedResult =
    transferSeed(donor.state.resolve("system"), staging.resolve("state/system"), scope, clone) {
        WorkspaceSeedResult.Seeded(donor.id.text, it, affinity)
    }

/** The IDE removes its configuration lock after it flushes its storage. An unknown layout proves nothing. */
internal fun ideStopped(donor: AdmittedContainer): Boolean =
    when (val launch = SelectedIdeInstallation.resolve(donor.runtime.home)) {
        is SelectedIdeLaunch.Unavailable -> false
        is SelectedIdeLaunch.Resolved ->
            when (val plugins = SelectedIdeInstallation.pluginRoot(launch, donor.home)) {
                is Refinement.Rejected -> false
                is Refinement.Refined -> Files.notExists(plugins.value.value.parent.resolve(".lock"), NOFOLLOW_LINKS)
            }
    }

private fun seedCandidate(
    store: ContainerStore,
    owned: AdmittedWorkspace,
    runtime: AdmittedContainerRuntime,
): Refinement<WorkspaceSeedCandidate, ContainerFailure> {
    // Reject a pending removal before admitting runtime files or touching a lease.
    if (!Files.notExists(store.containers.resolve(".removing-${owned.id.text}.json"), NOFOLLOW_LINKS))
        return Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
    return when (val donor = store.admitGeneration(owned)) {
        is Refinement.Rejected -> donor
        is Refinement.Refined -> admitSeedStorage(donor.value, runtime)
    }
}

/**
 * A container's own index is settled when its last Host saved it as SMART under the container's own runtime. With
 * another [runtime], the storage must also belong to that runtime's IDE distribution.
 */
internal fun admitSettledIndex(
    container: AdmittedContainer,
    runtime: AdmittedContainerRuntime = container.runtime,
): Refinement<Unit, ContainerFailure> =
    when (val admitted = admitSeedStorage(container, runtime)) {
        is Refinement.Rejected -> admitted
        is Refinement.Refined -> Refinement.Refined(Unit)
    }

/**
 * Index and file system storage belongs to one IDE distribution. Kast contributes no index, gist, or file type, so its
 * own build does not change that storage.
 */
private fun admitSeedStorage(
    donor: AdmittedContainer,
    runtime: AdmittedContainerRuntime,
): Refinement<WorkspaceSeedCandidate, ContainerFailure> {
    val source = donor.runtime.manifest
    val target = runtime.manifest
    if (
        source.distributionSha256 != target.distributionSha256 ||
            source.platformBuild != target.platformBuild ||
            source.platform != target.platform
    )
        return Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
    val path = HostExitRecord.path(donor.state)
    val record =
        when (val read = readContainerRecord<HostExitRecord>(path)) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> read.value
        }
    if (
        record.schemaVersion != HostExitRecord.SCHEMA_VERSION ||
            record.index != HostExitIndexState.SMART ||
            UUID.fromString(record.hostLifetime).toString() != record.hostLifetime
    )
        return Refinement.Rejected(ContainerFailure.INVALID_RECORD)
    val system = donor.state.resolve("system")
    if (
        admitPrivateContainerDirectory(system) is Refinement.Rejected ||
            !WORKSPACE_SEED_STORAGE.all { Files.isDirectory(system.resolve(it), NOFOLLOW_LINKS) }
    )
        return Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
    return Refinement.Refined(WorkspaceSeedCandidate(donor, Files.getLastModifiedTime(path, NOFOLLOW_LINKS)))
}
