package io.github.amichne.kast.coordinator

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

internal enum class InstalledCoordinatorServerConfigurationFailure {
    KAST_EXECUTABLE_REJECTED,
    USER_HOME_REJECTED,
    CODEX_EXECUTABLE_REJECTED,
    CODEX_HOME_REJECTED,
    STATE_DIRECTORY_REJECTED,
    SOCKET_PATH_REJECTED,
    READINESS_REJECTED,
    PROVIDER_CONFIGURATION_REJECTED,
    PROTOCOL_CONFIGURATION_REJECTED,
}

internal fun InstalledCoordinatorServerConfigurationFailure.serverFailure(): CoordinatorServerFailure =
    when (this) {
        InstalledCoordinatorServerConfigurationFailure.KAST_EXECUTABLE_REJECTED ->
            CoordinatorServerFailure.KAST_EXECUTABLE_REJECTED
        InstalledCoordinatorServerConfigurationFailure.USER_HOME_REJECTED -> CoordinatorServerFailure.USER_HOME_REJECTED
        InstalledCoordinatorServerConfigurationFailure.CODEX_EXECUTABLE_REJECTED ->
            CoordinatorServerFailure.CODEX_EXECUTABLE_REJECTED
        InstalledCoordinatorServerConfigurationFailure.CODEX_HOME_REJECTED ->
            CoordinatorServerFailure.CODEX_HOME_REJECTED
        InstalledCoordinatorServerConfigurationFailure.STATE_DIRECTORY_REJECTED ->
            CoordinatorServerFailure.STATE_DIRECTORY_REJECTED
        InstalledCoordinatorServerConfigurationFailure.SOCKET_PATH_REJECTED ->
            CoordinatorServerFailure.SOCKET_PATH_REJECTED
        InstalledCoordinatorServerConfigurationFailure.READINESS_REJECTED -> CoordinatorServerFailure.READINESS_REJECTED
        InstalledCoordinatorServerConfigurationFailure.PROVIDER_CONFIGURATION_REJECTED ->
            CoordinatorServerFailure.PROVIDER_CONFIGURATION_REJECTED
        InstalledCoordinatorServerConfigurationFailure.PROTOCOL_CONFIGURATION_REJECTED ->
            CoordinatorServerFailure.PROTOCOL_CONFIGURATION_REJECTED
    }

@JvmInline
internal value class CoordinatorServiceGeneration private constructor(val value: UUID) {
    override fun toString(): String = value.toString()

    companion object {
        fun fresh(): CoordinatorServiceGeneration = CoordinatorServiceGeneration(UUID.randomUUID())
    }
}

internal sealed interface CoordinatorServiceReadiness {
    data object Standalone : CoordinatorServiceReadiness

    class Managed
    private constructor(
        val identity: CoordinatorServiceIdentity,
        val instanceId: CoordinatorServiceGeneration,
        val path: Path,
        val process: ServiceProcessIncarnation,
    ) : CoordinatorServiceReadiness {
        companion object {
            internal fun admit(
                identity: String,
                path: Path,
                expected: Path,
            ): Managed? {
                val admittedIdentity = CoordinatorServiceIdentity.admit(identity) ?: return null
                if (path != expected || !path.isAbsolute || path.normalize() != path) return null
                val process = ServiceProcessIncarnation.capture(ProcessHandle.current()) ?: return null
                return Managed(admittedIdentity, CoordinatorServiceGeneration.fresh(), path, process)
            }
        }
    }

    fun begin(): CoordinatorReadinessBeginning =
        when (this) {
            Standalone -> CoordinatorReadinessBeginning.NotManaged
            is Managed -> beginManagedReadiness(this)
        }

