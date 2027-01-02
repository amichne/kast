package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.io.IOException
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Only an exclusively locked, unchanged endpoint can be retired. Its recorded process cannot execute, or a sudden stop
 * left no record of an owner.
 */
internal object HostedEndpointReclamation {
    fun prepare(
        directory: Path,
        root: CanonicalWorkspaceRoot,
        lock: FileLock,
        observer: HostedEndpointObserver,
    ): Refinement<Unit, HostedEndpointFailure> {
        val socket = directory.resolve("host.sock")
        val descriptor = directory.resolve("endpoint.json")
        if (!Files.exists(socket, NOFOLLOW_LINKS) && !Files.exists(descriptor, NOFOLLOW_LINKS))
            return Refinement.Refined(Unit)
        observer.observe(HostedEndpointStage.RECLAMATION_ADMISSION, HostedEndpointOutcome.STARTED)
        return try {
            when (val admitted = DeadHostedEndpoint.admit(directory, root, lock, observer)) {
                is Refinement.Rejected -> reject(observer)
                is Refinement.Refined -> {
                    observer.observe(HostedEndpointStage.RECLAMATION_ADMISSION, HostedEndpointOutcome.COMPLETED)
                    observer.observe(HostedEndpointStage.RECLAMATION_RETIREMENT, HostedEndpointOutcome.STARTED)
                    when (val retired = admitted.value.retire(lock)) {
                        is Refinement.Refined -> {
                            observer.observe(
                                HostedEndpointStage.RECLAMATION_RETIREMENT,
                                HostedEndpointOutcome.COMPLETED,
                            )
                            retired
                        }
                        is Refinement.Rejected -> {
                            observer.rejected(HostedEndpointStage.RECLAMATION_RETIREMENT, retired.failure)
                            retired
                        }
                    }
                }
            }
        } catch (_: IOException) {
            reject(observer)
        } catch (_: SecurityException) {
            reject(observer)
        }
    }

    private fun reject(observer: HostedEndpointObserver): Refinement.Rejected<HostedEndpointFailure> {
        observer.rejected(HostedEndpointStage.RECLAMATION_ADMISSION, HostedEndpointFailure.OWNERSHIP_CONFLICT)
        return Refinement.Rejected(HostedEndpointFailure.OWNERSHIP_CONFLICT)
    }
}

