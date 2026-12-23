package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.coordinator.CoordinatorOperationalLimits
import io.github.amichne.kast.coordinator.SemanticCoordinatorPeer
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

internal enum class CoordinatorSocketPathFailure {
    NOT_ABSOLUTE,
    NOT_NORMALIZED,
    TOO_LONG,
    ALIAS_REJECTED,
    UPSTREAM_DIRECTORY_REJECTED,
}

internal sealed interface CoordinatorSocketRoute {
    data object Canonical : CoordinatorSocketRoute

    data class Aliased(val receipt: io.github.amichne.kast.coordinator.CoordinatorEndpointAliasReceipt) :
        CoordinatorSocketRoute

    data class PrivateUpstream(val receipt: io.github.amichne.kast.coordinator.CoordinatorUpstreamDirectoryReceipt) :
        CoordinatorSocketRoute
}

internal class CoordinatorSocketPath
private constructor(
    val path: Path,
    val physicalPath: Path,
    val route: CoordinatorSocketRoute,
) {
    internal fun revalidate(): Validation<CoordinatorSocketPath, CoordinatorSocketPathFailure> =
        when (val proof = route) {
            CoordinatorSocketRoute.Canonical -> Validation.validated(this)
            is CoordinatorSocketRoute.Aliased ->
                when (proof.receipt.validate()) {
                    is Validation.Validated -> Validation.validated(this)
                    is Validation.Rejected -> Validation.rejected(CoordinatorSocketPathFailure.ALIAS_REJECTED)
                }
            is CoordinatorSocketRoute.PrivateUpstream ->
                when (proof.receipt.validate()) {
                    is Validation.Validated -> Validation.validated(this)
                    is Validation.Rejected ->
                        Validation.rejected(CoordinatorSocketPathFailure.UPSTREAM_DIRECTORY_REJECTED)
                }
        }

    override fun equals(other: Any?): Boolean =
        other is CoordinatorSocketPath && path == other.path && physicalPath == other.physicalPath

    override fun hashCode(): Int = 31 * path.hashCode() + physicalPath.hashCode()

    companion object {
        internal fun admit(candidate: Path): Validation<CoordinatorSocketPath, CoordinatorSocketPathFailure> =
            when {
                !candidate.isAbsolute -> Validation.rejected(CoordinatorSocketPathFailure.NOT_ABSOLUTE)
                candidate.normalize() != candidate -> Validation.rejected(CoordinatorSocketPathFailure.NOT_NORMALIZED)
                candidate.toString().toByteArray(StandardCharsets.UTF_8).size > MAXIMUM_UNIX_SOCKET_PATH_BYTES ->
                    Validation.rejected(CoordinatorSocketPathFailure.TOO_LONG)
                else ->
                    Validation.validated(CoordinatorSocketPath(candidate, candidate, CoordinatorSocketRoute.Canonical))
            }

        /** Creation happens only at the explicit installed-server startup boundary. */
        internal fun prepareInstalled(
            physicalSocket: Path
        ): Validation<CoordinatorSocketPath, CoordinatorSocketPathFailure> {
            when (val direct = admit(physicalSocket)) {
                is Validation.Validated -> return direct
                is Validation.Rejected ->
                    if (direct.failures.toList() != listOf(CoordinatorSocketPathFailure.TOO_LONG)) return direct
            }
            if (physicalSocket.fileName.toString() !in setOf("c.sock", "u.sock")) {
                return Validation.rejected(CoordinatorSocketPathFailure.ALIAS_REJECTED)
            }
            if (physicalSocket.fileName.toString() == "u.sock") {
                return when (
                    val directory =
                        io.github.amichne.kast.coordinator.CoordinatorUpstreamDirectories.prepare(physicalSocket.parent)
                ) {
                    is Validation.Rejected ->
                        Validation.rejected(CoordinatorSocketPathFailure.UPSTREAM_DIRECTORY_REJECTED)
                    is Validation.Validated -> {
                        val path = directory.value.directory.path.resolve(physicalSocket.fileName)
                        when (val admitted = admit(path)) {
                            is Validation.Rejected -> admitted
                            is Validation.Validated ->
                                Validation.validated(
                                    CoordinatorSocketPath(
                                        admitted.value.path,
                                        admitted.value.physicalPath,
                                        CoordinatorSocketRoute.PrivateUpstream(directory.value),
                                    )
                                )
                        }
                    }
                }
            }
            return when (
                val alias = io.github.amichne.kast.coordinator.CoordinatorEndpointAliases.prepare(physicalSocket.parent)
            ) {
                is Validation.Rejected -> Validation.rejected(CoordinatorSocketPathFailure.ALIAS_REJECTED)
                is Validation.Validated ->
                    Validation.validated(
                        CoordinatorSocketPath(
                            alias.value.alias.resolve(physicalSocket.fileName),
                            physicalSocket,
                            CoordinatorSocketRoute.Aliased(alias.value),
                        )
                    )
            }
        }

        /** External observation reconstructs only a declared exact ownership receipt. */
        internal fun observe(candidate: Path): Validation<CoordinatorSocketPath, CoordinatorSocketPathFailure> {
            if (!io.github.amichne.kast.coordinator.CoordinatorEndpointAliases.isReservedSocket(candidate))
                return admit(candidate)
            return when (val alias = io.github.amichne.kast.coordinator.CoordinatorEndpointAliases.observe(candidate)) {
                is Validation.Rejected -> Validation.rejected(CoordinatorSocketPathFailure.ALIAS_REJECTED)
                is Validation.Validated ->
                    Validation.validated(
                        CoordinatorSocketPath(
                            candidate,
                            alias.value.physicalDirectory.resolve(candidate.fileName),
                            CoordinatorSocketRoute.Aliased(alias.value),
                        )
                    )
            }
        }
    }
}