    companion object {
        internal fun admit(
            ownedReadiness: Path,
            environment: Map<String, String>,
        ): CoordinatorServiceReadinessAdmission {
            val identity = environment["BROKER_SERVICE_IDENTITY"]
            val readinessPath = environment["BROKER_READINESS_FILE"]
            if (identity == null && readinessPath == null) {
                return CoordinatorServiceReadinessAdmission.Admitted(Standalone)
            }
            if (identity == null || readinessPath == null) return CoordinatorServiceReadinessAdmission.Rejected
            val path =
                try {
                    Path.of(readinessPath)
                } catch (_: RuntimeException) {
                    return CoordinatorServiceReadinessAdmission.Rejected
                }
            val managed =
                Managed.admit(
                    identity,
                    path,
                    ownedReadiness,
                ) ?: return CoordinatorServiceReadinessAdmission.Rejected
            return CoordinatorServiceReadinessAdmission.Admitted(managed)
        }
    }
}

internal sealed interface CoordinatorServiceReadinessAdmission {
    data class Admitted(val readiness: CoordinatorServiceReadiness) : CoordinatorServiceReadinessAdmission

    data object Rejected : CoordinatorServiceReadinessAdmission
}

internal sealed interface CoordinatorReadinessBeginning {
    data object NotManaged : CoordinatorReadinessBeginning

    data class Begun(val owned: OwnedCoordinatorServiceReadiness) : CoordinatorReadinessBeginning

    data object Rejected : CoordinatorReadinessBeginning
}

internal enum class CoordinatorReadinessTransition {
    Published,
    Rejected,
}

