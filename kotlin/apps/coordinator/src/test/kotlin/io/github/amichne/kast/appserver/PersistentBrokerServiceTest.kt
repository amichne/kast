package io.github.amichne.kast.appserver

import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PersistentBrokerServiceTest {
    @Test
    fun `coordinator service admission does not require an available Codex host`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val result =
            BrokerServiceLaunchCommand.resolveCoordinator(
                fixture.kast,
                fixture.userHome,
                mapOf("PATH" to "/usr/bin:/bin") + selectedBrokerJbr(temporary),
            )
        assertTrue(result is BrokerServiceLaunchCommandResolution.Resolved, result.toString())
        assertFalse(Files.exists(fixture.kast.parent.parent.resolve("state")))
    }

    @Test
    fun `retired saved enable switch rejects without composing a runtime`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val saved = Files.writeString(temporary.toRealPath().resolve("environment"), "KAST_ENABLE_APP_SERVER=0\n")
        assertEquals(
            BrokerServiceLaunchCommandResolution.Rejected(PersistentBrokerServiceFailure.CONFIGURATION_REJECTED),
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                fixture.environment + ("KAST_CONFIGURATION_FILE" to saved.toString()),
            ),
        )
        assertTrue(!Files.exists(fixture.userHome.resolve(".codex")))
    }

    @Test
    fun `missing public socket is an absent broker rather than an indeterminate probe`(@TempDir temporary: Path) {
        assertEquals(
            BrokerSocketReachability.UNREACHABLE,
            JdkBrokerSocketProbe.probe(temporary.toRealPath().resolve("app-server-control.sock")),
        )
    }

    @Test
    fun `startup and lock deadlines strictly contain every admitted child phase`() {
        assertTrue(BrokerServiceStartupBudgets.admittedChildPhasesNanos < BrokerServiceStartupBudgets.hostTimeoutNanos)
        assertTrue(
            BrokerServiceStartupBudgets.hostTimeoutNanos + BrokerServiceStartupBudgets.retirementTimeoutNanos <
                BrokerServiceStartupBudgets.lockTimeoutNanos
        )
    }

    @Test
    fun `raw Unix listener is not broker readiness`() {
        val temporary = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "kb-probe.")
        val socket = temporary.resolve("raw.sock")
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
            server.bind(UnixDomainSocketAddress.of(socket))
            val acceptor =
                thread(start = true) {
                    server.accept().use {}
                }
            assertEquals(BrokerSocketReachability.REJECTED, JdkBrokerSocketProbe.probe(socket))
            acceptor.join(5_000)
        }
        temporary.toFile().deleteRecursively()
    }

    @Test
    fun `explicit invalid codex executable fails closed instead of searching path`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)

        assertEquals(
            BrokerServiceLaunchCommandResolution.Rejected(PersistentBrokerServiceFailure.CODEX_EXECUTABLE_UNAVAILABLE),
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                fixture.environment + ("CODEX_EXECUTABLE" to "relative/codex"),
            ),
        )
    }

    @Test
    fun `explicit invalid codex home fails closed instead of using user default`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)

        assertEquals(
            BrokerServiceLaunchCommandResolution.Rejected(PersistentBrokerServiceFailure.CODEX_HOME_REJECTED),
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                fixture.environment + ("CODEX_HOME" to "relative-codex-home"),
            ),
        )
    }

    @Test
    fun `invalid user home has its own finite failure`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)

        assertEquals(
            BrokerServiceLaunchCommandResolution.Rejected(PersistentBrokerServiceFailure.USER_HOME_REJECTED),
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                temporary.resolve("missing-home"),
                fixture.environment,
            ),
        )
    }

    @Test
    fun `homebrew style executable symlink refines to physical codex target`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val links = Files.createDirectory(temporary.resolve("tool-links"))
        val tools = Path.of(fixture.environment.getValue("PATH"))
        Files.createSymbolicLink(links.resolve("codex"), tools.resolve("codex"))

        val resolution =
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                mapOf("PATH" to links.toString()) + selectedBrokerJbr(temporary),
            ) as BrokerServiceLaunchCommandResolution.Resolved

        assertEquals(
            tools.resolve("codex").toRealPath(),
            (resolution.command.host as BrokerHostSelection.Selected).executable.path,
        )
        assertEquals(
            links.toRealPath().toString(),
            resolution.command.executableSearchPath.value.substringBefore(':'),
        )
    }

    @Test
    fun `Codex launcher directory participates in persistent service identity`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val tools = Path.of(fixture.environment.getValue("PATH"))
        val firstLinks = Files.createDirectory(temporary.resolve("first-links"))
        val secondLinks = Files.createDirectory(temporary.resolve("second-links"))
        Files.createSymbolicLink(firstLinks.resolve("codex"), tools.resolve("codex"))
        Files.createSymbolicLink(secondLinks.resolve("codex"), tools.resolve("codex"))

        val first =
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                mapOf("PATH" to firstLinks.toString()) + selectedBrokerJbr(temporary),
            ) as BrokerServiceLaunchCommandResolution.Resolved
        val second =
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                mapOf("PATH" to secondLinks.toString()) + selectedBrokerJbr(temporary),
            ) as BrokerServiceLaunchCommandResolution.Resolved

        assertNotEquals(first.command.identity, second.command.identity)
    }

    @Test
    fun `identity includes user home while label remains scoped to codex home`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val otherHome = Files.createDirectory(temporary.resolve("other-home")).toRealPath()
        val sharedCodexHome = temporary.resolve("shared-codex-home")
        val environment = fixture.environment + ("CODEX_HOME" to sharedCodexHome.toString())
        val first =
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                environment,
            ) as BrokerServiceLaunchCommandResolution.Resolved
        val second =
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                otherHome,
                environment,
            ) as BrokerServiceLaunchCommandResolution.Resolved

        assertNotEquals(first.command.identity, second.command.identity)
        assertEquals(first.command.serviceLabel, second.command.serviceLabel)
    }

    @Test
    fun `tool subset override rejects rather than creating a partial service`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        assertTrue(
            BrokerServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.userHome,
                fixture.environment + ("KAST_APP_SERVER_TOOLS" to "query_symbols"),
            ) is BrokerServiceLaunchCommandResolution.Rejected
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
        val tools = Files.createDirectories(temporary.resolve("tools")).toRealPath()
        executable(tools.resolve("codex"), "#!/bin/sh\nexit 0\n")
        val userHome = Files.createDirectories(temporary.resolve("home")).toRealPath()
        return InstalledFixture(
            kast,
            userHome,
            mapOf(
                "PATH" to tools.toString(),
                "KAST_RUNTIME_DIRECTORY" to userHome.resolve("runtime").toString(),
                "KAST_APP_SERVER_PUBLIC_ENDPOINT" to "private",
            ) + selectedBrokerJbr(temporary),
        )
    }

    private fun resolvedCommand(fixture: InstalledFixture): BrokerServiceLaunchCommand =
        when (
            val resolution =
                BrokerServiceLaunchCommand.resolve(
                    fixture.kast,
                    fixture.userHome,
                    fixture.environment,
                )
        ) {
            is BrokerServiceLaunchCommandResolution.Resolved -> resolution.command
            is BrokerServiceLaunchCommandResolution.Rejected -> error(resolution.failure)
        }

    private fun writeReadiness(command: BrokerServiceLaunchCommand) {
        Files.createDirectories(command.readinessFile.parent)
        Files.writeString(command.readinessFile, readyStateDocument(command))
    }

    private fun readyStateDocument(command: BrokerServiceLaunchCommand): String =
        """{"state":"ready","schemaVersion":$BROKER_SERVICE_STATE_SCHEMA_VERSION,"serviceIdentity":"${command.identity.value}","serviceInstanceId":"123e4567-e89b-42d3-a456-426614174000","brokerVersion":"$VENDORED_BROKER_VERSION"}"""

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
