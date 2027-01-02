package io.github.amichne.kast.platform.sockets

import io.github.amichne.kast.kernel.Refinement
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class SocketIdentityTest {
    @Test
    fun `a FIFO and a device are special files but not Unix sockets`(@TempDir root: Path) {
        val pipe = root.resolve("pipe")
        val fifo = ProcessBuilder("mkfifo", pipe.toString()).start()
        try {
            assertTrue(fifo.waitFor(10, TimeUnit.SECONDS))
            assertEquals(0, fifo.exitValue())
        } finally {
            if (fifo.isAlive) fifo.destroyForcibly()
        }
        for (path in listOf(pipe, Path.of("/dev/null"))) {
            val before = Files.getAttribute(path, "unix:ino", NOFOLLOW_LINKS)
            assertEquals(Refinement.Rejected(SocketIdentityFailure.UNPROVEN), OwnedUnixSocket.capture(path))
            assertEquals(before, Files.getAttribute(path, "unix:ino", NOFOLLOW_LINKS))
        }
        assertEquals(UnixSocketPathPreparation.REJECTED, UnixSocketProbe.prepare(pipe.toRealPath()))
    }

    @Test
    fun `an unavailable unix attribute view never produces a socket identity`(@TempDir root: Path) {
        FileSystems.newFileSystem(root.resolve("files.zip"), mapOf("create" to "true")).use { fileSystem ->
            val file = Files.createFile(fileSystem.getPath("/s"))
            assertEquals(Refinement.Rejected(SocketIdentityFailure.UNPROVEN), OwnedUnixSocket.capture(file))
        }
    }

    @Test
    fun `an initially observed socket cannot retire a replacement`() = withSocket { socket ->
        val owned = assertInstanceOf<Refinement.Refined<OwnedUnixSocket>>(OwnedUnixSocket.capture(socket)).value
        val key = assertInstanceOf<Refinement.Refined<SocketPeerKey>>(owned.currentFileKey()).value
        assertEquals(Files.getAttribute(socket, "basic:fileKey", NOFOLLOW_LINKS).toString(), key.encodeForPeer())
        assertTrue(owned.matchesCurrent())
        Files.delete(socket)
        Files.writeString(socket, "replacement")
        assertFalse(owned.matchesCurrent())
        assertEquals(Refinement.Rejected(SocketIdentityFailure.UNPROVEN), owned.currentFileKey())
        owned.retire()
        assertEquals("replacement", Files.readString(socket))
    }

    private fun withSocket(check: (Path) -> Unit) {
        val root = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "ksi-")
        val socket = root.resolve("s")
        try {
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
                server.bind(UnixDomainSocketAddress.of(socket))
                check(socket)
            }
        } finally {
            Files.deleteIfExists(socket)
            Files.delete(root)
        }
    }
}
