package io.github.amichne.kast.coordinator

import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PersistentCoordinatorServiceTest {
    @Test
    fun `missing public socket is an absent coordinator rather than an indeterminate probe`(@TempDir temporary: Path) {
        assertEquals(
            CoordinatorSocketReachability.UNREACHABLE,
            JdkCoordinatorSocketProbe.probe(temporary.toRealPath().resolve("app-server-control.sock")),
        )
    }

    @Test
    fun `startup and lock deadlines strictly contain every admitted child phase`() {
        assertTrue(
            CoordinatorServiceStartupBudgets.admittedChildPhasesNanos <
                CoordinatorServiceStartupBudgets.hostTimeoutNanos
        )
        assertTrue(
            CoordinatorServiceStartupBudgets.hostTimeoutNanos +
                CoordinatorServiceStartupBudgets.retirementTimeoutNanos <
                CoordinatorServiceStartupBudgets.lockTimeoutNanos
        )
    }

    @Test
    fun `raw Unix listener is not coordinator readiness`() {
        val temporary = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "kb-probe.")
        val socket = temporary.resolve("raw.sock")
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
            server.bind(UnixDomainSocketAddress.of(socket))
            val acceptor =
                thread(start = true) {
                    server.accept().use {}
                }
            assertEquals(CoordinatorSocketReachability.REJECTED, JdkCoordinatorSocketProbe.probe(socket))
            acceptor.join(5_000)
        }
        temporary.toFile().deleteRecursively()
    }
}
