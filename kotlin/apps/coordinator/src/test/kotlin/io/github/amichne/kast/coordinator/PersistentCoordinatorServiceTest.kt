package io.github.amichne.kast.coordinator

import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PersistentCoordinatorServiceTest {
    @Test
    fun `coordinator service admission needs only the installation and its Java runtime`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val result =
            CoordinatorServiceLaunchCommand.resolveCoordinator(
                fixture.kast,
                fixture.userHome,
                mapOf("PATH" to "/usr/bin:/bin") + selectedCoordinatorJbr(temporary),
            )
        assertTrue(result is CoordinatorServiceLaunchCommandResolution.Resolved, result.toString())
        assertFalse(Files.exists(fixture.kast.parent.parent.resolve("state")))
    }

    @Test
    fun `unknown saved enable switch rejects without composing a runtime`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val saved = Files.writeString(temporary.toRealPath().resolve("environment"), "KAST_ENABLE_APP_SERVER=0\n")
        assertEquals(
            CoordinatorServiceLaunchCommandResolution.Rejected(
                PersistentCoordinatorServiceFailure.CONFIGURATION_REJECTED
            ),
            CoordinatorServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                fixture.environment + ("KAST_CONFIGURATION_FILE" to saved.toString()),
            ),
        )
    }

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

    @Test
    fun `a Codex setting that 0_55_2 saved does not stop the coordinator`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        for (setting in listOf("CODEX_HOME=/codex", "CODEX_EXECUTABLE=/codex", "KAST_REAL_CODEX_EXECUTABLE=/codex")) {
            val saved = Files.writeString(temporary.toRealPath().resolve("environment"), "$setting\n")
            val result =
                CoordinatorServiceLaunchCommand.resolve(
                    fixture.kast,
                    fixture.userHome,
                    fixture.environment + ("KAST_CONFIGURATION_FILE" to saved.toString()),
                )
            assertTrue(result is CoordinatorServiceLaunchCommandResolution.Resolved, "$setting: $result")
        }
    }

    @Test
    fun `an ambient Codex home or executable does not select the coordinator`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val plain = resolvedCommand(fixture)
        val ambient =
            resolvedCommand(
                fixture.copy(
                    environment =
                        fixture.environment + mapOf("CODEX_HOME" to "relative", "CODEX_EXECUTABLE" to "relative/codex")
                )
            )
        assertEquals(plain.readinessFile, ambient.readinessFile)
        assertEquals(plain.publicSocket, ambient.publicSocket)
    }

    @Test
    fun `invalid user home has its own finite failure`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)

        assertEquals(
            CoordinatorServiceLaunchCommandResolution.Rejected(PersistentCoordinatorServiceFailure.USER_HOME_REJECTED),
            CoordinatorServiceLaunchCommand.resolve(
                fixture.kast,
                temporary.resolve("missing-home"),
                fixture.environment,
            ),
        )
    }

    @Test
    fun `tool subset override rejects rather than creating a partial service`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        assertTrue(
            CoordinatorServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                fixture.environment + ("KAST_APP_SERVER_TOOLS" to "query_symbols"),
            ) is CoordinatorServiceLaunchCommandResolution.Rejected
        )
    }

    private fun installedFixture(temporary: Path): InstalledFixture {
        val product = Files.createDirectories(temporary.resolve("product")).toRealPath()
        val bin = Files.createDirectories(product.resolve("bin"))
        val kast = executable(bin.resolve("kast"), "#!/bin/sh\nexit 0\n")
        executable(
            Files.createDirectories(product.resolve("share/kast/libexec")).resolve("kast-daemon"),
            "#!/bin/sh\nexit 0\n",
        )
        val userHome = Files.createDirectories(temporary.resolve("home")).toRealPath()
        return InstalledFixture(
            kast,
            userHome,
            mapOf(
                "PATH" to "/usr/bin:/bin",
                "KAST_RUNTIME_DIRECTORY" to userHome.resolve("runtime").toString(),
            ) + selectedCoordinatorJbr(temporary),
        )
    }

    private fun resolvedCommand(fixture: InstalledFixture): CoordinatorServiceLaunchCommand =
        when (
            val resolution =
                CoordinatorServiceLaunchCommand.resolve(
                    fixture.kast,
                    fixture.userHome,
                    fixture.environment,
                )
        ) {
            is CoordinatorServiceLaunchCommandResolution.Resolved -> resolution.command
            is CoordinatorServiceLaunchCommandResolution.Rejected -> error(resolution.failure)
        }

    private fun executable(path: Path, content: String): Path {
        Files.writeString(path, content)
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
        return path
    }
}

private data class InstalledFixture(
    val kast: Path,
    val userHome: Path,
    val environment: Map<String, String>,
)
