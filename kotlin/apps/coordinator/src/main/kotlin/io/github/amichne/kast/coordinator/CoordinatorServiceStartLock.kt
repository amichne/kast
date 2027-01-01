package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.CoordinatorSocketPath
import io.github.amichne.kast.coordinator.runtime.UnixSocketPathOwnership
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.managed.endpoint.CoordinatorSocketEvidence
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.Validation
import io.github.amichne.kast.platform.filesystem.UnixSocketOwnershipLeaseAcquisition
import io.github.amichne.kast.platform.sockets.UnixSocketProbe
import io.github.amichne.kast.platform.sockets.UnixSocketReachability
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import kotlinx.serialization.SerializationException

/** Serializes service admission, retirement, and login resumption for one installation. */
internal sealed interface CoordinatorServiceLockExecution<out T> {
    data class Executed<T>(val admission: T) : CoordinatorServiceLockExecution<T>

    data object Interrupted : CoordinatorServiceLockExecution<Nothing>

    data object Rejected : CoordinatorServiceLockExecution<Nothing>

    data object TimedOut : CoordinatorServiceLockExecution<Nothing>
}

private sealed interface CoordinatorServiceLockAttempt {
    data class Acquired(val lock: FileLock) : CoordinatorServiceLockAttempt

    data object Busy : CoordinatorServiceLockAttempt

    data object Rejected : CoordinatorServiceLockAttempt
}

internal object CoordinatorServiceStartLock {
    /**
     * Submits only when no owned generation is live or starting. An owned stale publication is retired first; a fence
     * or ambiguous ownership rejects before any supervisor effect.
     */
    fun submitSemantic(
        command: SemanticServiceLaunch,
        submit: () -> Refinement<Unit, PersistentCoordinatorServiceFailure>,
    ): Refinement<Unit, PersistentCoordinatorServiceFailure> {
        if (InstallationLifecycleFence.observe(command.installation) != InstallationLifecycleStartAdmission.AVAILABLE)
            return Refinement.Rejected(PersistentCoordinatorServiceFailure.DISABLED)
        if (!prepareSemanticServiceState(command))
            return Refinement.Rejected(PersistentCoordinatorServiceFailure.STATE_DIRECTORY_REJECTED)
        return when (
            val locked =
                withAcquired(command.lock) {
                    when (
                        val state =
                            SemanticPublicationState.inspect(
                                command.installation,
                                command.readiness,
                                command.executable,
                            )
                    ) {
                        SemanticPublicationState.Missing -> submit()
                        is SemanticPublicationState.Stale ->
                            when (val retired = retireStalePublication(state)) {
                                is Refinement.Refined -> submit()
                                is Refinement.Rejected -> retired
                            }
                        is SemanticPublicationState.Starting,
                        is SemanticPublicationState.Published -> Refinement.Refined(Unit)
                        is SemanticPublicationState.Rejected -> Refinement.Rejected(state.rejection.serviceFailure())
                    }
                }
        ) {
            is CoordinatorServiceLockExecution.Executed -> locked.admission
            CoordinatorServiceLockExecution.Interrupted ->
                Refinement.Rejected(PersistentCoordinatorServiceFailure.INTERRUPTED)
            CoordinatorServiceLockExecution.Rejected ->
                Refinement.Rejected(PersistentCoordinatorServiceFailure.SERVICE_LOCK_REJECTED)
            CoordinatorServiceLockExecution.TimedOut ->
                Refinement.Rejected(PersistentCoordinatorServiceFailure.STARTUP_TIMED_OUT)
        }
    }

