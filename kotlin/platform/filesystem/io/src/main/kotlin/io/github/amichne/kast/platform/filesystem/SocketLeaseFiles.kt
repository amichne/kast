package io.github.amichne.kast.platform.filesystem

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicBoolean

sealed interface UnixSocketOwnershipLeaseAcquisition {
    data class Acquired(val lease: UnixSocketOwnershipLease) : UnixSocketOwnershipLeaseAcquisition

    data object Owned : UnixSocketOwnershipLeaseAcquisition

    data object Rejected : UnixSocketOwnershipLeaseAcquisition

    data object ParentRejected : UnixSocketOwnershipLeaseAcquisition
}

/** Process-lifetime proof that one coordinator alone may prepare and own a public socket path. */
class UnixSocketOwnershipLease
internal constructor(
    private val channel: FileChannel,
    private val lock: FileLock,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            lock.release()
        } catch (_: IOException) {
            // Closing the channel below still releases an operating-system-owned lock.
        } finally {
            try {
                channel.close()
            } catch (_: IOException) {
                // The lease is already unusable after close begins.
            }
        }
    }
}

object SocketLeaseFiles {
    fun acquireLease(socketPath: Path): UnixSocketOwnershipLeaseAcquisition {
        if (!socketPath.isAbsolute || socketPath.normalize() != socketPath)
            return UnixSocketOwnershipLeaseAcquisition.ParentRejected
        val parent = socketPath.parent ?: return UnixSocketOwnershipLeaseAcquisition.ParentRejected
        try {
            Files.createDirectories(
                parent,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
            )
            if (parent.toRealPath() != parent || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
                return UnixSocketOwnershipLeaseAcquisition.ParentRejected
            }
            val lockPath = socketPath.resolveSibling("${socketPath.fileName}.lock")
            val channel =
                try {
                    FileChannel.open(
                        lockPath,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS,
                    )
                } catch (_: IOException) {
                    return UnixSocketOwnershipLeaseAcquisition.Rejected
                } catch (_: UnsupportedOperationException) {
                    return UnixSocketOwnershipLeaseAcquisition.Rejected
                } catch (_: SecurityException) {
                    return UnixSocketOwnershipLeaseAcquisition.Rejected
                }
            return acquireOpenedLease(channel, lockPath)
        } catch (_: IOException) {
            return UnixSocketOwnershipLeaseAcquisition.Rejected
        } catch (_: UnsupportedOperationException) {
            return UnixSocketOwnershipLeaseAcquisition.Rejected
        } catch (_: SecurityException) {
            return UnixSocketOwnershipLeaseAcquisition.Rejected
        }
    }

    private fun acquireOpenedLease(
        channel: FileChannel,
        lockPath: Path,
    ): UnixSocketOwnershipLeaseAcquisition =
        try {
            val attributes =
                Files.readAttributes(
                    lockPath,
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
            if (!attributes.isRegularFile || attributes.isSymbolicLink) {
                channel.close()
                UnixSocketOwnershipLeaseAcquisition.Rejected
            } else {
                Files.setPosixFilePermissions(
                    lockPath,
                    PosixFilePermissions.fromString("rw-------"),
                )
                val lock =
                    try {
                        channel.tryLock()
                    } catch (_: OverlappingFileLockException) {
                        null
                    }
                if (lock == null) {
                    channel.close()
                    UnixSocketOwnershipLeaseAcquisition.Owned
                } else {
                    UnixSocketOwnershipLeaseAcquisition.Acquired(UnixSocketOwnershipLease(channel, lock))
                }
            }
        } catch (_: IOException) {
            closeRejectedChannel(channel)
        } catch (_: UnsupportedOperationException) {
            closeRejectedChannel(channel)
        } catch (_: SecurityException) {
            closeRejectedChannel(channel)
        }

    private fun closeRejectedChannel(channel: FileChannel): UnixSocketOwnershipLeaseAcquisition {
        try {
            channel.close()
        } catch (_: IOException) {
            // The rejected acquisition carries no usable ownership proof.
        }
        return UnixSocketOwnershipLeaseAcquisition.Rejected
    }
}
