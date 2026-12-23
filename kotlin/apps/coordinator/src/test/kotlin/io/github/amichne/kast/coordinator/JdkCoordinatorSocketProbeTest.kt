package io.github.amichne.kast.coordinator

import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class JdkCoordinatorSocketProbeTest {
    @Test
    fun `a fresh Codex home is absent rather than an unproven incumbent`(@TempDir temporary: Path) {
        val socket = temporary.toRealPath().resolve("new-home/app-server-control/app-server-control.sock")
        assertEquals(CoordinatorSocketReachability.UNREACHABLE, JdkCoordinatorSocketProbe.probe(socket))
    }

    @Test
    fun `real JDK path observation distinguishes absent socket and rejected paths`(@TempDir temporary: Path) {
        val admittedParent = Files.createDirectory(temporary.resolve("admitted")).toRealPath()
        val missingParentSocket = admittedParent.resolve("missing/coordinator.sock")
        assertEquals(
            CoordinatorSocketPathObservation.Absent,
            JdkCoordinatorSocketPathObserver.observe(missingParentSocket),
        )
        assertEquals(
            CoordinatorSocketReachability.UNREACHABLE,
            JdkCoordinatorSocketProbe.probe(missingParentSocket),
        )

        val regularFile = Files.writeString(admittedParent.resolve("regular"), "not a socket")
        assertEquals(
            CoordinatorSocketPathObservation.WrongType,
            JdkCoordinatorSocketPathObserver.observe(regularFile),
        )
        assertEquals(
            CoordinatorSocketReachability.REJECTED,
            JdkCoordinatorSocketProbe.probe(regularFile),
        )

        val symbolicLink =
            Files.createSymbolicLink(
                admittedParent.resolve("link"),
                regularFile.fileName,
            )
        assertEquals(
            CoordinatorSocketPathObservation.WrongType,
            JdkCoordinatorSocketPathObserver.observe(symbolicLink),
        )
        assertEquals(
            CoordinatorSocketReachability.REJECTED,
            JdkCoordinatorSocketProbe.probe(symbolicLink),
        )
    }

    @Test
    fun `a parent path that the operating system cannot resolve is rejected`(@TempDir temporary: Path) {
        // NAME_MAX is 255 bytes, so resolving this component fails with ENAMETOOLONG for every user, root included.
        val unresolvableParent = temporary.toRealPath().resolve("n".repeat(256))
        assertEquals(
            CoordinatorSocketPathObservation.Rejected,
            JdkCoordinatorSocketPathObserver.observe(unresolvableParent.resolve("coordinator.sock")),
        )
        assertEquals(
            CoordinatorSocketReachability.REJECTED,
            JdkCoordinatorSocketProbe.probe(unresolvableParent.resolve("coordinator.sock")),
        )
    }

    @Test
    fun `a parent that denies traversal is rejected`(@TempDir temporary: Path) {
        val inaccessibleParent = Files.createDirectory(temporary.toRealPath().resolve("inaccessible"))
        Files.setPosixFilePermissions(
            inaccessibleParent,
            PosixFilePermissions.fromString("---------"),
        )
        try {
            // Root passes every permission check, so mode 000 denies nothing there and this case cannot be built.
            assumeFalse(
                Files.isExecutable(inaccessibleParent),
                "the operating system grants this user traversal of a mode 000 directory",
            )
            assertEquals(
                CoordinatorSocketPathObservation.Rejected,
                JdkCoordinatorSocketPathObserver.observe(inaccessibleParent.resolve("coordinator.sock")),
            )
            assertEquals(
                CoordinatorSocketReachability.REJECTED,
                JdkCoordinatorSocketProbe.probe(inaccessibleParent.resolve("coordinator.sock")),
            )
        } finally {
            Files.setPosixFilePermissions(
                inaccessibleParent,
                PosixFilePermissions.fromString("rwx------"),
            )
        }
    }

    @Test
    fun `real JDK probe distinguishes coordinator protocol from stale and absent sockets`(@TempDir temporary: Path) {
        val admittedParent = Files.createDirectory(temporary.resolve("sockets")).toRealPath()
        val absent = admittedParent.resolve("absent.sock")
        assertEquals(CoordinatorSocketReachability.UNREACHABLE, JdkCoordinatorSocketProbe.probe(absent))

        val live = admittedParent.resolve("live.sock")
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { listener ->
            listener.bind(UnixDomainSocketAddress.of(live))
            val acceptor = thread(start = true) { listener.accept().use {} }
            assertEquals(
                CoordinatorSocketPathObservation.Socket,
                JdkCoordinatorSocketPathObserver.observe(live),
            )
            assertEquals(CoordinatorSocketReachability.REJECTED, JdkCoordinatorSocketProbe.probe(live))
            acceptor.join(5_000)
        }

        val stale = admittedParent.resolve("stale.sock")
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { listener ->
            listener.bind(UnixDomainSocketAddress.of(stale))
        }
        assertEquals(CoordinatorSocketReachability.UNREACHABLE, JdkCoordinatorSocketProbe.probe(stale))
        assertEquals(
            CoordinatorSocketReachability.REJECTED,
            JdkCoordinatorSocketProbe.probe(Files.writeString(admittedParent.resolve("regular"), "x")),
        )
    }
}
