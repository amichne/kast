package io.github.amichne.kast.appserver

import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BrokerPublicEndpointTest {
    @Test
    fun `implicit endpoint selects an installation private socket`(@TempDir temporary: Path) {
        val initial = installedFixture(temporary)
        val fixture = initial.copy(environment = initial.environment - "KAST_APP_SERVER_PUBLIC_ENDPOINT")
        val command = resolvedCommand(fixture)
        assertTrue(command.publicEndpoint is BrokerPublicEndpoint.Private)
        assertNotEquals(fixture.home.resolve(".codex/app-server-control/app-server-control.sock"), command.publicSocket)
    }

    private fun publishReadiness(command: BrokerServiceLaunchCommand) {
        Files.createDirectories(command.readinessFile.parent)
        Files.writeString(
            command.readinessFile,
            kotlinx.serialization.json
                .Json {
                    classDiscriminator = "state"
                    encodeDefaults = true
                }
                .encodeToString<BrokerServiceStateDocument>(
                    BrokerServiceStateDocument.Ready(
                        schemaVersion = BROKER_SERVICE_STATE_SCHEMA_VERSION,
                        serviceIdentity = command.identity.value,
                        serviceInstanceId = "123e4567-e89b-42d3-a456-426614174000",
                        brokerVersion = VENDORED_BROKER_VERSION,
                    )
                ),
        )
    }

    @Test
    fun `explicit private endpoint coexists with an occupied native Codex endpoint`(@TempDir temporary: Path) {
        val initial = installedFixture(temporary)
        val fixture = initial.copy(environment = initial.environment + ("KAST_APP_SERVER_PUBLIC_ENDPOINT" to "private"))
        val native = fixture.home.resolve(".codex/app-server-control/app-server-control.sock")
        Files.createDirectories(native.parent)
        Files.writeString(native, "foreign-owner")
        val command = resolvedCommand(fixture)
        assertTrue(command.publicEndpoint is BrokerPublicEndpoint.Private)
        assertNotEquals(native, command.publicSocket)
        assertEquals("foreign-owner", Files.readString(native))
    }

    @Test
    fun `two physical installations sharing a host home contend for one public authority`(@TempDir temporary: Path) {
        val first = installedFixture(Files.createDirectory(temporary.resolve("first")))
        val second = installedFixture(Files.createDirectory(temporary.resolve("second")))
        val host = first.home.resolve(".codex")
        val a =
            resolvedCommand(
                first.copy(
                    environment =
                        first.environment +
                            mapOf("CODEX_HOME" to host.toString(), "KAST_APP_SERVER_PUBLIC_ENDPOINT" to "codex-control")
                )
            )
        val b =
            resolvedCommand(
                second.copy(
                    environment =
                        second.environment +
                            mapOf("CODEX_HOME" to host.toString(), "KAST_APP_SERVER_PUBLIC_ENDPOINT" to "codex-control")
                )
            )
        assertNotEquals(a.stateDirectory, b.stateDirectory)
        assertEquals(host.resolve("app-server-control/app-server-control.sock"), a.publicSocket)
        assertEquals(a.publicSocket, b.publicSocket)
        assertNotEquals(a.serviceLabel, b.serviceLabel)
        assertTrue(a.stateDirectory.startsWith(first.kast.parent.parent))
        assertFalse(a.stateDirectory.startsWith(host))
    }

    @Test
    fun `endpoint policy changes service identity and is forwarded to launchd`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val canonical =
            resolvedCommand(
                fixture.copy(environment = fixture.environment + ("KAST_APP_SERVER_PUBLIC_ENDPOINT" to "codex-control"))
            )
        val private =
            resolvedCommand(
                fixture.copy(environment = fixture.environment + ("KAST_APP_SERVER_PUBLIC_ENDPOINT" to "private"))
            )
        assertTrue(canonical.publicEndpoint is BrokerPublicEndpoint.CodexControl)
        assertTrue(private.publicEndpoint is BrokerPublicEndpoint.Private)
        assertNotEquals(canonical.identity, private.identity)
        assertEquals(canonical.stateDirectory, private.stateDirectory)
        assertEquals(canonical.serviceLabel, private.serviceLabel)
        assertTrue(private.childEnvironment.assignments.contains("KAST_APP_SERVER_PUBLIC_ENDPOINT=private"))
    }

    private fun installedFixture(root: Path): EndpointFixture {
        val home = Files.createDirectories(root.resolve("home")).toRealPath()
        val bin = Files.createDirectories(root.resolve("product/bin")).toRealPath()
        for (name in listOf("kast", "codex")) {
            val path = Files.writeString(bin.resolve(name), "#!/bin/sh\nexit 0\n")
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
        }
        val daemon = Files.createDirectories(bin.parent.resolve("share/kast/libexec")).resolve("kast-daemon")
        Files.writeString(daemon, "#!/bin/sh\nexit 0\n")
        Files.setPosixFilePermissions(daemon, PosixFilePermissions.fromString("rwx------"))
        return EndpointFixture(
            bin.resolve("kast"),
            home,
            mapOf("PATH" to bin.toString(), "KAST_APP_SERVER_PUBLIC_ENDPOINT" to "codex-control") +
                selectedBrokerJbr(root),
        )
    }

    private fun resolvedCommand(fixture: EndpointFixture): BrokerServiceLaunchCommand =
        when (val result = BrokerServiceLaunchCommand.resolve(fixture.kast, fixture.home, fixture.environment)) {
            is BrokerServiceLaunchCommandResolution.Resolved -> result.command
            is BrokerServiceLaunchCommandResolution.Rejected -> error(result.failure)
        }

    private data class EndpointFixture(val kast: Path, val home: Path, val environment: Map<String, String>)
}
