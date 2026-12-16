package io.github.amichne.kast.appserver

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

internal enum class InstalledBrokerServerConfigurationFailure {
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

internal fun InstalledBrokerServerConfigurationFailure.serverFailure(): BrokerServerFailure =
    when (this) {
        InstalledBrokerServerConfigurationFailure.KAST_EXECUTABLE_REJECTED ->
            BrokerServerFailure.KAST_EXECUTABLE_REJECTED
        InstalledBrokerServerConfigurationFailure.USER_HOME_REJECTED -> BrokerServerFailure.USER_HOME_REJECTED
        InstalledBrokerServerConfigurationFailure.CODEX_EXECUTABLE_REJECTED ->
            BrokerServerFailure.CODEX_EXECUTABLE_REJECTED
        InstalledBrokerServerConfigurationFailure.CODEX_HOME_REJECTED -> BrokerServerFailure.CODEX_HOME_REJECTED
        InstalledBrokerServerConfigurationFailure.STATE_DIRECTORY_REJECTED ->
            BrokerServerFailure.STATE_DIRECTORY_REJECTED
        InstalledBrokerServerConfigurationFailure.SOCKET_PATH_REJECTED -> BrokerServerFailure.SOCKET_PATH_REJECTED
        InstalledBrokerServerConfigurationFailure.READINESS_REJECTED -> BrokerServerFailure.READINESS_REJECTED
        InstalledBrokerServerConfigurationFailure.PROVIDER_CONFIGURATION_REJECTED ->
            BrokerServerFailure.PROVIDER_CONFIGURATION_REJECTED
        InstalledBrokerServerConfigurationFailure.PROTOCOL_CONFIGURATION_REJECTED ->
            BrokerServerFailure.PROTOCOL_CONFIGURATION_REJECTED
    }

@JvmInline
internal value class BrokerServiceGeneration private constructor(val value: UUID) {
    override fun toString(): String = value.toString()

    companion object {
        fun fresh(): BrokerServiceGeneration = BrokerServiceGeneration(UUID.randomUUID())
    }
}

internal sealed interface BrokerServiceReadiness {
    data object Standalone : BrokerServiceReadiness

    class Managed
    private constructor(
        val identity: BrokerServiceIdentity,
        val instanceId: BrokerServiceGeneration,
        val path: Path,
        val process: ServiceProcessIncarnation,
    ) : BrokerServiceReadiness {
        companion object {
            internal fun admit(
                identity: String,
                path: Path,
                expected: Path,
            ): Managed? {
                val admittedIdentity = BrokerServiceIdentity.admit(identity) ?: return null
                if (path != expected || !path.isAbsolute || path.normalize() != path) return null
                val process = ServiceProcessIncarnation.capture(ProcessHandle.current()) ?: return null
                return Managed(admittedIdentity, BrokerServiceGeneration.fresh(), path, process)
            }
        }
    }

    fun begin(): BrokerReadinessBeginning =
        when (this) {
            Standalone -> BrokerReadinessBeginning.NotManaged
            is Managed -> beginManagedReadiness(this)
        }

    companion object {
        internal fun admit(
            ownedReadiness: Path,
            environment: Map<String, String>,
        ): BrokerServiceReadinessAdmission {
            val identity = environment["BROKER_SERVICE_IDENTITY"]
            val readinessPath = environment["BROKER_READINESS_FILE"]
            if (identity == null && readinessPath == null) {
                return BrokerServiceReadinessAdmission.Admitted(Standalone)
            }
            if (identity == null || readinessPath == null) return BrokerServiceReadinessAdmission.Rejected
            val path =
                try {
                    Path.of(readinessPath)
                } catch (_: RuntimeException) {
                    return BrokerServiceReadinessAdmission.Rejected
                }
            val managed =
                Managed.admit(
                    identity,
                    path,
                    ownedReadiness,
                ) ?: return BrokerServiceReadinessAdmission.Rejected
            return BrokerServiceReadinessAdmission.Admitted(managed)
        }
    }
}

internal sealed interface BrokerServiceReadinessAdmission {
    data class Admitted(val readiness: BrokerServiceReadiness) : BrokerServiceReadinessAdmission

    data object Rejected : BrokerServiceReadinessAdmission
}

internal sealed interface BrokerReadinessBeginning {
    data object NotManaged : BrokerReadinessBeginning

    data class Begun(val owned: OwnedBrokerServiceReadiness) : BrokerReadinessBeginning

