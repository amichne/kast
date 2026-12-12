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

/** A missing or unverified Host can still stop normally, but cannot establish a new lock recovery proof. */
internal sealed interface RetiringHost {
    data object Unproven : RetiringHost

    class Observed(val container: AdmittedContainer, val identity: RetiredHostIdentity) : RetiringHost

    companion object {
        fun inspect(container: AdmittedContainer): RetiringHost {
            val identity = readWorkspaceApplicationHost(container).observation.value?.runtimeIdentity ?: return Unproven
            val profile = Path.of(identity.profile)
            val lock = profile.resolve(".lock")
            val observed = containerFiles {
                if (protectedProfile(container.home, profile) && protectedRecord(lock) && namesProcess(lock, identity.pid))
                    Refinement.Refined(Observed(container, RetiredHostIdentity(identity.pid, identity.hostLifetime)))
                else Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
            }
            return when (observed) {
                is Refinement.Refined -> observed.value
                is Refinement.Rejected -> Unproven
            }
        }
    }
}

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

private data class RetiredMarker(val fileKey: Any, val host: RetiredHostIdentity)

private fun retiredMarker(
    container: AdmittedContainer,
    profile: Path,
): Refinement<RetiredMarker, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val store = ContainerStore(container.owned.store, container.runtime.manifest.platform)
    val current = store.admitGeneration(container.owned, container.runtime)
    if (current !is Refinement.Refined || current.value.profile != container.profile) return rejected
    val receipt = container.directory.resolve("generation-retirement.json")
    if (!privateRecord(receipt)) return rejected
    val retirement = admitContainerRetirement(container)
    if (retirement !is Refinement.Refined) return rejected
    val retired = retirement.value.retiredHost ?: return rejected
    val state = container.state
    val progress = state.resolve(HostProgressRecord.FILE_NAME)
    val lock = profile.resolve(".lock")
    if (
        !privateRecord(progress) ||
            !protectedProfile(container.home, profile) ||
            !protectedRecord(lock) ||
            admitPrivateContainerDirectory(state.resolve("system")) !is Refinement.Refined ||
            !Files.notExists(state.resolve("system/.port"), NOFOLLOW_LINKS)
    )
        return rejected
    val read = readContainerRecord<HostProgressRecord>(progress)
    if (read !is Refinement.Refined || read.value.schemaVersion != HostProgressRecord.SCHEMA_VERSION) return rejected
    if (read.value.hostPid != retired.pid || read.value.hostLifetime != retired.lifetime) return rejected
    val identity = fileKey(lock) ?: return rejected
    if (!namesProcess(lock, retired.pid) || fileKey(lock) != identity) return rejected
    // A present PID, even with a different start time, cannot prove a PID-only marker stale.
    if (ProcessHandle.of(retired.pid).isPresent) return rejected
    return Refinement.Refined(RetiredMarker(identity, retired))
}

private fun withIdleEndpoint(
    directory: Path,
    operation: () -> Refinement<Unit, ContainerFailure>,
): Refinement<Unit, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val owner = directory.resolve("owner.lock")
    if (!protectedEndpoint(directory) || !protectedRecord(owner)) return rejected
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
    protectedEndpoint(directory) &&
        protectedRecord(directory.resolve("owner.lock")) &&
        Files.notExists(directory.resolve("endpoint.json"), NOFOLLOW_LINKS) &&
        Files.notExists(directory.resolve("host.sock"), NOFOLLOW_LINKS)

/** OwnedHostedEndpoint makes all three directories private and lets the umask narrow the lock file's mode. */
private fun protectedEndpoint(directory: Path): Boolean =
    listOf(directory.parent.parent, directory.parent, directory).all {
        admitPrivateContainerDirectory(it) is Refinement.Refined
    }

/** Plugin directories follow the umask inside a private HOME. No other user may write any component. */
private fun protectedProfile(home: Path, profile: Path): Boolean {
    if (!profile.startsWith(home) || admitPrivateContainerDirectory(home) !is Refinement.Refined) return false
    val owner = Files.getOwner(home, NOFOLLOW_LINKS)
    var directory = home
    for (part in home.relativize(profile)) {
        directory = directory.resolve(part)
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS) || Files.getOwner(directory, NOFOLLOW_LINKS) != owner)
            return false
        val mode = Files.getPosixFilePermissions(directory, NOFOLLOW_LINKS)
        if (!mode.containsAll(containerDirectoryMode) || !directoryMode.containsAll(mode)) return false
    }
    return true
}

private fun privateRecord(path: Path): Boolean =
    admitPrivateContainerDirectory(path.parent) is Refinement.Refined &&
        protectedRecord(path) &&
        Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) == privateMode

private fun protectedRecord(path: Path): Boolean {
    if (!Files.isRegularFile(path, NOFOLLOW_LINKS) ||
        Files.getOwner(path, NOFOLLOW_LINKS) != Files.getOwner(path.parent, NOFOLLOW_LINKS) ||
        Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) != 1) return false
    val mode = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS)
    return mode.containsAll(privateMode) && readableMode.containsAll(mode)
}

private fun namesProcess(lock: Path, pid: Long): Boolean =
    Files.newInputStream(lock, NOFOLLOW_LINKS).use {
        it.readNBytes(MAXIMUM_PID_BYTES + 1).contentEquals(pid.toString().encodeToByteArray())
    }

private fun fileKey(path: Path): Any? =
    Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()

private val privateMode = PosixFilePermissions.fromString("rw-------")
private val readableMode = PosixFilePermissions.fromString("rw-r--r--")
private val directoryMode = PosixFilePermissions.fromString("rwxr-xr-x")
private const val MAXIMUM_PID_BYTES = 10