/** Captures physical file identities and the proof that no process serves them together. */
internal class DeadHostedEndpoint
private constructor(
    private val directory: HostedEndpointArtifact,
    private val lockFile: HostedEndpointArtifact,
    private val socket: HostedEndpointLeftover,
    private val descriptor: HostedEndpointLeftover,
    private val proof: HostedEndpointExitProof,
) {
    fun retire(lock: FileLock): Refinement<Unit, HostedEndpointFailure> {
        if (!lock.isValid || !proof.holds()) return rejected()
        if (listOf(directory, lockFile).any { it.verify() is Refinement.Rejected }) return rejected()
        if (!socket.unchanged() || !descriptor.unchanged()) return rejected()
        remove(socket)
        if (!descriptor.unchanged()) return rejected()
        remove(descriptor)
        return Refinement.Refined(Unit)
    }

    private fun remove(leftover: HostedEndpointLeftover) =
        when (leftover) {
            is HostedEndpointLeftover.Absent -> Unit
            is HostedEndpointLeftover.Present -> Files.delete(leftover.path)
        }

    companion object {
        fun admit(
            directory: Path,
            root: CanonicalWorkspaceRoot,
            lock: FileLock,
            observer: HostedEndpointObserver,
        ): Refinement<DeadHostedEndpoint, HostedEndpointFailure> {
            if (!lock.isValid) return rejected()
            val parent =
                when (val observed = HostedEndpointArtifact.capture(directory, HostedEndpointArtifactKind.DIRECTORY)) {
                    is Refinement.Refined -> observed.value
                    is Refinement.Rejected -> return observed
                }
            val lockFile =
                when (
                    val observed =
                        HostedEndpointArtifact.capture(directory.resolve("owner.lock"), HostedEndpointArtifactKind.FILE)
                ) {
                    is Refinement.Refined -> observed.value
                    is Refinement.Rejected -> return observed
                }
            val socketPath = directory.resolve("host.sock")
            val descriptorPath = directory.resolve("endpoint.json")
            val socket =
                when (val observed = HostedEndpointLeftover.capture(socketPath, HostedEndpointArtifactKind.SOCKET)) {
                    is Refinement.Refined -> observed.value
                    is Refinement.Rejected -> return observed
                }
            val descriptor =
                when (val observed = HostedEndpointLeftover.capture(descriptorPath, HostedEndpointArtifactKind.FILE)) {
                    is Refinement.Refined -> observed.value
                    is Refinement.Rejected -> return observed
                }
            val proof =
                when (val proved = prove(socket, descriptor, root, observer)) {
                    is Refinement.Refined -> proved.value
                    is Refinement.Rejected -> return proved
                }
            if (listOf(parent, lockFile).any { it.verify() is Refinement.Rejected }) return rejected()
            if (!socket.unchanged() || !descriptor.unchanged()) return rejected()
            return Refinement.Refined(
                DeadHostedEndpoint(
                    directory = parent,
                    lockFile = lockFile,
                    socket = socket,
                    descriptor = descriptor,
                    proof = proof,
                )
            )
        }

        /**
         * An owner binds its socket and then writes its descriptor. A sudden stop between the two leaves no descriptor,
         * and a disk that lost the unwritten content leaves an empty one. The owner had the exclusive lock from before
         * the bind until it ended, so the lock of the caller proves the exit. Any other content must name the exited
         * owner.
         */
        private fun prove(
            socket: HostedEndpointLeftover,
            descriptor: HostedEndpointLeftover,
            root: CanonicalWorkspaceRoot,
            observer: HostedEndpointObserver,
        ): Refinement<HostedEndpointExitProof, HostedEndpointFailure> =
            when (descriptor) {
                is HostedEndpointLeftover.Present if descriptor.artifact.size > 0 ->
                    when (val parsed = readOwner(descriptor.path, root, socket.path, observer)) {
                        is Refinement.Refined -> Refinement.Refined(HostedEndpointExitProof.ExitedOwner(parsed.value))
                        is Refinement.Rejected -> parsed
                    }
                is HostedEndpointLeftover.Present,
                is HostedEndpointLeftover.Absent -> Refinement.Refined(HostedEndpointExitProof.NeverPublished)
            }

        private fun readOwner(
            descriptor: Path,
            root: CanonicalWorkspaceRoot,
            socket: Path,
            observer: HostedEndpointObserver,
        ): Refinement<DeadHostedEndpointOwner, HostedEndpointFailure> {
            observer.observe(HostedEndpointStage.RECLAMATION_DESCRIPTOR, HostedEndpointOutcome.STARTED)
            return when (val parsed = DeadHostedEndpointOwner.read(descriptor, root, socket)) {
                is Refinement.Refined -> {
                    observer.observe(HostedEndpointStage.RECLAMATION_DESCRIPTOR, HostedEndpointOutcome.COMPLETED)
                    parsed
                }
                is Refinement.Rejected -> {
                    observer.rejected(HostedEndpointStage.RECLAMATION_DESCRIPTOR, parsed.failure)
                    parsed
                }
            }
        }

        private fun rejected() = Refinement.Rejected(HostedEndpointFailure.OWNERSHIP_CONFLICT)
    }
}

/** One file of an endpoint. A retirement that a sudden stop interrupted can have removed the socket already. */
private sealed interface HostedEndpointLeftover {
    val path: Path

    data class Absent(override val path: Path) : HostedEndpointLeftover

    class Present(val artifact: HostedEndpointArtifact) : HostedEndpointLeftover {
        override val path: Path
            get() = artifact.path
    }

    fun unchanged(): Boolean =
        when (this) {
            is Absent -> Files.notExists(path, NOFOLLOW_LINKS)
            is Present -> artifact.verify() is Refinement.Refined
        }

    companion object {
        fun capture(
            path: Path,
            kind: HostedEndpointArtifactKind,
        ): Refinement<HostedEndpointLeftover, HostedEndpointFailure> =
            if (Files.notExists(path, NOFOLLOW_LINKS)) Refinement.Refined(Absent(path))
            else
                when (val captured = HostedEndpointArtifact.capture(path, kind)) {
                    is Refinement.Refined -> Refinement.Refined(Present(captured.value))
                    is Refinement.Rejected -> captured
                }
    }
}

/** Both forms also need the exclusive lock, which every owner holds while it serves. */
private sealed interface HostedEndpointExitProof {
    fun holds(): Boolean

    class ExitedOwner(private val owner: DeadHostedEndpointOwner) : HostedEndpointExitProof {
        override fun holds(): Boolean = owner.remainsExited()
    }

    /** No record names an owner. The lock alone is the proof. */
    data object NeverPublished : HostedEndpointExitProof {
        override fun holds(): Boolean = true
    }
}
