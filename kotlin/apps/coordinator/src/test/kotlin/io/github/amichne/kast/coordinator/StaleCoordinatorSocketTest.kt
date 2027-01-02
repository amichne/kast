package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.UnixSocketPathOwnership
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.filesystem.UnixSocketOwnershipLeaseAcquisition
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

/** A real Unix socket and a reaped peer in an isolated product layout. No publication is trusted on its own. */
class StaleCoordinatorSocketTest {
    @Test
    fun `matching inactive socket and exited peer retire together before submission`() =
        withCoordinatorPayload { root, _ ->
            val command = semanticLaunchFixture(root)
            val socket = bind(root).use { socketPath(root) }
            val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = key(socket)))
            var submissions = 0
            val result =
                CoordinatorServiceStartLock.submitSemantic(command) {
                    submissions++
                    assertTrue(Files.notExists(socket))
                    assertTrue(Files.notExists(command.readiness))
                    Refinement.Refined(Unit)
                }
            assertEquals(Refinement.Refined(Unit), result)
            assertEquals(1, submissions)
        }

    @Test
    fun `a socket retires after its disk got another device number`() = withCoordinatorPayload { root, _ ->
        val command = semanticLaunchFixture(root)
        val socket = bind(root).use { socketPath(root) }
        val inode = key(socket).substringAfter(",ino=")
        val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = "(dev=0,ino=$inode"))
        var submissions = 0
        val result =
            CoordinatorServiceStartLock.submitSemantic(command) {
                submissions++
                assertTrue(Files.notExists(socket))
                Refinement.Refined(Unit)
            }
        assertEquals(Refinement.Refined(Unit), result)
        assertEquals(1, submissions)
    }

    @Test
    fun `retirement consumes a crashed coordinator's publication and socket at either readiness path`() {
        for (legacy in listOf(false, true)) {
            withFenceableCoordinatorPayload { root, _ ->
                runBlocking {
                    val readiness =
                        if (legacy) InstalledSemanticCoordinator.legacyReadinessPath(root, root)
                        else InstalledSemanticCoordinator.readinessPath(root)
                    val command = semanticLaunchFixture(root, readiness)
                    Files.writeString(command.log, "coordinator log")
                    val socket = bind(root).use { socketPath(root) }
                    val _ =
                        writeReady(
                            root,
                            exitedPeer(command.executable).copy(socketKey = key(socket)),
                            readiness = readiness,
                        )
                    val _ = fenceInstallation(root)
                    assertEquals(SemanticCoordinatorRetirement.EXITED, retireFencedSemanticCoordinator(root, root))
                    assertTrue(Files.notExists(socket, NOFOLLOW_LINKS))
                    assertTrue(Files.notExists(readiness, NOFOLLOW_LINKS))
                }
            }
        }
    }

    @Test
    fun `replacement socket survives alongside the exited owner's publication`() = withCoordinatorPayload { root, _ ->
        val command = semanticLaunchFixture(root)
        val socket = bind(root).use { socketPath(root) }
        val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = key(socket)))
        // Keep the original inode allocated so a new socket cannot reuse its number.
        Files.move(socket, socket.resolveSibling("previous.sock"))
        bind(root).close()
        assertRetained(command, socket, PersistentCoordinatorServiceFailure.STALE_SOCKET_MISMATCH)
    }

    @Test
    fun `an active listener survives even when the stale publication names its exact inode`() =
        withCoordinatorPayload { root, _ ->
            val command = semanticLaunchFixture(root)
            bind(root).use {
                val socket = socketPath(root)
                val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = key(socket)))
                assertRetained(command, socket, PersistentCoordinatorServiceFailure.STALE_SOCKET_BUSY)
            }
        }

    @Test
    fun `an owner holding the lease excludes retirement even with a closed socket`() =
        withCoordinatorPayload { root, _ ->
            val command = semanticLaunchFixture(root)
            val socket = bind(root).use { socketPath(root) }
            val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = key(socket)))
            val acquired = UnixSocketPathOwnership.acquireLease(socket) as UnixSocketOwnershipLeaseAcquisition.Acquired
            acquired.lease.use {
                assertRetained(command, socket, PersistentCoordinatorServiceFailure.STALE_SOCKET_BUSY)
            }
        }

    @Test
    fun `a socket without a publication blocks startup and stays untouched`() = withCoordinatorPayload { root, _ ->
        val command = semanticLaunchFixture(root)
        val socket = bind(root).use { socketPath(root) }
        val before = key(socket)
        assertEquals(
            Refinement.Rejected(SemanticCoordinatorStartupFailure.SocketUnrecorded),
            runBlocking { connectWithoutSubmission(root, command) },
        )
        assertEquals(
            Refinement.Rejected(PersistentCoordinatorServiceFailure.SOCKET_UNRECORDED),
            CoordinatorServiceStartLock.submitSemantic(command) { fail("No socket owner was established") },
        )
        assertEquals(before, key(socket))
        assertTrue(Files.notExists(command.readiness))
    }

    private fun assertRetained(
        command: SemanticServiceLaunch,
        socket: Path,
        cause: PersistentCoordinatorServiceFailure,
    ) {
        val record = Files.readAllBytes(command.readiness)
        val before = key(socket)
        val result = runBlocking {
            InstalledSemanticCoordinator.connect(
                installation = command.installation,
                readiness = command.readiness,
                executable = command.executable,
                submit = { CoordinatorServiceStartLock.submitSemantic(command) { fail("Unexpected submission") } },
                budgetMillis = TimeUnit.SECONDS.toMillis(LATCH_SECONDS),
                pause = { fail("Unexpected wait") },
            )
        }
        assertEquals(Refinement.Rejected(SemanticCoordinatorStartupFailure.SubmissionRejected(cause)), result)
        assertArrayEquals(record, Files.readAllBytes(command.readiness))
        assertEquals(before, key(socket))
    }

    private fun socketPath(root: Path): Path = root.resolve("state/run/c.sock")

    private fun key(path: Path): String =
        checkNotNull(Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()).toString()

    private fun bind(root: Path): ServerSocketChannel {
        val socket = socketPath(root)
        Files.createDirectories(socket.parent)
        Files.setPosixFilePermissions(socket.parent, PosixFilePermissions.fromString("rwx------"))
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        server.bind(UnixDomainSocketAddress.of(socket))
        Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"))
        return server
    }
}

private const val LATCH_SECONDS = 30L
