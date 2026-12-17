package io.github.amichne.kast.appserver.runtime

import io.github.amichne.kast.appserver.BrokerOperationalLimits
import io.github.amichne.kast.appserver.SemanticCoordinatorPeer
import io.github.amichne.kast.distribution.managed.endpoint.MAXIMUM_UNIX_SOCKET_PATH_BYTES
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.Validation
import io.github.amichne.kast.platform.filesystem.UnixSocketOwnershipLease
import io.github.amichne.kast.platform.filesystem.UnixSocketOwnershipLeaseAcquisition
import io.github.amichne.kast.platform.sockets.OwnedUnixSocket
import io.github.amichne.kast.platform.sockets.UnixSocketPathPreparation
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.unixConnector
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.websocket.close
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

internal enum class BrokerSocketPathFailure {
    NOT_ABSOLUTE,
    NOT_NORMALIZED,
    TOO_LONG,
    ALIAS_REJECTED,
    UPSTREAM_DIRECTORY_REJECTED,
}

internal sealed interface BrokerSocketRoute {
    data object Canonical : BrokerSocketRoute

    data class Aliased(val receipt: io.github.amichne.kast.appserver.BrokerEndpointAliasReceipt) : BrokerSocketRoute

    data class PrivateUpstream(val receipt: io.github.amichne.kast.appserver.BrokerUpstreamDirectoryReceipt) :
        BrokerSocketRoute
}

internal class BrokerSocketPath
private constructor(
    val path: Path,
    val physicalPath: Path,
    val route: BrokerSocketRoute,
) {
    internal fun revalidate(): Validation<BrokerSocketPath, BrokerSocketPathFailure> =
        when (val proof = route) {
            BrokerSocketRoute.Canonical -> Validation.validated(this)
            is BrokerSocketRoute.Aliased ->
                when (proof.receipt.validate()) {
                    is Validation.Validated -> Validation.validated(this)
                    is Validation.Rejected -> Validation.rejected(BrokerSocketPathFailure.ALIAS_REJECTED)
                }
            is BrokerSocketRoute.PrivateUpstream ->
                when (proof.receipt.validate()) {
                    is Validation.Validated -> Validation.validated(this)
                    is Validation.Rejected -> Validation.rejected(BrokerSocketPathFailure.UPSTREAM_DIRECTORY_REJECTED)
                }
        }

    override fun equals(other: Any?): Boolean =
        other is BrokerSocketPath && path == other.path && physicalPath == other.physicalPath

    override fun hashCode(): Int = 31 * path.hashCode() + physicalPath.hashCode()

    companion object {
        internal fun admit(candidate: Path): Validation<BrokerSocketPath, BrokerSocketPathFailure> =
            when {
                !candidate.isAbsolute -> Validation.rejected(BrokerSocketPathFailure.NOT_ABSOLUTE)
                candidate.normalize() != candidate -> Validation.rejected(BrokerSocketPathFailure.NOT_NORMALIZED)
                candidate.toString().toByteArray(StandardCharsets.UTF_8).size > MAXIMUM_UNIX_SOCKET_PATH_BYTES ->
                    Validation.rejected(BrokerSocketPathFailure.TOO_LONG)
                else -> Validation.validated(BrokerSocketPath(candidate, candidate, BrokerSocketRoute.Canonical))
            }

        /** Creation happens only at the explicit installed-server startup boundary. */
        internal fun prepareInstalled(physicalSocket: Path): Validation<BrokerSocketPath, BrokerSocketPathFailure> {
            when (val direct = admit(physicalSocket)) {
                is Validation.Validated -> return direct
                is Validation.Rejected ->
                    if (direct.failures.toList() != listOf(BrokerSocketPathFailure.TOO_LONG)) return direct
            }
            if (physicalSocket.fileName.toString() !in setOf("c.sock", "u.sock")) {
                return Validation.rejected(BrokerSocketPathFailure.ALIAS_REJECTED)
            }
            if (physicalSocket.fileName.toString() == "u.sock") {
                return when (
                    val directory =
                        io.github.amichne.kast.appserver.BrokerUpstreamDirectories.prepare(physicalSocket.parent)
                ) {
                    is Validation.Rejected -> Validation.rejected(BrokerSocketPathFailure.UPSTREAM_DIRECTORY_REJECTED)
                    is Validation.Validated -> {
                        val path = directory.value.directory.path.resolve(physicalSocket.fileName)
                        when (val admitted = admit(path)) {
                            is Validation.Rejected -> admitted
                            is Validation.Validated ->
                                Validation.validated(
                                    BrokerSocketPath(
                                        admitted.value.path,
                                        admitted.value.physicalPath,
                                        BrokerSocketRoute.PrivateUpstream(directory.value),
                                    )
                                )
                        }
                    }
                }
            }
            return when (
                val alias = io.github.amichne.kast.appserver.BrokerEndpointAliases.prepare(physicalSocket.parent)
            ) {
                is Validation.Rejected -> Validation.rejected(BrokerSocketPathFailure.ALIAS_REJECTED)
                is Validation.Validated ->
                    Validation.validated(
                        BrokerSocketPath(
                            alias.value.alias.resolve(physicalSocket.fileName),
                            physicalSocket,
                            BrokerSocketRoute.Aliased(alias.value),
                        )
                    )
            }
        }

        /** External observation reconstructs only a declared exact ownership receipt. */
        internal fun observe(candidate: Path): Validation<BrokerSocketPath, BrokerSocketPathFailure> {
            if (!io.github.amichne.kast.appserver.BrokerEndpointAliases.isReservedSocket(candidate))
                return admit(candidate)
            return when (val alias = io.github.amichne.kast.appserver.BrokerEndpointAliases.observe(candidate)) {
                is Validation.Rejected -> Validation.rejected(BrokerSocketPathFailure.ALIAS_REJECTED)
                is Validation.Validated ->
                    Validation.validated(
                        BrokerSocketPath(
                            candidate,
                            alias.value.physicalDirectory.resolve(candidate.fileName),
                            BrokerSocketRoute.Aliased(alias.value),
                        )
                    )
            }
        }
    }
}

