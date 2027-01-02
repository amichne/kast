package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.CoordinatorSocketPath
import io.github.amichne.kast.coordinator.runtime.CoordinatorSocketRoute
import io.github.amichne.kast.coordinator.runtime.UnixSocketPathOwnership
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.Validation
import io.github.amichne.kast.platform.filesystem.UnixSocketOwnershipLeaseAcquisition
import io.github.amichne.kast.platform.sockets.OwnedUnixSocket
import io.github.amichne.kast.platform.sockets.UnixSocketPathPreparation
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class CoordinatorEndpointAliasTest {
    @Test
    fun `long physical installation selects a representable private socket`(@TempDir temporary: Path) {
        val root = Files.createDirectories(temporary.resolve("physical-version-" + "v".repeat(100))).toRealPath()
        val run = Files.createDirectories(root.resolve("state/run")).toRealPath()
        Files.setPosixFilePermissions(run, PosixFilePermissions.fromString("rwx------"))
        val layout = CoordinatorInstallationLayout.from(root.resolve("bin/kast"))
        val socket = (CoordinatorSocketPath.prepareInstalled(run.resolve("u.sock")) as Validation.Validated).value
        val receipt = (socket.route as CoordinatorSocketRoute.PrivateUpstream).receipt
        try {
            assertTrue(
                layout.privatePublicSocket.toString().toByteArray(StandardCharsets.UTF_8).size < 104,
                "selected public Unix transport must fit while physical state stays under the version root",
            )
            assertTrue(
                socket.path.toString().toByteArray(StandardCharsets.UTF_8).size < 104,
                "selected private Unix transport must fit",
            )
            assertTrue(
                Files.isDirectory(socket.path.parent, LinkOption.NOFOLLOW_LINKS),
                "Codex requires the private socket parent to be a real directory",
            )
            assertFalse(
                Files.isSymbolicLink(socket.path.parent),
                "Codex rejects a private socket whose parent is an alias",
            )
            assertEquals(
                PosixFilePermissions.fromString("rwx------"),
                Files.getPosixFilePermissions(socket.path.parent, LinkOption.NOFOLLOW_LINKS),
            )
            assertEquals(layout.upstreamSocket, socket.path)
            assertTrue(layout.run.startsWith(root))
            val observed = CoordinatorUpstreamDirectories.prepare(run)
            assertTrue(observed is Validation.Validated)
            observed as Validation.Validated
            assertEquals(receipt.directory.path, observed.value.directory.path)
            assertEquals(receipt.physicalDirectory.path, observed.value.physicalDirectory.path)
        } finally {
            retireTestUpstream(receipt)
        }
    }

    @Test
    @Timeout(10)
    fun `native socket exchange through alias retains its inode under the physical version`(@TempDir temporary: Path) {
        val run = privateRun(temporary)
        val socket = (CoordinatorSocketPath.prepareInstalled(run.resolve("c.sock")) as Validation.Validated).value
        val receipt = (socket.route as CoordinatorSocketRoute.Aliased).receipt
        try {
            val acquisition = UnixSocketPathOwnership.acquireLease(socket)
            assertTrue(acquisition is UnixSocketOwnershipLeaseAcquisition.Acquired)
            (acquisition as UnixSocketOwnershipLeaseAcquisition.Acquired).lease.use {
                assertEquals(UnixSocketPathPreparation.PREPARED, UnixSocketPathOwnership.prepare(socket))
                ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
                    server.bind(UnixDomainSocketAddress.of(socket.path))
                    val owned =
                        assertInstanceOf<Refinement.Refined<OwnedUnixSocket>>(UnixSocketPathOwnership.capture(socket))
                            .value
                    try {
                        assertEquals(
                            CoordinatorSocketPathObservation.Socket,
                            JdkCoordinatorSocketPathObserver.observe(socket.path),
                        )
                        assertEquals(
                            Files.getAttribute(run.resolve("c.sock"), "unix:ino", LinkOption.NOFOLLOW_LINKS),
                            Files.getAttribute(socket.path, "unix:ino", LinkOption.NOFOLLOW_LINKS),
                        )
                        SocketChannel.open(StandardProtocolFamily.UNIX).use { client ->
                            client.connect(UnixDomainSocketAddress.of(socket.path))
                            server.accept().use { peer ->
                                client.write(ByteBuffer.wrap(byteArrayOf(42)))
                                val received = ByteBuffer.allocate(1)
                                assertEquals(1, peer.read(received))
                                assertEquals(42, received.array()[0].toInt())
                                peer.write(ByteBuffer.wrap(byteArrayOf(43)))
                                received.clear()
                                assertEquals(1, client.read(received))
                                assertEquals(43, received.array()[0].toInt())
                            }
                        }
                    } finally {
                        owned.retire()
                    }
                    assertFalse(Files.exists(run.resolve("c.sock")))
                }
            }
        } finally {
            retireTestAlias(receipt)
        }
    }

    @Test
    fun `replaced alias rejects the retained proof without touching its foreign target`(@TempDir temporary: Path) {
        val run = privateRun(temporary)
        val socket = (CoordinatorSocketPath.prepareInstalled(run.resolve("c.sock")) as Validation.Validated).value
        val receipt = (socket.route as CoordinatorSocketRoute.Aliased).receipt
        val held = receipt.alias.resolveSibling(receipt.alias.fileName.toString() + ".held")
        val foreign = Files.createDirectory(temporary.resolve("foreign")).toRealPath()
        Files.writeString(foreign.resolve("c.sock"), "foreign state")
        Files.move(receipt.alias, held)
        Files.createSymbolicLink(receipt.alias, foreign)
        try {
            assertTrue(receipt.validate() is Validation.Rejected)
            assertEquals(UnixSocketPathPreparation.PARENT_REJECTED, UnixSocketPathOwnership.prepare(socket))
            assertEquals(
                CoordinatorSocketPathObservation.Rejected,
                JdkCoordinatorSocketPathObserver.observe(socket.path),
            )
            assertEquals("foreign state", Files.readString(foreign.resolve("c.sock")))
        } finally {
            Files.delete(receipt.alias)
            Files.move(held, receipt.alias)
            retireTestAlias(receipt)
        }
    }

    @Test
    fun `same target with a replaced alias inode is rejected`(@TempDir temporary: Path) {
        val run = privateRun(temporary)
        val socket = (CoordinatorSocketPath.prepareInstalled(run.resolve("c.sock")) as Validation.Validated).value
        val receipt = (socket.route as CoordinatorSocketRoute.Aliased).receipt
        val held = receipt.alias.resolveSibling(receipt.alias.fileName.toString() + ".held")
        Files.move(receipt.alias, held)
        Files.createSymbolicLink(receipt.alias, run)
        try {
            assertTrue(socket.revalidate() is Validation.Rejected)
            assertEquals(
                CoordinatorSocketPathObservation.Rejected,
                JdkCoordinatorSocketPathObserver.observe(socket.path),
            )
        } finally {
            Files.delete(receipt.alias)
            Files.move(held, receipt.alias)
            retireTestAlias(receipt)
        }
    }

    @Test
    fun `replaced private upstream directory rejects the retained proof without touching foreign state`(
        @TempDir temporary: Path
    ) {
        val run = privateRun(temporary)
        val socket = (CoordinatorSocketPath.prepareInstalled(run.resolve("u.sock")) as Validation.Validated).value
        val receipt = (socket.route as CoordinatorSocketRoute.PrivateUpstream).receipt
        val held = receipt.directory.path.resolveSibling(receipt.directory.path.fileName.toString() + ".held")
        Files.move(receipt.directory.path, held)
        Files.createDirectory(receipt.directory.path)
        Files.setPosixFilePermissions(receipt.directory.path, PosixFilePermissions.fromString("rwx------"))
        val foreign = Files.writeString(receipt.directory.path.resolve("foreign"), "foreign state")
        try {
            assertTrue(socket.revalidate() is Validation.Rejected)
            assertEquals(UnixSocketPathPreparation.PARENT_REJECTED, UnixSocketPathOwnership.prepare(socket))
            assertEquals("foreign state", Files.readString(foreign))
        } finally {
            Files.delete(foreign)
            Files.delete(receipt.directory.path)
            Files.move(held, receipt.directory.path)
            retireTestUpstream(receipt)
        }
    }

    @Test
    fun `a link that an earlier home at the same path left is taken over`(@TempDir temporary: Path) {
        val run = privateRun(temporary)
        val first = (CoordinatorEndpointAliases.prepare(run) as Validation.Validated).value
        val receipt = run.resolve("endpoint-alias.json")
        try {
            Files.delete(receipt)
            val second = (CoordinatorEndpointAliases.prepare(run) as Validation.Validated).value
            assertEquals(first.alias, second.alias)
            assertTrue(CoordinatorEndpointAliases.observe(first.alias.resolve("c.sock")) is Validation.Validated)

            // A mount after a restart can change each device number.
            val recorded = Files.readString(receipt)
            Files.writeString(receipt, recorded.replace(Regex("\"device\":\\d+"), "\"device\":1"))
            assertTrue(CoordinatorEndpointAliases.observe(first.alias.resolve("c.sock")) is Validation.Rejected)
            assertTrue(CoordinatorEndpointAliases.prepare(run) is Validation.Validated)
            assertEquals(recorded, Files.readString(receipt))

            // An emptied /tmp leaves the receipt without its link.
            Files.delete(first.alias)
            val third = (CoordinatorEndpointAliases.prepare(run) as Validation.Validated).value
            assertTrue(third.validate() is Validation.Validated)
            assertTrue(CoordinatorEndpointAliases.observe(first.alias.resolve("c.sock")) is Validation.Validated)
        } finally {
            Files.deleteIfExists(first.alias)
        }
    }

    @Test
    fun `a link with another target is not taken over`(@TempDir temporary: Path) {
        val run = privateRun(temporary)
        val alias = (CoordinatorEndpointAliases.prepare(run) as Validation.Validated).value.alias
        val foreign = Files.createDirectory(temporary.resolve("foreign")).toRealPath()
        Files.delete(alias)
        Files.createSymbolicLink(alias, foreign)
        try {
            assertTrue(CoordinatorEndpointAliases.prepare(run) is Validation.Rejected)
            assertEquals(foreign, Files.readSymbolicLink(alias))
        } finally {
            Files.delete(alias)
        }
    }

    @Test
    fun `planned absent alias is observed passively without creation`(@TempDir temporary: Path) {
        val physical = temporary.toRealPath().resolve("version-" + "x".repeat(100))
        val layout = CoordinatorInstallationLayout.from(physical.resolve("bin/kast"))
        assertEquals(
            CoordinatorSocketPathObservation.Absent,
            JdkCoordinatorSocketPathObserver.observe(layout.privatePublicSocket),
        )
        assertFalse(Files.exists(layout.privatePublicSocket.parent, LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(physical))
    }

    private fun privateRun(temporary: Path): Path {
        val run =
            Files.createDirectories(temporary.resolve("version-" + "v".repeat(100)).resolve("state/run")).toRealPath()
        Files.setPosixFilePermissions(run, PosixFilePermissions.fromString("rwx------"))
        return run
    }

    private fun retireTestAlias(receipt: CoordinatorEndpointAliasReceipt) {
        assertTrue(receipt.validate() is Validation.Validated)
        Files.delete(receipt.alias)
    }

    private fun retireTestUpstream(receipt: CoordinatorUpstreamDirectoryReceipt) {
        assertTrue(receipt.validate() is Validation.Validated)
        Files.delete(receipt.directory.path)
        Files.delete(receipt.physicalDirectory.path.resolve("upstream-directory.json"))
    }
}