    private fun retireStalePublication(
        state: SemanticPublicationState.Stale
    ): Refinement<Unit, PersistentCoordinatorServiceFailure> {
        val rejected = Refinement.Rejected(PersistentCoordinatorServiceFailure.SERVICE_RETIREMENT_REJECTED)
        return try {
            val key = admittedServiceStateFileKey(state.path, state.document) ?: return rejected
            val socket = InstallationLayout.of(state.installation).state.run.coordinatorSocket
            val lease =
                when (val acquisition = UnixSocketPathOwnership.acquireLease(socket)) {
                    is UnixSocketOwnershipLeaseAcquisition.Acquired -> acquisition.lease
                    UnixSocketOwnershipLeaseAcquisition.Owned ->
                        return Refinement.Rejected(PersistentCoordinatorServiceFailure.STALE_SOCKET_BUSY)
                    UnixSocketOwnershipLeaseAcquisition.Rejected,
                    UnixSocketOwnershipLeaseAcquisition.ParentRejected ->
                        return Refinement.Rejected(PersistentCoordinatorServiceFailure.SOCKET_PATH_REJECTED)
                }
            lease.use {
                val retired = retireStaleSocket(state, socket)
                if (retired is Refinement.Rejected) return retired
                if (admittedServiceStateFileKey(state.path, state.document) != key) return rejected
                Files.delete(state.path)
                Refinement.Refined(Unit)
            }
        } catch (_: IOException) {
            rejected
        } catch (_: SecurityException) {
            rejected
        } catch (_: SerializationException) {
            rejected
        } catch (_: IllegalArgumentException) {
            rejected
        }
    }

    /** A free lease excludes cooperating owners. An inode match alone cannot exclude a new listener. */
    private fun retireStaleSocket(
        state: SemanticPublicationState.Stale,
        socket: Path,
    ): Refinement<Unit, PersistentCoordinatorServiceFailure> {
        val key = (state.socket as? StaleSocket.Recorded)?.key
        val unverified = Refinement.Rejected(PersistentCoordinatorServiceFailure.SOCKET_PATH_REJECTED)
        when (CoordinatorSocketEvidence.observe(state.installation, key)) {
            CoordinatorSocketEvidence.ABSENT -> return Refinement.Refined(Unit)
            CoordinatorSocketEvidence.UNRECORDED ->
                return Refinement.Rejected(PersistentCoordinatorServiceFailure.SOCKET_UNRECORDED)
            CoordinatorSocketEvidence.MISMATCH ->
                return Refinement.Rejected(PersistentCoordinatorServiceFailure.STALE_SOCKET_MISMATCH)
            CoordinatorSocketEvidence.UNVERIFIED -> return unverified
            CoordinatorSocketEvidence.MATCH -> Unit
        }
        val transport = CoordinatorSocketPath.observe(CoordinatorEndpointAliases.transportPath(socket))
        if (transport !is Validation.Validated || transport.value.physicalPath != socket) return unverified
        when (UnixSocketProbe.probe(transport.value.path)) {
            UnixSocketReachability.REACHABLE ->
                return Refinement.Rejected(PersistentCoordinatorServiceFailure.STALE_SOCKET_BUSY)
            UnixSocketReachability.REJECTED -> return unverified
            UnixSocketReachability.UNREACHABLE -> Unit
        }
        if (
            transport.value.revalidate() !is Validation.Validated ||
                CoordinatorSocketEvidence.observe(state.installation, key) != CoordinatorSocketEvidence.MATCH
        )
            return unverified
        Files.delete(socket)
        return Refinement.Refined(Unit)
    }

