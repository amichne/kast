package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostedEndpointPaths
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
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
                if (
                    protectedProfile(container.home, profile) &&
                        protectedRecord(lock) &&
                        namesProcess(lock, identity.pid)
                )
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
 * before it can launch a Host. Reuse that proof only for a matching dead marker after an unavailable inspection. A Host
 * that the OS ended leaves no receipt; then only the exit proof of [confirmExitedProfile] can settle it. Leave the
 * marker to the IDE. This grants neither an index snapshot nor permission to remove an endpoint.
 */
internal fun settleWorkspaceHost(
    container: AdmittedContainer,
    shutdown: Refinement<Unit, ContainerFailure>,
    report: (ContainerStage, ContainerStageOutcome) -> Unit = ::containerProgress,
): Refinement<Unit, ContainerFailure> {
    if (shutdown !is Refinement.Rejected || shutdown.failure != ContainerFailure.PROFILE_LOCK_UNPROVEN) return shutdown
    report(ContainerStage.PROFILE_LOCK_RECOVERY, ContainerStageOutcome.STARTED)
    val settled =
        when (val retired = containerFiles { confirmRetiredProfile(container) }) {
            is Refinement.Refined -> retired
            is Refinement.Rejected -> confirmExitedProfile(container, report)
        }
    val recovered = settled is Refinement.Refined
    report(
        ContainerStage.PROFILE_LOCK_RECOVERY,
        if (recovered) ContainerStageOutcome.COMPLETED else ContainerStageOutcome.REJECTED,
    )
    return if (recovered) settled else shutdown
}

private fun confirmRetiredProfile(container: AdmittedContainer): Refinement<Unit, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val selected = selectedContainerPlugins(container)
    if (selected !is Refinement.Refined) return rejected
    val profile = selected.value.parent
    val before = retiredMarker(container, profile)
    if (before !is Refinement.Refined) return rejected
    return withHeldEndpoint(recoveryEndpoint(container, HostedEndpointPaths.Family.LIFECYCLE), EndpointFiles.ABSENT) {
        withHeldEndpoint(recoveryEndpoint(container, HostedEndpointPaths.Family.SEMANTIC), EndpointFiles.ABSENT) {
            if (retiredMarker(container, profile) == before) Refinement.Refined(Unit) else rejected
        }
    }
}

private data class RetiredMarker(val fileKey: Any, val receipt: HostRetirementReceipt)

private fun retiredMarker(
    container: AdmittedContainer,
    profile: Path,
): Refinement<RetiredMarker, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    if (!currentProfile(container)) return rejected
    val retirement = readRetiredHost(container)
    if (retirement !is Refinement.Refined) return rejected
    val retired = retirement.value.retiredHost
    val lock = profile.resolve(".lock")
    if (!protectedProfile(container.home, profile) || !protectedRecord(lock)) return rejected
    if (!portAbsent(container.state) || !matchingProgress(container.state, retired)) return rejected
    val identity = retirementFileKey(lock) ?: return rejected
    if (!namesProcess(lock, retired.pid) || retirementFileKey(lock) != identity) return rejected
    // A present PID, even with a different start time, cannot prove a PID-only marker stale.
    if (ProcessHandle.of(retired.pid).isPresent) return rejected
    return Refinement.Refined(RetiredMarker(identity, retirement.value))
}

internal fun currentProfile(container: AdmittedContainer): Boolean {
    val store = ContainerStore(container.owned.store, container.runtime.manifest.platform)
    val current = store.admitGeneration(container.owned, container.runtime)
    return current is Refinement.Refined && current.value.profile == container.profile
}

private fun portAbsent(state: Path): Boolean =
    admitPrivateContainerDirectory(state.resolve("system")) is Refinement.Refined &&
        Files.notExists(state.resolve("system/.port"), NOFOLLOW_LINKS)

private fun matchingProgress(state: Path, retired: RetiredHostIdentity): Boolean {
    val progress = state.resolve(HostProgressRecord.FILE_NAME)
    if (!privateRetirementRecord(progress)) return false
    val read = readContainerRecord<HostProgressRecord>(progress)
    if (read !is Refinement.Refined || read.value.schemaVersion != HostProgressRecord.SCHEMA_VERSION) return false
    return read.value.hostPid == retired.pid && read.value.hostLifetime == retired.lifetime
}

