package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.Validation
import io.github.amichne.kast.platform.filesystem.SocketLeaseFiles
import io.github.amichne.kast.platform.filesystem.UnixSocketOwnershipLeaseAcquisition
import io.github.amichne.kast.platform.sockets.OwnedUnixSocket
import io.github.amichne.kast.platform.sockets.SocketIdentityFailure
import io.github.amichne.kast.platform.sockets.UnixSocketPathPreparation
import io.github.amichne.kast.platform.sockets.UnixSocketProbe
import java.nio.file.Path

/** Each operation must revalidate the coordinator's route receipts before using a physical entry. */
internal object UnixSocketPathOwnership {
    internal fun acquireLease(socket: CoordinatorSocketPath): UnixSocketOwnershipLeaseAcquisition =
        when (socket.revalidate()) {
            is Validation.Validated -> acquireLease(socket.physicalPath)
            is Validation.Rejected -> UnixSocketOwnershipLeaseAcquisition.ParentRejected
        }

    internal fun prepare(socket: CoordinatorSocketPath): UnixSocketPathPreparation =
        when (socket.revalidate()) {
            is Validation.Validated -> UnixSocketProbe.prepare(socket.physicalPath, socket.path)
            is Validation.Rejected -> UnixSocketPathPreparation.PARENT_REJECTED
        }

    internal fun acquireLease(socketPath: Path): UnixSocketOwnershipLeaseAcquisition =
        SocketLeaseFiles.acquireLease(socketPath)

    internal fun capture(socket: CoordinatorSocketPath): Refinement<OwnedUnixSocket, SocketIdentityFailure> =
        when (socket.revalidate()) {
            is Validation.Validated -> OwnedUnixSocket.capture(socket.physicalPath)
            is Validation.Rejected -> Refinement.Rejected(SocketIdentityFailure.UNPROVEN)
        }

    internal fun capturePublishedAlias(
        socket: CoordinatorSocketPath,
        processPid: Long,
        timeoutMillis: Long,
    ): Refinement<OwnedUnixSocket, SocketIdentityFailure> =
        when (socket.revalidate()) {
            is Validation.Validated ->
                OwnedUnixSocket.capturePublishedAlias(socket.physicalPath, processPid, timeoutMillis)
            is Validation.Rejected -> Refinement.Rejected(SocketIdentityFailure.UNPROVEN)
        }
}