internal class OwnedCoordinatorServiceReadiness
private constructor(
    private val managed: CoordinatorServiceReadiness.Managed,
    private var state: CoordinatorServiceStateDocument,
    private var fileKey: Any,
) {
    @Synchronized
    internal fun ready(semanticPeer: SemanticCoordinatorPeer? = null): CoordinatorReadinessTransition =
        transition(
            CoordinatorServiceStateDocument.Ready(
                COORDINATOR_SERVICE_STATE_SCHEMA_VERSION,
                managed.identity.value,
                managed.instanceId.toString(),
                COORDINATOR_VERSION,
                semanticPeer,
            )
        )

    @Synchronized
    internal fun reject(failure: CoordinatorServerFailure): CoordinatorReadinessTransition =
        transition(
            CoordinatorServiceStateDocument.Rejected(
                COORDINATOR_SERVICE_STATE_SCHEMA_VERSION,
                managed.identity.value,
                managed.instanceId.toString(),
                COORDINATOR_VERSION,
                failure,
            )
        )

    private fun transition(next: CoordinatorServiceStateDocument): CoordinatorReadinessTransition {
        val parent = managed.path.parent ?: return CoordinatorReadinessTransition.Rejected
        val staging = parent.resolve(".${managed.path.fileName}.${UUID.randomUUID()}.partial")
        try {
            val original =
                Files.readAttributes(
                    managed.path,
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
            if (
                !original.isRegularFile ||
                    original.isSymbolicLink ||
                    original.fileKey() != fileKey ||
                    readServiceState(managed.path) != state
            ) {
                return CoordinatorReadinessTransition.Rejected
            }
            writeServiceState(staging, next)
            val stagedKey = admittedServiceStateFileKey(staging, next) ?: return CoordinatorReadinessTransition.Rejected
            val current =
                Files.readAttributes(
                    managed.path,
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
            if (!current.isRegularFile || current.isSymbolicLink || current.fileKey() != fileKey) {
                return CoordinatorReadinessTransition.Rejected
            }
            Files.move(
                staging,
                managed.path,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            state = next
            fileKey = stagedKey
            return CoordinatorReadinessTransition.Published
        } catch (_: AtomicMoveNotSupportedException) {
            return CoordinatorReadinessTransition.Rejected
        } catch (_: SerializationException) {
            return CoordinatorReadinessTransition.Rejected
        } catch (_: IllegalArgumentException) {
            return CoordinatorReadinessTransition.Rejected
        } catch (_: IOException) {
            return CoordinatorReadinessTransition.Rejected
        } catch (_: SecurityException) {
            return CoordinatorReadinessTransition.Rejected
        } finally {
            try {
                Files.deleteIfExists(staging)
            } catch (_: IOException) {
                // A partial document is never authoritative.
            } catch (_: SecurityException) {
                // A partial document is never authoritative.
            }
        }
    }

    @Synchronized
    internal fun retire() {
        try {
            val attributes =
                Files.readAttributes(
                    managed.path,
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
            if (!attributes.isRegularFile || attributes.isSymbolicLink || attributes.fileKey() != fileKey) {
                return
            }
            if (readServiceState(managed.path) == state) {
                Files.delete(managed.path)
            }
        } catch (_: RuntimeException) {
            return
        } catch (_: IOException) {
            return
        } catch (_: SecurityException) {
            return
        }
    }

    companion object {
        internal fun committed(
            managed: CoordinatorServiceReadiness.Managed,
            state: CoordinatorServiceStateDocument,
            fileKey: Any,
        ): OwnedCoordinatorServiceReadiness = OwnedCoordinatorServiceReadiness(managed, state, fileKey)
    }
}

private fun beginManagedReadiness(managed: CoordinatorServiceReadiness.Managed): CoordinatorReadinessBeginning {
    val parent = managed.path.parent ?: return CoordinatorReadinessBeginning.Rejected
    val staging = parent.resolve(".${managed.path.fileName}.${managed.instanceId}.partial")
    val document =
        CoordinatorServiceStateDocument.Starting(
            COORDINATOR_SERVICE_STATE_SCHEMA_VERSION,
            managed.identity.value,
            managed.instanceId.toString(),
            COORDINATOR_VERSION,
            managed.process,
        )
    try {
        Files.createDirectories(
            parent,
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
        )
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"))
        if (parent.toRealPath() != parent) return CoordinatorReadinessBeginning.Rejected
        if (Files.exists(managed.path, LinkOption.NOFOLLOW_LINKS)) {
            return CoordinatorReadinessBeginning.Rejected
        }
        writeServiceState(staging, document)
        val stagedKey = admittedServiceStateFileKey(staging, document) ?: return CoordinatorReadinessBeginning.Rejected
        try {
            Files.move(staging, managed.path, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            return CoordinatorReadinessBeginning.Rejected
        }
        return CoordinatorReadinessBeginning.Begun(
            OwnedCoordinatorServiceReadiness.committed(managed, document, stagedKey)
        )
    } catch (_: IOException) {
        return CoordinatorReadinessBeginning.Rejected
    } catch (_: SerializationException) {
        return CoordinatorReadinessBeginning.Rejected
    } catch (_: IllegalArgumentException) {
        return CoordinatorReadinessBeginning.Rejected
    } catch (_: SecurityException) {
        return CoordinatorReadinessBeginning.Rejected
    } finally {
        try {
            Files.deleteIfExists(staging)
        } catch (_: IOException) {
            // The publication result already fails closed; stale staging is never authoritative.
        } catch (_: SecurityException) {
            // The publication result already fails closed; stale staging is never authoritative.
        }
    }
}

/** Releases since 0.55.2 write the record’s version field as `brokerVersion`. The upgrade reads those records. */
@Serializable
internal sealed interface CoordinatorServiceStateDocument {
    val schemaVersion: Int
    val serviceIdentity: String
    val serviceInstanceId: String
    val coordinatorVersion: String

    @Serializable
    @SerialName("starting")
    data class Starting(
        override val schemaVersion: Int,
        override val serviceIdentity: String,
        override val serviceInstanceId: String,
        @SerialName("brokerVersion") override val coordinatorVersion: String,
        /** The publishing process; absent only in older records, which never prove an abandoned startup. */
        val startupProcess: ServiceProcessIncarnation? = null,
    ) : CoordinatorServiceStateDocument

    @Serializable
    @SerialName("ready")
    data class Ready(
        override val schemaVersion: Int,
        override val serviceIdentity: String,
        override val serviceInstanceId: String,
        @SerialName("brokerVersion") override val coordinatorVersion: String,
        val semanticPeer: SemanticCoordinatorPeer? = null,
    ) : CoordinatorServiceStateDocument

    @Serializable
    @SerialName("rejected")
    data class Rejected(
        override val schemaVersion: Int,
        override val serviceIdentity: String,
        override val serviceInstanceId: String,
        @SerialName("brokerVersion") override val coordinatorVersion: String,
        val failure: CoordinatorServerFailure,
    ) : CoordinatorServiceStateDocument
}