internal enum class KtorBrokerServerFailure {
    INVALID_LIMIT,
    INVOCATION_STORE_REJECTED,
    SOCKET_PARENT_REJECTED,
    SOCKET_PATH_OWNED,
    SOCKET_PATH_REJECTED,
    SERVER_START_REJECTED,
    SOCKET_IDENTITY_REJECTED,
}

internal sealed interface KtorBrokerServerStart {
    data class Started(val server: KtorBrokerServer) : KtorBrokerServerStart

    data class Rejected(val failure: KtorBrokerServerFailure) : KtorBrokerServerStart
}

internal class KtorBrokerServer
private constructor(
    private val engine: EmbeddedServer<*, *>,
    private val ownedSocket: OwnedUnixSocket,
    private val ownershipLease: UnixSocketOwnershipLease,
    private val runtimeControl: CoordinatorControl,
) {
    internal fun semanticPeer(installationId: String): SemanticCoordinatorPeer? =
        SemanticCoordinatorPeer.capture(ProcessHandle.current(), ownedSocket, installationId)

    internal suspend fun close() {
        try {
            try {
                runtimeControl.drain()
            } finally {
                engine.stopSuspend(
                    gracePeriodMillis = BrokerOperationalLimits.serverShutdownGrace.value,
                    timeoutMillis = BrokerOperationalLimits.serverShutdown.value,
                )
            }
        } finally {
            try {
                ownedSocket.retire()
            } finally {
                ownershipLease.close()
            }
        }
    }

    companion object {
        internal suspend fun startCoordinator(
            socket: BrokerSocketPath,
            runtimeControl: CoordinatorControl,
        ): KtorBrokerServerStart = startTransport(socket, runtimeControl)

        private suspend fun startTransport(
            socket: BrokerSocketPath,
            runtimeControl: CoordinatorControl,
        ): KtorBrokerServerStart {
            val ownershipLease =
                when (val acquisition = UnixSocketPathOwnership.acquireLease(socket)) {
                    is UnixSocketOwnershipLeaseAcquisition.Acquired -> acquisition.lease
                    UnixSocketOwnershipLeaseAcquisition.Owned ->
                        return KtorBrokerServerStart.Rejected(KtorBrokerServerFailure.SOCKET_PATH_OWNED)
                    UnixSocketOwnershipLeaseAcquisition.Rejected ->
                        return KtorBrokerServerStart.Rejected(KtorBrokerServerFailure.SOCKET_PATH_REJECTED)
                    UnixSocketOwnershipLeaseAcquisition.ParentRejected ->
                        return KtorBrokerServerStart.Rejected(KtorBrokerServerFailure.SOCKET_PARENT_REJECTED)
                }
            when (UnixSocketPathOwnership.prepare(socket)) {
                UnixSocketPathPreparation.PREPARED -> Unit
                UnixSocketPathPreparation.OWNED ->
                    return rejectedAfterLease(
                        ownershipLease,
                        KtorBrokerServerFailure.SOCKET_PATH_OWNED,
                    )
                UnixSocketPathPreparation.REJECTED ->
                    return rejectedAfterLease(
                        ownershipLease,
                        KtorBrokerServerFailure.SOCKET_PATH_REJECTED,
                    )
                UnixSocketPathPreparation.PARENT_REJECTED ->
                    return rejectedAfterLease(
                        ownershipLease,
                        KtorBrokerServerFailure.SOCKET_PARENT_REJECTED,
                    )
            }
            val engine =
                embeddedServer(
                    factory = CIO,
                    configure = { unixConnector(socket.path.toString()) },
                    module = {
                        install(WebSockets) {
                            maxFrameSize = BrokerOperationalLimits.maximumMessageBytes.toLong()
                        }
                        routing { coordinatorRoutes(runtimeControl) }
                    },
                )
            try {
                if (socket.revalidate() is Validation.Rejected) {
                    return rejectedAfterLease(ownershipLease, KtorBrokerServerFailure.SOCKET_PARENT_REJECTED)
                }
                engine.startSuspend(wait = false)
                Files.setPosixFilePermissions(
                    socket.physicalPath,
                    PosixFilePermissions.fromString("rw-------"),
                )
            } catch (_: Exception) {
                engine.stopSuspend(
                    gracePeriodMillis = 0,
                    timeoutMillis = BrokerOperationalLimits.serverFailedStartupShutdown.value,
                )
                ownershipLease.close()
                return KtorBrokerServerStart.Rejected(KtorBrokerServerFailure.SERVER_START_REJECTED)
            }
            val owned =
                when (val captured = UnixSocketPathOwnership.capture(socket)) {
                    is Refinement.Refined -> captured.value
                    is Refinement.Rejected -> {
                        engine.stopSuspend(
                            gracePeriodMillis = 0,
                            timeoutMillis = BrokerOperationalLimits.serverFailedStartupShutdown.value,
                        )
                        ownershipLease.close()
                        return KtorBrokerServerStart.Rejected(KtorBrokerServerFailure.SOCKET_IDENTITY_REJECTED)
                    }
                }
            return KtorBrokerServerStart.Started(KtorBrokerServer(engine, owned, ownershipLease, runtimeControl))
        }

        private fun rejectedAfterLease(
            lease: UnixSocketOwnershipLease,
            failure: KtorBrokerServerFailure,
        ): KtorBrokerServerStart.Rejected {
            lease.close()
            return KtorBrokerServerStart.Rejected(failure)
        }
    }
}
