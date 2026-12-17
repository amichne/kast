package io.github.amichne.kast.platform.filesystem

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class SocketLeaseFilesTest {
    @Test
    fun `an exclusive private lease releases exactly once`(@TempDir temporary: Path) {
        val socket = temporary.toRealPath().resolve("run/c.sock")
        val first = acquire(socket)
        first.use {
            assertEquals(UnixSocketOwnershipLeaseAcquisition.Owned, SocketLeaseFiles.acquireLease(socket))
            assertFalse(Files.exists(socket))
            assertEquals(
                PosixFilePermissions.fromString("rw-------"),
                Files.getPosixFilePermissions(socket.resolveSibling("c.sock.lock")),
            )
        }
        acquire(socket).use {
            first.close()
            assertEquals(UnixSocketOwnershipLeaseAcquisition.Owned, SocketLeaseFiles.acquireLease(socket))
        }
    }

    @Test
    fun `a linked parent or lock never replaces the target`(@TempDir temporary: Path) {
        val root = temporary.toRealPath()
        val other = Files.createDirectory(root.resolve("other"))
        val linked = Files.createSymbolicLink(root.resolve("link"), other)
        assertEquals(
            UnixSocketOwnershipLeaseAcquisition.ParentRejected,
            SocketLeaseFiles.acquireLease(linked.resolve("s")),
        )
        assertFalse(Files.exists(other.resolve("s.lock")))
        val contents = Files.writeString(other.resolve("keep"), "untouched")
        val before = Files.getPosixFilePermissions(contents)
        Files.createSymbolicLink(root.resolve("s.lock"), contents)
        assertEquals(UnixSocketOwnershipLeaseAcquisition.Rejected, SocketLeaseFiles.acquireLease(root.resolve("s")))
        assertEquals("untouched", Files.readString(contents))
        assertEquals(before, Files.getPosixFilePermissions(contents))
    }

    private fun acquire(socket: Path): UnixSocketOwnershipLease =
        assertInstanceOf<UnixSocketOwnershipLeaseAcquisition.Acquired>(SocketLeaseFiles.acquireLease(socket)).lease
}
