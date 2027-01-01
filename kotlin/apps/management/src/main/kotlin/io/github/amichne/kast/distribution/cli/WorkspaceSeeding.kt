package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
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

    /** Only an explicit semantic request provides idle shutdown. Inspection alone never authorizes it. */
    fun stopIfIdle(target: WorkspaceSeedTarget): WorkspaceSeedStop = WorkspaceSeedStop.DECLINED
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
            WorkspaceDependencySharing.SHARED -> WorkspaceSeedSelection(store, staged, probe, clone).select()
        }
    recordWorkspaceSeed(staged.staging, result)
}

/**
 * A rebuilt generation starts from the index and project storage of its own retired one, under any sharing policy, so
 * it keeps the imported Gradle model when its inputs still match. Retirement proves that the exact Host stopped, and
 * the preparation lock excludes another reader. A shared snapshot keeps the local model separate from its index.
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
                            val _ =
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

private fun recordWorkspaceSeed(staging: Path, result: WorkspaceSeedResult): Refinement<Unit, ContainerFailure> {
    when (result) {
        is WorkspaceSeedResult.CloneFailed -> {
            val cleanup = containerFiles { discardWorkspaceSeed(ContainerProfileRoot.of(staging).system) }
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
    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    @SerialName("SNAPSHOT_SEEDED")
    data class SnapshotSeeded(
        val donor: String,
        val transfer: WorkspaceSeedTransfer,
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        val affinity: WorkspaceSeedAffinity = WorkspaceSeedAffinity.UNRECORDED,
    ) : WorkspaceSeedResult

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

/** One recipient, one checkout observation, and at most one transfer into its unpublished system directory. */
private class WorkspaceSeedSelection(
    private val store: ContainerStore,
    private val staged: StagedContainerCreation,
    private val probe: WorkspaceSeedHostProbe,
    private val clone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone,
) {
    private val snapshots = WorkspaceSeedSnapshots(store)
    private val indexClone = clone.scoped(WorkspaceSeedScope.INDEX)
    private var busy = false

    fun select(): WorkspaceSeedResult {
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
        val recipient = WorkspaceSeedIdentity.of(staged.creation.workspace)
        val candidates = rankSeedCandidates(seedCandidates(store, compatible, staged.container.runtime), recipient)
        val sources = (candidates + snapshots.ranked(staged, recipient)).groupBy { it.affinity }
        // An index alone from this checkout should not hide a full model of the same build from another checkout.
        val matches =
            sources[WorkspaceSeedAffinity.SAME_WORKSPACE].orEmpty() +
                sources[WorkspaceSeedAffinity.SAME_BUILD_INPUTS].orEmpty()
        return preferModel(matches)
            ?: (if (matches.none { it is RankedSnapshotSlot }) tryIdle(compatible, recipient) else null)
            ?: preferModel(sources[WorkspaceSeedAffinity.SAME_REPOSITORY].orEmpty())
            ?: sources[WorkspaceSeedAffinity.COMPATIBLE]?.firstNotNullOfOrNull {
                trySeed(it, SeedRequirement.INDEX_SUFFICES)
            }
            ?: if (busy) WorkspaceSeedResult.DonorsBusy else WorkspaceSeedResult.NoEligibleDonor
    }

    /** A busy or refusing Host stays available. Stop at most one matching Host to serve this request. */
    private fun tryIdle(compatible: List<AdmittedWorkspace>, recipient: WorkspaceSeedIdentity): WorkspaceSeedResult? {
        for (owned in compatible) {
            val host = store.idleSeedHost(owned, staged.container.runtime, recipient) ?: continue
            val selected =
                ContainerQueryLease.whileIdle(host.container) {
                    containerFiles { seedFromIdle(host, recipient) }
                }
            when (selected) {
                is Refinement.Rejected -> {
                    if (selected.failure != ContainerFailure.BUSY) return null
                    busy = true
                }
                is Refinement.Refined -> {
                    val result = selected.value
                    if (result != null) return result.takeUnless { it == WorkspaceSeedResult.NoEligibleDonor }
                }
            }
        }
        return null
    }

    private fun seedFromIdle(
        host: WorkspaceSeedTarget,
        recipient: WorkspaceSeedIdentity,
    ): Refinement<WorkspaceSeedResult?, ContainerFailure> =
        when (store.stopIdleSeedHost(host, recipient, probe)) {
            WorkspaceSeedStop.DECLINED -> Refinement.Refined(null)
            WorkspaceSeedStop.UNCONFIRMED -> Refinement.Refined(WorkspaceSeedResult.NoEligibleDonor)
            WorkspaceSeedStop.EXITED ->
                seedFromStopped(
                    host.container.owned,
                    WorkspaceSeedAffinity.SAME_BUILD_INPUTS,
                    SeedRequirement.INDEX_SUFFICES,
                )
        }

    /** Avoid a second probe when the only source can supply just an index. */
    private fun preferModel(sources: List<RankedWorkspaceSeed>): WorkspaceSeedResult? {
        if (sources.size > 1) {
            val result = sources.firstNotNullOfOrNull { trySeed(it, SeedRequirement.WITH_MODEL) }
            if (result != null) return result
        }
        return sources.firstNotNullOfOrNull { trySeed(it, SeedRequirement.INDEX_SUFFICES) }
    }

    private fun trySeed(source: RankedWorkspaceSeed, requirement: SeedRequirement): WorkspaceSeedResult? =
        when (source) {
            is RankedSnapshotSlot -> snapshots.seedFrom(source, staged, requirement, clone)
            is RankedSeedCandidate -> {
                val selected =
                    ContainerQueryLease.whileIdle(source.candidate.container) {
                        containerFiles {
                            seedFromStopped(source.candidate.container.owned, source.affinity, requirement)
                        }
                    }
                when (selected) {
                    is Refinement.Refined -> selected.value.takeUnless { it == WorkspaceSeedResult.NoEligibleDonor }
                    is Refinement.Rejected -> {
                        if (selected.failure == ContainerFailure.BUSY) busy = true
                        null
                    }
                }
            }
        }

    private fun seedFromStopped(
        owned: AdmittedWorkspace,
        affinity: WorkspaceSeedAffinity,
        requirement: SeedRequirement,
    ): Refinement<WorkspaceSeedResult, ContainerFailure> {
        // Lease acquisition re-admits durable ownership. Re-read the settled generation under the lease too.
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
        val model = SavedGradleModel(donor.workspace, donor.state.resolve("system"), donor.gradleHome)
        val contents = model.contents(affinity)
        if (requirement == SeedRequirement.WITH_MODEL && contents == SeedContents.Index)
            return Refinement.Refined(WorkspaceSeedResult.NoEligibleDonor)
        val transfer = cloneSeed(donor, staged.staging, WorkspaceSeedScope.INDEX, affinity, indexClone)
        val seeded = contents.completeSeed(staged, affinity, transfer)
        if (seeded is WorkspaceSeedResult.Seeded) {
            val _ = snapshots.capture(donor, indexClone)
        }
        return Refinement.Refined(seeded)
    }
}

private fun cloneSeed(
    donor: AdmittedContainer,
    staging: Path,
    scope: WorkspaceSeedScope,
    affinity: WorkspaceSeedAffinity,
    clone: (Path, Path) -> WorkspaceSeedClone,
): WorkspaceSeedResult =
    transferSeed(donor.state.resolve("system"), ContainerProfileRoot.of(staging).system, scope, clone) {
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
