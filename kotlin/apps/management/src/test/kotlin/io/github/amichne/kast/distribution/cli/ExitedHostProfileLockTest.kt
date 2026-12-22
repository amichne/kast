package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.FileChannel
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * A Host that the OS ended, for example when a cloud worker restarts, writes no retirement receipt. Its IDE marker, its
 * redirected IDE socket and its endpoint files remain.
 */
internal class ExitedHostProfileLockTest : RetiredProfileLockFixture() {
    private lateinit var sockets: Path
    private lateinit var socket: Path
    private lateinit var port: Path
    private lateinit var exited: RetiredHostIdentity

    @BeforeEach
    fun exitedHost() {
        // A Unix socket path has a short limit, so the IDE redirects its socket below /tmp, as IntelliJ does.
        sockets = Files.createTempDirectory(Path.of("/tmp"), "kast-ide")
        socket = sockets.resolve(".ij_redirected_port")
        // Java leaves the socket file when a server channel closes, as an ended IDE leaves it.
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { it.bind(UnixDomainSocketAddress.of(socket)) }
        port = Files.writeString(host.state.resolve("system/.port"), socket.toString())
        exited = RetiredHostIdentity(exitedPid(), UUID.randomUUID().toString())
        restore(exited)
        for (endpoint in listOf(lifecycle, semantic)) {
            Files.writeString(endpoint.resolve("endpoint.json"), "retained by the ended Host")
            Files.writeString(endpoint.resolve("host.sock"), "retained by the ended Host")
        }
    }

    @AfterEach
    fun removeSockets() {
        assertTrue(sockets.toFile().deleteRecursively())
    }

    @Test
    fun `stop and upgrade settle an ended Host whose IDE socket refuses and leave its files to the IDE`() {
        assertEquals(success(), stop { refused })
        var coordinatorRetired = false
        val result =
            retireAdmittedProduct(
                store,
                { Refinement.Refined(Unit) },
                {
                    coordinatorRetired = true
                    LifecycleEffect.Completed
                },
            ) { _, _ ->
                refused
            }
        assertEquals(Refinement.Refined(Unit), result)
        assertTrue(coordinatorRetired)
        assertEquals(exited.pid.toString(), Files.readString(lock))
        assertEquals(socket.toString(), Files.readString(port))
        assertTrue(Files.exists(socket))
        for (endpoint in listOf(lifecycle, semantic)) {
            assertEquals("retained by the ended Host", Files.readString(endpoint.resolve("endpoint.json")))
        }
    }

    @Test
    fun `recovery evidence names the exit proof after the receipt proof is missing`() {
        val stages = mutableListOf<ContainerProgress>()
        val settled =
            settleWorkspaceHost(host, refused) { stage, outcome ->
                stages += ContainerProgress(stage, outcome)
            }
        assertEquals(Refinement.Refined(Unit), settled)
        assertEquals(
            listOf(
                ContainerProgress(ContainerStage.PROFILE_LOCK_RECOVERY, ContainerStageOutcome.STARTED),
                ContainerProgress(ContainerStage.PROFILE_LOCK_EXIT_PROOF, ContainerStageOutcome.STARTED),
                ContainerProgress(ContainerStage.PROFILE_LOCK_EXIT_PROOF, ContainerStageOutcome.COMPLETED),
                ContainerProgress(ContainerStage.PROFILE_LOCK_RECOVERY, ContainerStageOutcome.COMPLETED),
            ),
            stages,
        )
    }

    @Test
    fun `an IDE socket that accepts connections keeps the lock`() {
        Files.delete(socket)
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { listening ->
            listening.bind(UnixDomainSocketAddress.of(socket))
            assertEquals(rejected(), stop { refused })
        }
        assertEquals(exited.pid.toString(), Files.readString(lock))
    }

    @Test
    fun `a missing, foreign or unreadable IDE socket record keeps the lock`() {
        Files.delete(socket)
        assertEquals(rejected(), stop { refused })
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { it.bind(UnixDomainSocketAddress.of(socket)) }
        val unnormalized = "$sockets/../${sockets.fileName}/${socket.fileName}"
        for (invalid in listOf("", "relative/socket", "$socket\n", unnormalized)) {
            Files.writeString(port, invalid)
            assertEquals(rejected(), stop { refused }, invalid)
        }
        Files.writeString(port, sockets.resolve("regular").also { Files.writeString(it, "") }.toString())
        assertEquals(rejected(), stop { refused })
        Files.delete(port)
        assertEquals(rejected(), stop { refused })
        Files.writeString(port, socket.toString())
        assertEquals(success(), stop { refused })
    }

    @Test
    fun `a FIFO in place of the IDE socket keeps the lock although it refuses connections`() {
        Files.delete(socket)
        val fifo = ProcessBuilder("mkfifo", socket.toString()).redirectErrorStream(true).start()
        assertEquals(0, fifo.waitFor(), fifo.inputStream.readAllBytes().decodeToString())
        assertEquals(rejected(), stop { refused })
        assertEquals(exited.pid.toString(), Files.readString(lock))
    }

    @Test
    fun `a present PID or a marker that Host progress does not name keeps the lock`() {
        val current = RetiredHostIdentity(ProcessHandle.current().pid(), UUID.randomUUID().toString())
        replace(current)
        assertEquals(rejected(), stop { refused })
        replace(exited)
        Files.writeString(lock, exitedPid().toString())
        assertEquals(rejected(), stop { refused })
        replace(exited)
        assertEquals(success(), stop { refused })
    }

    /** The fixture creates a new progress record, as a starting Host does. */
    private fun replace(owner: RetiredHostIdentity) {
        Files.delete(host.state.resolve(HostProgressRecord.FILE_NAME))
        restore(owner)
    }

    @Test
    fun `a held endpoint lease keeps the lock`() {
        for (endpoint in listOf(lifecycle, semantic)) {
            FileChannel.open(endpoint.resolve("owner.lock"), WRITE).use { channel ->
                channel.lock().use { assertEquals(rejected(), stop { refused }, endpoint.toString()) }
            }
        }
        assertEquals(success(), stop { refused })
    }
}