internal enum class KtorCoordinatorServerFailure {
    INVALID_LIMIT,
    INVOCATION_STORE_REJECTED,
    SOCKET_PARENT_REJECTED,
    SOCKET_PATH_OWNED,
    SOCKET_PATH_REJECTED,
    SERVER_START_REJECTED,
    SOCKET_IDENTITY_REJECTED,
}

internal sealed interface KtorCoordinatorServerStart {
    data class Started(val server: KtorCoordinatorServer) : KtorCoordinatorServerStart

    data class Rejected(val failure: KtorCoordinatorServerFailure) : KtorCoordinatorServerStart
}

internal class KtorCoordinatorServer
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
                    gracePeriodMillis = CoordinatorOperationalLimits.serverShutdownGrace.value,
                    timeoutMillis = CoordinatorOperationalLimits.serverShutdown.value,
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
            socket: CoordinatorSocketPath,
            runtimeControl: CoordinatorControl,
        ): KtorCoordinatorServerStart = startTransport(socket, runtimeControl)

        private suspend fun startTransport(
            socket: CoordinatorSocketPath,
            runtimeControl: CoordinatorControl,
        ): KtorCoordinatorServerStart {
            val ownershipLease =
                when (val acquisition = UnixSocketPathOwnership.acquireLease(socket)) {
                    is UnixSocketOwnershipLeaseAcquisition.Acquired -> acquisition.lease
                    UnixSocketOwnershipLeaseAcquisition.Owned ->
                        return KtorCoordinatorServerStart.Rejected(KtorCoordinatorServerFailure.SOCKET_PATH_OWNED)
                    UnixSocketOwnershipLeaseAcquisition.Rejected ->
                        return KtorCoordinatorServerStart.Rejected(KtorCoordinatorServerFailure.SOCKET_PATH_REJECTED)
                    UnixSocketOwnershipLeaseAcquisition.ParentRejected ->
                        return KtorCoordinatorServerStart.Rejected(KtorCoordinatorServerFailure.SOCKET_PARENT_REJECTED)
                }
            when (UnixSocketPathOwnership.prepare(socket)) {
                UnixSocketPathPreparation.PREPARED -> Unit
                UnixSocketPathPreparation.OWNED ->
                    return rejectedAfterLease(
                        ownershipLease,
                        KtorCoordinatorServerFailure.SOCKET_PATH_OWNED,
                    )
                UnixSocketPathPreparation.REJECTED ->
                    return rejectedAfterLease(
                        ownershipLease,
                        KtorCoordinatorServerFailure.SOCKET_PATH_REJECTED,
                    )
                UnixSocketPathPreparation.PARENT_REJECTED ->
                    return rejectedAfterLease(
                        ownershipLease,
                        KtorCoordinatorServerFailure.SOCKET_PARENT_REJECTED,
                    )
            }
            val engine =
                embeddedServer(
                    factory = CIO,
                    configure = { unixConnector(socket.path.toString()) },
                    module = {
                        install(WebSockets) {
                            maxFrameSize = CoordinatorOperationalLimits.maximumMessageBytes.toLong()
                        }
                        routing { coordinatorRoutes(runtimeControl) }
                    },
                )
            try {
                if (socket.revalidate() is Validation.Rejected) {
                    return rejectedAfterLease(ownershipLease, KtorCoordinatorServerFailure.SOCKET_PARENT_REJECTED)
                }
                engine.startSuspend(wait = false)
                Files.setPosixFilePermissions(
                    socket.physicalPath,
                    PosixFilePermissions.fromString("rw-------"),
                )
            } catch (_: Exception) {
                engine.stopSuspend(
                    gracePeriodMillis = 0,
                    timeoutMillis = CoordinatorOperationalLimits.serverFailedStartupShutdown.value,
                )
                ownershipLease.close()
                return KtorCoordinatorServerStart.Rejected(KtorCoordinatorServerFailure.SERVER_START_REJECTED)
            }
            val owned =
                when (val captured = UnixSocketPathOwnership.capture(socket)) {
                    is Refinement.Refined -> captured.value
                    is Refinement.Rejected -> {
                        engine.stopSuspend(
                            gracePeriodMillis = 0,
                            timeoutMillis = CoordinatorOperationalLimits.serverFailedStartupShutdown.value,
                        )
                        ownershipLease.close()
                        return KtorCoordinatorServerStart.Rejected(
                            KtorCoordinatorServerFailure.SOCKET_IDENTITY_REJECTED
                        )
                    }
                }
            return KtorCoordinatorServerStart.Started(
                KtorCoordinatorServer(engine, owned, ownershipLease, runtimeControl)
            )
        }

        private fun rejectedAfterLease(
            lease: UnixSocketOwnershipLease,
            failure: KtorCoordinatorServerFailure,
        ): KtorCoordinatorServerStart.Rejected {
            lease.close()
            return KtorCoordinatorServerStart.Rejected(failure)
        }
    }
}
