package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.protocol.ThreadBindingOwner
import io.github.amichne.kast.coordinator.runtime.CoordinatorSocketPath
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.managed.endpoint.CoordinatorSocketEvidence
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.Validation
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import kotlinx.serialization.SerializationException

internal enum class SemanticPublicationRejection {
    INSTALLATION_FENCED,
    OWNERSHIP_REJECTED,
    SOCKET_UNRECORDED,
    STARTUP_REJECTED;

    fun workerFailure(): WorkerControlFailure =
        when (this) {
            INSTALLATION_FENCED -> WorkerControlFailure.LIFECYCLE_TRANSITION
            SOCKET_UNRECORDED,
            OWNERSHIP_REJECTED -> WorkerControlFailure.IDENTITY_REJECTED
            STARTUP_REJECTED -> WorkerControlFailure.STARTUP_REJECTED
        }

    fun startupFailure(): SemanticCoordinatorStartupFailure =
        when (this) {
            INSTALLATION_FENCED -> SemanticCoordinatorStartupFailure.InstallationFenced
            OWNERSHIP_REJECTED -> SemanticCoordinatorStartupFailure.OwnershipRejected
            SOCKET_UNRECORDED -> SemanticCoordinatorStartupFailure.SocketUnrecorded
            STARTUP_REJECTED -> SemanticCoordinatorStartupFailure.StartupRejected
        }

    fun serviceFailure(): PersistentCoordinatorServiceFailure =
        when (this) {
            INSTALLATION_FENCED -> PersistentCoordinatorServiceFailure.DISABLED
            SOCKET_UNRECORDED -> PersistentCoordinatorServiceFailure.SOCKET_UNRECORDED
            OWNERSHIP_REJECTED,
            STARTUP_REJECTED -> PersistentCoordinatorServiceFailure.READINESS_REJECTED
        }
}

/** File-level publication facts for one installation; a status exchange follows only for [Published]. */
internal sealed interface SemanticPublicationState {
    /** Neither a readiness document nor a socket exists; a submission may start the first generation. */
    data object Missing : SemanticPublicationState

    /**
     * This installation's service is publishing [generation] from a live or unrecorded startup process; clients wait
     * for it instead of submitting.
     */
    data class Starting(val generation: String) : SemanticPublicationState

    class Published internal constructor(val publication: SemanticPublication) : SemanticPublicationState

    /** This installation's ready or starting publication whose recorded process incarnation provably exited. */
    class Stale
    internal constructor(
        val installation: Path,
        val path: Path,
        val document: CoordinatorServiceStateDocument,
        val socket: StaleSocket,
    ) : SemanticPublicationState

    data class Rejected(val rejection: SemanticPublicationRejection) : SemanticPublicationState

