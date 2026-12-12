package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostedEndpointPaths
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

/**
 * Stop and upgrade hold the exclusive workspace lease. A new request consumes the generation's retirement receipt
 * before it can launch a Host. Reuse that proof only for a matching dead marker after an unavailable inspection. Leave
 * the marker to the IDE. This grants neither an index snapshot nor permission to remove an endpoint.
 */
internal fun settleWorkspaceHost(
    container: AdmittedContainer,
    shutdown: Refinement<Unit, ContainerFailure>,
    report: (ContainerStage, ContainerStageOutcome) -> Unit = ::containerProgress,
): Refinement<Unit, ContainerFailure> {
    if (shutdown !is Refinement.Rejected || shutdown.failure != ContainerFailure.PROFILE_LOCK_UNPROVEN) return shutdown
    report(ContainerStage.PROFILE_LOCK_RECOVERY, ContainerStageOutcome.STARTED)
    val settled = containerFiles {
        val selected = selectedContainerPlugins(container)
        if (selected !is Refinement.Refined) return@containerFiles shutdown
        val profile = selected.value.parent
        val before = retiredMarker(container, profile)
        if (before !is Refinement.Refined) return@containerFiles shutdown
        val lifecycle =
            HostedEndpointPaths.directory(
                container.home,
                HostedEndpointPaths.Family.LIFECYCLE,
                container.runtime.home.toString(),
            )
        val semantic =
            HostedEndpointPaths.directory(
                container.home,
                HostedEndpointPaths.Family.SEMANTIC,
                container.workspace.toString(),
            )
        withIdleEndpoint(lifecycle) {
            withIdleEndpoint(semantic) {
                if (retiredMarker(container, profile) == before) Refinement.Refined(Unit) else shutdown
            }
        }
    }
    val recovered = settled is Refinement.Refined
    report(
        ContainerStage.PROFILE_LOCK_RECOVERY,
        if (recovered) ContainerStageOutcome.COMPLETED else ContainerStageOutcome.REJECTED,
    )
    return if (recovered) settled else shutdown
}

private data class RetiredMarker(val fileKey: Any, val pid: Long, val lifetime: UUID)

private fun retiredMarker(
    container: AdmittedContainer,
    profile: Path,
): Refinement<RetiredMarker, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val store = ContainerStore(container.owned.store, container.runtime.manifest.platform)
    val current = store.admitGeneration(container.owned, container.runtime)
    if (current !is Refinement.Refined || current.value.profile != container.profile) return rejected
    val receipt = container.directory.resolve("generation-retirement.json")
    val state = container.state
    val progress = state.resolve(HostProgressRecord.FILE_NAME)
    val lock = profile.resolve(".lock")
    if (
        !privateRecord(receipt) ||
            admitContainerRetirement(container) !is Refinement.Refined ||
            !privateRecord(progress) ||
            !privateRecord(lock) ||
            admitPrivateContainerDirectory(state.resolve("system")) !is Refinement.Refined ||
            !Files.notExists(state.resolve("system/.port"), NOFOLLOW_LINKS)
    )
        return rejected
    val read = readContainerRecord<HostProgressRecord>(progress)
    if (read !is Refinement.Refined || read.value.schemaVersion != HostProgressRecord.SCHEMA_VERSION) return rejected
    val owner = read.value
    val lifetime = UUID.fromString(owner.hostLifetime)
    if (lifetime.toString() != owner.hostLifetime || owner.hostPid !in 1..Int.MAX_VALUE.toLong()) return rejected
    val identity = fileKey(lock) ?: return rejected
    val marker = Files.newInputStream(lock, NOFOLLOW_LINKS).use { it.readNBytes(MAXIMUM_PID_BYTES + 1) }
    if (!marker.contentEquals(owner.hostPid.toString().encodeToByteArray()) || fileKey(lock) != identity)
        return rejected
    // A present PID, even with a different start time, cannot prove a PID-only marker stale.
    if (ProcessHandle.of(owner.hostPid).isPresent) return rejected
    return Refinement.Refined(RetiredMarker(identity, owner.hostPid, lifetime))
}

private fun withIdleEndpoint(
    directory: Path,
    operation: () -> Refinement<Unit, ContainerFailure>,
): Refinement<Unit, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val owner = directory.resolve("owner.lock")
    if (!privateRecord(owner)) return rejected
    val identity = fileKey(owner) ?: return rejected
    return FileChannel.open(owner, WRITE, NOFOLLOW_LINKS).use { channel ->
        val lock =
            try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } ?: return rejected
        lock.use {
            if (!idleEndpoint(directory) || fileKey(owner) != identity) return rejected
            val result = operation()
            if (it.isValid && fileKey(owner) == identity && idleEndpoint(directory)) result else rejected
        }
    }
}

private fun idleEndpoint(directory: Path): Boolean =
    Files.notExists(directory.resolve("endpoint.json"), NOFOLLOW_LINKS) &&
        Files.notExists(directory.resolve("host.sock"), NOFOLLOW_LINKS)

private fun privateRecord(path: Path): Boolean =
    admitPrivateContainerDirectory(path.parent) is Refinement.Refined &&
        Files.isRegularFile(path, NOFOLLOW_LINKS) &&
        Files.getOwner(path, NOFOLLOW_LINKS) == Files.getOwner(path.parent, NOFOLLOW_LINKS) &&
        Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) == privateMode &&
        Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) == 1

private fun fileKey(path: Path): Any? =
    Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()

private val privateMode = PosixFilePermissions.fromString("rw-------")
private const val MAXIMUM_PID_BYTES = 10