    private fun prepareSemanticServiceState(command: SemanticServiceLaunch): Boolean {
        val directoryMode = PosixFilePermissions.fromString("rwx------")
        val fileMode = PosixFilePermissions.fromString("rw-------")
        val owner = Files.getOwner(command.installation, LinkOption.NOFOLLOW_LINKS)
        val state = InstallationLayout.of(command.installation).state
        val dirs = listOf(state.directory, command.state)
        for (directory in dirs) {
            try {
                Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(directoryMode))
            } catch (_: FileAlreadyExistsException) {
                // Existing state must pass the same filesystem admission.
            }
            if (
                !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) ||
                    directory.toRealPath() != directory ||
                    Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS) != owner
            )
                return false
        }
        if (Files.getPosixFilePermissions(command.state, LinkOption.NOFOLLOW_LINKS) != directoryMode) return false
        try {
            Files.createFile(command.log, PosixFilePermissions.asFileAttribute(fileMode))
        } catch (_: FileAlreadyExistsException) {
            // A running service can already own the private log.
        }
        return Files.isRegularFile(command.log, LinkOption.NOFOLLOW_LINKS) &&
            Files.getOwner(command.log, LinkOption.NOFOLLOW_LINKS) == owner &&
            Files.getPosixFilePermissions(command.log, LinkOption.NOFOLLOW_LINKS) == fileMode
    }

    fun <T> withAcquired(
        path: Path,
        operation: () -> T,
    ): CoordinatorServiceLockExecution<T> {
        if (Files.isSymbolicLink(path)) return CoordinatorServiceLockExecution.Rejected
        val channel =
            try {
                FileChannel.open(
                    path,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS,
                )
            } catch (_: IOException) {
                return CoordinatorServiceLockExecution.Rejected
            } catch (_: SecurityException) {
                return CoordinatorServiceLockExecution.Rejected
            }
        return channel.use { opened -> awaitAcquired(opened, operation) }
    }

    private fun <T> awaitAcquired(
        channel: FileChannel,
        operation: () -> T,
    ): CoordinatorServiceLockExecution<T> {
        val deadline = System.nanoTime() + LOCK_TIMEOUT_NANOS
        while (System.nanoTime() < deadline) {
            when (val attempt = tryAcquire(channel)) {
                is CoordinatorServiceLockAttempt.Acquired ->
                    return attempt.lock.use { CoordinatorServiceLockExecution.Executed(operation()) }
                CoordinatorServiceLockAttempt.Rejected -> return CoordinatorServiceLockExecution.Rejected
                CoordinatorServiceLockAttempt.Busy -> Unit
            }
            try {
                Thread.sleep(LOCK_POLL_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return CoordinatorServiceLockExecution.Interrupted
            }
        }
        return CoordinatorServiceLockExecution.TimedOut
    }

    /**
     * Consume only the stopped private semantic service's files under the installation fence: the coordinator's own
     * directory, then the Codex-home-keyed directory that an earlier release used.
     */
    internal fun removeRetiredSemanticState(installation: Path, home: Path): Boolean =
        removeSemanticState(installation, home, InstalledSemanticCoordinator.readinessPath(installation)) {
            command,
            owner ->
            removeCurrentSemanticProfile(command, owner)
        } &&
            removeSemanticState(
                installation,
                home,
                InstalledSemanticCoordinator.legacyReadinessPath(installation, home),
            ) { command, owner ->
                removeLegacySemanticProfile(command, owner)
            }

    private fun removeSemanticState(
        installation: Path,
        home: Path,
        readiness: Path,
        remove: (SemanticServiceLaunch, UserPrincipal) -> Boolean,
    ): Boolean {
        return try {
            if (!semanticStateFenced(installation)) return false
            val command = SemanticServiceLaunch.admit(installation, home, emptyMap(), readiness) ?: return false
            val owner = Files.getOwner(installation, NOFOLLOW_LINKS)
            if (Files.notExists(command.state, NOFOLLOW_LINKS)) return true
            if (!ownedDirectory(command.state, owner) || !ownedDirectory(command.state.parent, owner)) return false
            remove(command, owner)
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun removeCurrentSemanticProfile(command: SemanticServiceLaunch, owner: UserPrincipal): Boolean {
        val empty = Files.newDirectoryStream(command.state).use { !it.iterator().hasNext() }
        if (empty) return removeSemanticProfile(command.state)
        if (Files.notExists(command.log, NOFOLLOW_LINKS)) return true
        return removeSemanticProfileState(command, owner)
    }

    /**
     * An earlier release kept the semantic service's files beneath `state/broker/<Codex home key>`, sometimes beside
     * Codex App Server files. Its launchd job carries that readiness path, so it is withdrawn here. Only the semantic
     * files are removed; the directory stays while any other file remains.
     */
    private fun removeLegacySemanticProfile(command: SemanticServiceLaunch, owner: UserPrincipal): Boolean {
        val locked = withAcquired(command.lock) { removeLockedSemanticState(command, owner) }
        if (locked != CoordinatorServiceLockExecution.Executed(true)) return false
        val files = semanticStateNames.map(command.state::resolve).filterNot { Files.notExists(it, NOFOLLOW_LINKS) }
        if (!files.all { ownedFile(it, owner) }) return false
        files.forEach(Files::delete)
        removeEmptyDirectory(command.state)
        removeEmptyDirectory(command.state.parent)
        return true
    }

    private fun removeEmptyDirectory(directory: Path) {
        if (Files.newDirectoryStream(directory).use { !it.iterator().hasNext() }) Files.delete(directory)
    }

    private fun removeSemanticProfileState(command: SemanticServiceLaunch, owner: UserPrincipal): Boolean {
        val entries = Files.newDirectoryStream(command.state).use { it.take(semanticStateNames.size + 1) }
        if (entries.any { it.fileName.toString() !in semanticStateNames || !ownedFile(it, owner) }) return false
        val locked =
            withAcquired(command.lock) {
                removeLockedSemanticState(command, owner)
            }
        if (locked != CoordinatorServiceLockExecution.Executed(true)) return false
        if (!ownedDirectory(command.state, owner) || !ownedFile(command.lock, owner)) return false
        Files.delete(command.lock)
        Files.delete(command.log)
        return removeSemanticProfile(command.state)
    }

    private fun removeSemanticProfile(profile: Path): Boolean {
        Files.delete(profile)
        return true
    }

    private fun removeLockedSemanticState(command: SemanticServiceLaunch, owner: UserPrincipal): Boolean {
        if (!semanticStateFenced(command.installation)) return false
        val publication =
            SemanticPublicationState.inspectOwned(command.installation, command.readiness, command.executable)
        val stopped =
            when (val state = publication) {
                SemanticPublicationState.Missing -> true
                is SemanticPublicationState.Stale -> retireStalePublication(state) is Refinement.Refined
                is SemanticPublicationState.Published,
                is SemanticPublicationState.Rejected,
                is SemanticPublicationState.Starting -> false
            }
        if (!stopped) return false
        if (System.getProperty("os.name") == "Mac OS X" && !withdrawSemanticLaunchdJob(command)) return false
        val socket = InstallationLayout.of(command.installation).state.run.coordinatorSocket
        if (!removeSemanticSocketState(socket, owner)) return false
        val plist = command.state.resolve("semantic-service.plist")
        if (Files.notExists(plist, NOFOLLOW_LINKS)) return true
        if (!ownedFile(plist, owner)) return false
        Files.delete(plist)
        return true
    }

    private fun removeSemanticSocketState(socket: Path, owner: UserPrincipal): Boolean {
        val run = socket.parent
        if (Files.notExists(run, NOFOLLOW_LINKS)) return true
        if (!ownedDirectory(run, owner) || !Files.notExists(socket, NOFOLLOW_LINKS)) return false
        val lock = run.resolve("c.sock.lock")
        if (Files.notExists(lock, NOFOLLOW_LINKS))
            return CoordinatorEndpointAliases.retire(socket) is Validation.Validated
        if (!ownedFile(lock, owner)) return false
        val acquired = UnixSocketPathOwnership.acquireLease(socket)
        if (acquired !is UnixSocketOwnershipLeaseAcquisition.Acquired) return false
        return acquired.lease.use {
            if (!Files.notExists(socket, NOFOLLOW_LINKS) || !ownedFile(lock, owner)) return false
            if (CoordinatorEndpointAliases.retire(socket) !is Validation.Validated) return false
            Files.delete(lock)
            true
        }
    }

    private val semanticStateNames =
        setOf("semantic-service.log", "semantic-service.plist", "service-start.lock", "service-readiness.json")

    private val LOCK_TIMEOUT_NANOS = CoordinatorServiceStartupBudgets.lockTimeoutNanos
    private val LOCK_POLL_MILLIS = CoordinatorOperationalLimits.serviceLockPoll.value
}

private fun tryAcquire(channel: FileChannel): CoordinatorServiceLockAttempt =
    try {
        channel.tryLock()?.let { CoordinatorServiceLockAttempt.Acquired(it) } ?: CoordinatorServiceLockAttempt.Busy
    } catch (_: OverlappingFileLockException) {
        CoordinatorServiceLockAttempt.Busy
    } catch (_: IOException) {
        CoordinatorServiceLockAttempt.Rejected
    }

private fun semanticStateFenced(installation: Path): Boolean =
    InstallationLifecycleFence.observe(installation) == InstallationLifecycleStartAdmission.TRANSITION_IN_PROGRESS

private fun ownedDirectory(path: Path, owner: UserPrincipal): Boolean =
    Files.isDirectory(path, NOFOLLOW_LINKS) &&
        path.toRealPath() == path &&
        Files.getOwner(path, NOFOLLOW_LINKS) == owner

private fun ownedFile(path: Path, owner: UserPrincipal): Boolean {
    val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    return attributes.isRegularFile && Files.getOwner(path, NOFOLLOW_LINKS) == owner
}