    companion object {
        fun inspect(installation: Path, path: Path, executable: Path): SemanticPublicationState {
            if (InstallationLifecycleFence.observe(installation) != InstallationLifecycleStartAdmission.AVAILABLE)
                return Rejected(SemanticPublicationRejection.INSTALLATION_FENCED)
            return inspectOwned(installation, path, executable)
        }

        fun inspectOwned(installation: Path, path: Path, executable: Path): SemanticPublicationState =
            inspectOwned(
                installation = installation,
                path = path,
                executable = executable,
                observeSocket = { CoordinatorSocketEvidence.observe(installation, null) },
            )

        /**
         * A starting service writes its record before it binds the socket. So a socket without a record needs a second
         * look at the record, which the service can have written after the first look.
         */
        internal fun inspectOwned(
            installation: Path,
            path: Path,
            executable: Path,
            observeSocket: () -> CoordinatorSocketEvidence,
        ): SemanticPublicationState =
            when (val read = privateDocument(installation, path)) {
                PrivateServiceDocument.Unadmitted -> Rejected(SemanticPublicationRejection.OWNERSHIP_REJECTED)
                is PrivateServiceDocument.Admitted ->
                    inspectDocument(
                        installation = installation,
                        path = path,
                        executable = executable,
                        document = read.document,
                    )
                PrivateServiceDocument.Absent -> {
                    val unrecorded = withoutSocketRecord(observeSocket(), Missing)
                    if (unrecorded == Missing) return Missing
                    val later = privateDocument(installation, path) as? PrivateServiceDocument.Admitted
                    later?.let { recorded ->
                        inspectDocument(
                            installation = installation,
                            path = path,
                            executable = executable,
                            document = recorded.document,
                        )
                    } ?: unrecorded
                }
            }

        private fun inspectDocument(
            installation: Path,
            path: Path,
            executable: Path,
            document: CoordinatorServiceStateDocument,
        ): SemanticPublicationState {
            if (
                document.schemaVersion != COORDINATOR_SERVICE_STATE_SCHEMA_VERSION ||
                    document.serviceIdentity != semanticServiceIdentity(installation)
            )
                return Rejected(SemanticPublicationRejection.OWNERSHIP_REJECTED)
            return when (document) {
                is CoordinatorServiceStateDocument.Starting -> inspectStarting(installation, path, document)
                is CoordinatorServiceStateDocument.Rejected -> Rejected(SemanticPublicationRejection.STARTUP_REJECTED)
                is CoordinatorServiceStateDocument.Ready -> {
                    val peer = document.semanticPeer ?: return Rejected(SemanticPublicationRejection.OWNERSHIP_REJECTED)
                    when (peer.incarnation()) {
                        SemanticPeerIncarnation.EXITED ->
                            Stale(installation, path, document, StaleSocket.Recorded(peer.socketKey))
                        SemanticPeerIncarnation.UNPROVEN -> Rejected(SemanticPublicationRejection.OWNERSHIP_REJECTED)
                        SemanticPeerIncarnation.LIVE ->
                            SemanticPublication.read(installation, path, document, executable)?.let(::Published)
                                ?: Rejected(SemanticPublicationRejection.OWNERSHIP_REJECTED)
                    }
                }
            }
        }

        private fun withoutSocketRecord(
            socket: CoordinatorSocketEvidence,
            whenAbsent: SemanticPublicationState,
        ): SemanticPublicationState =
            when (socket) {
                CoordinatorSocketEvidence.ABSENT -> whenAbsent
                CoordinatorSocketEvidence.UNRECORDED -> Rejected(SemanticPublicationRejection.SOCKET_UNRECORDED)
                CoordinatorSocketEvidence.MATCH,
                CoordinatorSocketEvidence.MISMATCH,
                CoordinatorSocketEvidence.UNVERIFIED -> Rejected(SemanticPublicationRejection.OWNERSHIP_REJECTED)
            }

        /** A legacy record without startup evidence keeps waiting; an exited startup is stale only without a socket. */
        private fun inspectStarting(
            installation: Path,
            path: Path,
            document: CoordinatorServiceStateDocument.Starting,
        ): SemanticPublicationState =
            when (document.startupProcess?.observe()) {
                null,
                SemanticPeerIncarnation.LIVE -> Starting(document.serviceInstanceId)
                SemanticPeerIncarnation.EXITED ->
                    withoutSocketRecord(
                        CoordinatorSocketEvidence.observe(installation, null),
                        Stale(installation, path, document, StaleSocket.Unrecorded),
                    )
                SemanticPeerIncarnation.UNPROVEN -> Rejected(SemanticPublicationRejection.OWNERSHIP_REJECTED)
            }
    }
}

/** What an exited generation proves about a socket left at the private coordinator path. */
internal sealed interface StaleSocket {
    /** The ready generation published this exact socket file identity. */
    data class Recorded(val key: String) : StaleSocket

    /** The startup exited before publishing a socket identity, so any file at the socket path stays unretired. */
    data object Unrecorded : StaleSocket
}