    data object Rejected : BrokerReadinessBeginning
}

internal enum class BrokerReadinessTransition {
    Published,
    Rejected,
}

internal class OwnedBrokerServiceReadiness
private constructor(
    private val managed: BrokerServiceReadiness.Managed,
    private var state: BrokerServiceStateDocument,
    private var fileKey: Any,
) {
    @Synchronized
    internal fun ready(semanticPeer: SemanticCoordinatorPeer? = null): BrokerReadinessTransition =
        transition(
            BrokerServiceStateDocument.Ready(
                BROKER_SERVICE_STATE_SCHEMA_VERSION,
                managed.identity.value,
                managed.instanceId.toString(),
                VENDORED_BROKER_VERSION,
                semanticPeer,
            )
        )

    @Synchronized
    internal fun reject(failure: BrokerServerFailure): BrokerReadinessTransition =
        transition(
            BrokerServiceStateDocument.Rejected(
                BROKER_SERVICE_STATE_SCHEMA_VERSION,
                managed.identity.value,
                managed.instanceId.toString(),
                VENDORED_BROKER_VERSION,
                failure,
            )
        )

    private fun transition(next: BrokerServiceStateDocument): BrokerReadinessTransition {
        val parent = managed.path.parent ?: return BrokerReadinessTransition.Rejected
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
                return BrokerReadinessTransition.Rejected
            }
            writeServiceState(staging, next)
            val stagedKey = admittedServiceStateFileKey(staging, next) ?: return BrokerReadinessTransition.Rejected
            val current =
                Files.readAttributes(
                    managed.path,
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
            if (!current.isRegularFile || current.isSymbolicLink || current.fileKey() != fileKey) {
                return BrokerReadinessTransition.Rejected
            }
            Files.move(
                staging,
                managed.path,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            state = next
            fileKey = stagedKey
            return BrokerReadinessTransition.Published
        } catch (_: AtomicMoveNotSupportedException) {
            return BrokerReadinessTransition.Rejected
        } catch (_: SerializationException) {
            return BrokerReadinessTransition.Rejected
        } catch (_: IllegalArgumentException) {
            return BrokerReadinessTransition.Rejected
        } catch (_: IOException) {
            return BrokerReadinessTransition.Rejected
        } catch (_: SecurityException) {
            return BrokerReadinessTransition.Rejected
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
            managed: BrokerServiceReadiness.Managed,
            state: BrokerServiceStateDocument,
            fileKey: Any,
        ): OwnedBrokerServiceReadiness = OwnedBrokerServiceReadiness(managed, state, fileKey)
    }
}

private fun beginManagedReadiness(managed: BrokerServiceReadiness.Managed): BrokerReadinessBeginning {
    val parent = managed.path.parent ?: return BrokerReadinessBeginning.Rejected
    val staging = parent.resolve(".${managed.path.fileName}.${managed.instanceId}.partial")
    val document =
        BrokerServiceStateDocument.Starting(
            BROKER_SERVICE_STATE_SCHEMA_VERSION,
            managed.identity.value,
            managed.instanceId.toString(),
            VENDORED_BROKER_VERSION,
            managed.process,
        )
    try {
        Files.createDirectories(
            parent,
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
        )
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"))
        if (parent.toRealPath() != parent) return BrokerReadinessBeginning.Rejected
        if (Files.exists(managed.path, LinkOption.NOFOLLOW_LINKS)) {
            return BrokerReadinessBeginning.Rejected
        }
        writeServiceState(staging, document)
        val stagedKey = admittedServiceStateFileKey(staging, document) ?: return BrokerReadinessBeginning.Rejected
        try {
            Files.move(staging, managed.path, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            return BrokerReadinessBeginning.Rejected
        }
        return BrokerReadinessBeginning.Begun(OwnedBrokerServiceReadiness.committed(managed, document, stagedKey))
    } catch (_: IOException) {
        return BrokerReadinessBeginning.Rejected
    } catch (_: SerializationException) {
        return BrokerReadinessBeginning.Rejected
    } catch (_: IllegalArgumentException) {
        return BrokerReadinessBeginning.Rejected
    } catch (_: SecurityException) {
        return BrokerReadinessBeginning.Rejected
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

@Serializable
internal sealed interface BrokerServiceStateDocument {
    val schemaVersion: Int
    val serviceIdentity: String
    val serviceInstanceId: String
    val brokerVersion: String

    @Serializable
    @SerialName("starting")
    data class Starting(
        override val schemaVersion: Int,
        override val serviceIdentity: String,
        override val serviceInstanceId: String,
        override val brokerVersion: String,
        /** The publishing process; absent only in older records, which never prove an abandoned startup. */
        val startupProcess: ServiceProcessIncarnation? = null,
    ) : BrokerServiceStateDocument

    @Serializable
    @SerialName("ready")
    data class Ready(
        override val schemaVersion: Int,
        override val serviceIdentity: String,
        override val serviceInstanceId: String,
        override val brokerVersion: String,
        val semanticPeer: SemanticCoordinatorPeer? = null,
    ) : BrokerServiceStateDocument

    @Serializable
    @SerialName("rejected")
    data class Rejected(
        override val schemaVersion: Int,
        override val serviceIdentity: String,
        override val serviceInstanceId: String,
        override val brokerVersion: String,
        val failure: BrokerServerFailure,
    ) : BrokerServiceStateDocument
}
