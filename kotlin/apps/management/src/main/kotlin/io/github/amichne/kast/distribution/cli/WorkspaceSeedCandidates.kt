package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitIndexState
import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.FileTime
import java.util.UUID

/** A stopped container whose settled index can seed another workspace, with the time of its last exit record. */
internal class WorkspaceSeedCandidate(val container: AdmittedContainer, val modified: FileTime)

/** Stopped workspaces and saved slots compete for a single transfer. Each is re-admitted under its own lock. */
internal sealed interface RankedWorkspaceSeed {
    val affinity: WorkspaceSeedAffinity
}

/** A candidate with the rank that orders it: the work it saves first, then the newest exit record. */
internal class RankedSeedCandidate(
    val candidate: WorkspaceSeedCandidate,
    override val affinity: WorkspaceSeedAffinity,
) : RankedWorkspaceSeed

internal fun seedCandidates(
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
internal fun rankSeedCandidates(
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

internal fun seedCandidate(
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
internal fun admitSeedStorage(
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
    if (!consistentLifetime(donor, record)) return Refinement.Rejected(ContainerFailure.INVALID_RECORD)
    val system = donor.state.resolve("system")
    if (
        admitPrivateContainerDirectory(system) is Refinement.Rejected ||
            !WORKSPACE_SEED_STORAGE.all { Files.isDirectory(system.resolve(it), NOFOLLOW_LINKS) }
    )
        return Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
    return Refinement.Refined(WorkspaceSeedCandidate(donor, Files.getLastModifiedTime(path, NOFOLLOW_LINKS)))
}

/** Older Hosts wrote no progress. Where both records exist, an earlier lifetime cannot establish a later flush. */
private fun consistentLifetime(donor: AdmittedContainer, exit: HostExitRecord): Boolean {
    val path = donor.state.resolve(HostProgressRecord.FILE_NAME)
    if (Files.notExists(path, NOFOLLOW_LINKS)) return true
    val progress = readContainerRecord<HostProgressRecord>(path)
    return progress is Refinement.Refined &&
        progress.value.schemaVersion == HostProgressRecord.SCHEMA_VERSION &&
        progress.value.hostLifetime == exit.hostLifetime
}