internal class SemanticPublication
private constructor(
    private val installation: Path,
    private val path: Path,
    private val service: CoordinatorServiceStateDocument.Ready,
    private val executable: Path,
    val socket: CoordinatorSocketPath,
    val peer: SemanticCoordinatorPeer,
    private val owner: ThreadBindingOwner.Installation,
) {
    val generation: String
        get() = service.serviceInstanceId

    val processId: Long
        get() = peer.pid

    fun admits(snapshot: CoordinatorStatusSnapshot): Boolean =
        snapshot.belongsTo(owner, service) &&
            InstallationLifecycleFence.observe(installation) == InstallationLifecycleStartAdmission.AVAILABLE &&
            current()

    fun current(): Boolean =
        (privateDocument(installation, path) as? PrivateServiceDocument.Admitted)?.document == service &&
            privateSocket(installation, socket.physicalPath) &&
            peer.owns(socket, executable)

    companion object {
        fun read(
            installation: Path,
            path: Path,
            service: CoordinatorServiceStateDocument.Ready,
            executable: Path,
        ): SemanticPublication? {
            val peer = service.semanticPeer ?: return null
            val owner =
                when (val admitted = ThreadBindingOwner.admit(peer.installationId, service.serviceInstanceId)) {
                    is Refinement.Rejected -> return null
                    is Refinement.Refined -> admitted.value
                }
            val physical = semanticSocket(installation)
            val endpoint = CoordinatorEndpointAliases.transportPath(physical)
            val socket =
                when (val admitted = CoordinatorSocketPath.observe(endpoint)) {
                    is Validation.Rejected -> return null
                    is Validation.Validated -> admitted.value
                }
            if (socket.physicalPath != physical) return null
            val publication = SemanticPublication(installation, path, service, executable, socket, peer, owner)
            return publication.takeIf { it.current() }
        }
    }
}

private sealed interface PrivateServiceDocument {
    data object Absent : PrivateServiceDocument

    data object Unadmitted : PrivateServiceDocument

    data class Admitted(val document: CoordinatorServiceStateDocument) : PrivateServiceDocument
}

private fun privateDocument(installation: Path, path: Path): PrivateServiceDocument {
    if (!InstallationLayout.of(installation).state.holdsReadiness(path)) return PrivateServiceDocument.Unadmitted
    return try {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return PrivateServiceDocument.Absent
        val owner = Files.getOwner(installation, NOFOLLOW_LINKS)
        if (!ownedReadinessFile(path, owner)) return PrivateServiceDocument.Unadmitted
        val bytes =
            Files.newInputStream(path, NOFOLLOW_LINKS).use {
                it.readNBytes(CoordinatorOperationalLimits.maximumControlStateBytes + 1)
            }
        if (bytes.size > CoordinatorOperationalLimits.maximumControlStateBytes) return PrivateServiceDocument.Unadmitted
        PrivateServiceDocument.Admitted(
            COORDINATOR_SERVICE_STATE_JSON.decodeFromString<CoordinatorServiceStateDocument>(
                bytes.toString(Charsets.UTF_8)
            )
        )
    } catch (_: IOException) {
        PrivateServiceDocument.Unadmitted
    } catch (_: SecurityException) {
        PrivateServiceDocument.Unadmitted
    } catch (_: SerializationException) {
        PrivateServiceDocument.Unadmitted
    } catch (_: IllegalArgumentException) {
        PrivateServiceDocument.Unadmitted
    }
}

private fun ownedReadinessFile(path: Path, owner: UserPrincipal): Boolean =
    ownedDirectory(path.parent, owner) &&
        Files.isRegularFile(path, NOFOLLOW_LINKS) &&
        ownedMode(path, owner, privateFile)

private fun privateSocket(installation: Path, path: Path): Boolean =
    try {
        val owner = Files.getOwner(installation, NOFOLLOW_LINKS)
        ownedDirectory(path.parent, owner) && ownedMode(path, owner, privateFile)
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

private fun ownedDirectory(path: Path, owner: UserPrincipal): Boolean =
    Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path && ownedMode(path, owner, privateDirectory)

private fun ownedMode(path: Path, owner: UserPrincipal, mode: Set<PosixFilePermission>): Boolean =
    Files.getOwner(path, NOFOLLOW_LINKS) == owner && Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) == mode

private val privateDirectory = PosixFilePermissions.fromString("rwx------")
private val privateFile = PosixFilePermissions.fromString("rw-------")

/**
 * The executable that launches the coordinator replaces itself with the installation's Host runtime, so a coordinator
 * peer runs that runtime's `java`, the one this process also runs. An unresolvable runtime matches no peer.
 */
internal fun controlRuntimeExecutable(): Path {
    val java = Path.of(System.getProperty("java.home"), "bin", "java")
    return try {
        java.toRealPath()
    } catch (_: IOException) {
        java
    }
}

private fun semanticSocket(installation: Path): Path = InstallationLayout.of(installation).state.run.coordinatorSocket
