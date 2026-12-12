package io.github.amichne.kast.platform.sockets

import java.io.IOException
import java.net.ConnectException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

enum class UnixSocketPathPreparation {
    PREPARED,
    OWNED,
    REJECTED,
    PARENT_REJECTED,
}

enum class UnixSocketReachability {
    REACHABLE,
    UNREACHABLE,
    REJECTED,
}

internal fun Path.isAbsoluteAndNormalized(): Boolean = isAbsolute && normalize() == this

object UnixSocketProbe {
    fun prepare(path: Path, transport: Path = path): UnixSocketPathPreparation {
        if (!path.isAbsoluteAndNormalized() || !transport.isAbsoluteAndNormalized())
            return UnixSocketPathPreparation.PARENT_REJECTED
        val parent = path.parent ?: return UnixSocketPathPreparation.PARENT_REJECTED
        try {
            Files.createDirectories(
                parent,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
            )
            if (parent.toRealPath() != parent) return UnixSocketPathPreparation.PARENT_REJECTED
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                return UnixSocketPathPreparation.PREPARED
            }
            if (socketFileKey(path) == null) {
                return UnixSocketPathPreparation.REJECTED
            }
            return when (probe(transport)) {
                UnixSocketReachability.REACHABLE -> UnixSocketPathPreparation.OWNED
                // Connection refusal is liveness evidence, never an ownership grant.
                UnixSocketReachability.UNREACHABLE -> UnixSocketPathPreparation.REJECTED
                UnixSocketReachability.REJECTED -> UnixSocketPathPreparation.REJECTED
            }
        } catch (_: IOException) {
            return UnixSocketPathPreparation.REJECTED
        } catch (_: SecurityException) {
            return UnixSocketPathPreparation.REJECTED
        }
    }

    fun probe(path: Path): UnixSocketReachability {
        val channel =
            try {
                SocketChannel.open(StandardProtocolFamily.UNIX)
            } catch (_: Exception) {
                return UnixSocketReachability.REJECTED
            }
        return channel.use { socket ->
            try {
                // Pending and completed connections both prevent retirement. Never wait for a full accept queue.
                socket.configureBlocking(false)
                socket.connect(UnixDomainSocketAddress.of(path))
                UnixSocketReachability.REACHABLE
            } catch (_: ConnectException) {
                UnixSocketReachability.UNREACHABLE
            } catch (_: IOException) {
                UnixSocketReachability.REJECTED
            } catch (_: SecurityException) {
                UnixSocketReachability.REJECTED
            }
        }
    }
}