/** Which endpoint files a held lease admits besides its own lock. */
internal enum class EndpointFiles {
    /** A stopped Host removed its descriptor and socket. */
    ABSENT,
    /** An ended Host left them; nothing serves them while this process holds the lease. */
    RETAINED,
}

internal fun recoveryEndpoint(container: AdmittedContainer, family: HostedEndpointPaths.Family): RecoveryEndpoint =
    RecoveryEndpoint(
        container.home,
        family,
        when (family) {
            HostedEndpointPaths.Family.LIFECYCLE -> container.runtime.home.toString()
            HostedEndpointPaths.Family.SEMANTIC -> container.workspace.toString()
        },
    )

internal fun withHeldEndpoint(
    endpoint: RecoveryEndpoint,
    files: EndpointFiles,
    operation: () -> Refinement<Unit, ContainerFailure>,
): Refinement<Unit, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val owner = endpoint.owner
    if (!endpoint.privateHierarchy() || !protectedRecord(owner)) return rejected
    val identity = retirementFileKey(owner) ?: return rejected
    return FileChannel.open(owner, WRITE, NOFOLLOW_LINKS).use { channel ->
        val acquired = endpointLock(channel)
        if (acquired !is Refinement.Refined) return rejected
        acquired.value.use { lock ->
            if (!endpoint.admits(identity, files)) return rejected
            val result = operation()
            if (lock.isValid && endpoint.admits(identity, files)) result else rejected
        }
    }
}

private fun endpointLock(channel: FileChannel): Refinement<FileLock, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    return try {
        Refinement.Refined(channel.tryLock() ?: return rejected)
    } catch (_: OverlappingFileLockException) {
        rejected
    }
}

/** OwnedHostedEndpoint makes all three directories private and lets the umask narrow the lock file's mode. */
internal class RecoveryEndpoint(home: Path, family: HostedEndpointPaths.Family, target: String) {
    private val root = HostedEndpointPaths.root(home)
    private val namespace = HostedEndpointPaths.family(home, family)
    private val directory = HostedEndpointPaths.directory(home, family, target)
    val owner = directory.resolve("owner.lock")

    fun privateHierarchy(): Boolean =
        listOf(root, namespace, directory).all { admitPrivateContainerDirectory(it) is Refinement.Refined }

    fun admits(identity: Any, files: EndpointFiles): Boolean =
        when (files) {
            EndpointFiles.ABSENT -> idle(identity)
            EndpointFiles.RETAINED -> sameOwner(identity)
        }

    private fun sameOwner(identity: Any): Boolean =
        privateHierarchy() && protectedRecord(owner) && retirementFileKey(owner) == identity

    private fun idle(identity: Any): Boolean =
        sameOwner(identity) &&
            Files.notExists(directory.resolve("endpoint.json"), NOFOLLOW_LINKS) &&
            Files.notExists(directory.resolve("host.sock"), NOFOLLOW_LINKS)
}

/** Plugin directories follow the umask inside a private HOME. No other user may write any component. */
internal fun protectedProfile(home: Path, profile: Path): Boolean {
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

internal fun privateRetirementRecord(path: Path): Boolean =
    admitPrivateContainerDirectory(path.parent) is Refinement.Refined &&
        protectedRecord(path) &&
        Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) == privateMode

internal fun protectedRecord(path: Path): Boolean {
    if (
        !Files.isRegularFile(path, NOFOLLOW_LINKS) ||
            Files.getOwner(path, NOFOLLOW_LINKS) != Files.getOwner(path.parent, NOFOLLOW_LINKS) ||
            Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) != 1
    )
        return false
    val mode = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS)
    return mode.containsAll(privateMode) && readableMode.containsAll(mode)
}

private fun namesProcess(lock: Path, pid: Long): Boolean =
    Files.newInputStream(lock, NOFOLLOW_LINKS).use {
        it.readNBytes(MAXIMUM_PID_BYTES + 1).contentEquals(pid.toString().encodeToByteArray())
    }

internal fun retirementFileKey(path: Path): Any? =
    Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()

private val privateMode = PosixFilePermissions.fromString("rw-------")
private val readableMode = PosixFilePermissions.fromString("rw-r--r--")
private val directoryMode = PosixFilePermissions.fromString("rwxr-xr-x")
internal const val MAXIMUM_PID_BYTES = 10
