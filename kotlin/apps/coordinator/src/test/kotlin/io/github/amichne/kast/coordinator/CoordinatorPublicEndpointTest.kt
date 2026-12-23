package io.github.amichne.kast.coordinator

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CoordinatorPublicEndpointTest {
    @Test
    fun `the endpoint is the installation's own socket beside an occupied Codex endpoint`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        val native = fixture.home.resolve(".codex/app-server-control/app-server-control.sock")
        Files.createDirectories(native.parent)
        Files.writeString(native, "foreign-owner")
        val command = resolvedCommand(fixture)
        assertEquals(CoordinatorInstallationLayout.from(fixture.kast).privatePublicSocket, command.publicSocket)
        assertNotEquals(native, command.publicSocket)
        assertEquals("foreign-owner", Files.readString(native))
    }

    @Test
    fun `two physical installations never share an endpoint or readiness record`(@TempDir temporary: Path) {
        val a = resolvedCommand(installedFixture(Files.createDirectory(temporary.resolve("first"))))
        val b = resolvedCommand(installedFixture(Files.createDirectory(temporary.resolve("second"))))
        assertNotEquals(a.publicSocket, b.publicSocket)
        assertNotEquals(a.readinessFile, b.readinessFile)
    }

    @Test
    fun `the retired endpoint policy is rejected instead of ignored`(@TempDir temporary: Path) {
        val fixture = installedFixture(temporary)
        assertEquals(
            CoordinatorServiceLaunchCommandResolution.Rejected(
                PersistentCoordinatorServiceFailure.CONFIGURATION_REJECTED
            ),
            CoordinatorServiceLaunchCommand.resolve(
                fixture.kast,
                fixture.home,
                fixture.environment + ("KAST_APP_SERVER_PUBLIC_ENDPOINT" to "codex-control"),
            ),
        )
    }

    private fun installedFixture(root: Path): EndpointFixture {
        val home = Files.createDirectories(root.resolve("home")).toRealPath()
        val bin = Files.createDirectories(root.resolve("product/bin")).toRealPath()
        val kast = Files.writeString(bin.resolve("kast"), "#!/bin/sh\nexit 0\n")
        Files.setPosixFilePermissions(kast, PosixFilePermissions.fromString("rwx------"))
        return EndpointFixture(kast, home, mapOf("PATH" to bin.toString()) + selectedCoordinatorJbr(root))
    }

    private fun resolvedCommand(fixture: EndpointFixture): CoordinatorServiceLaunchCommand =
        when (val result = CoordinatorServiceLaunchCommand.resolve(fixture.kast, fixture.home, fixture.environment)) {
            is CoordinatorServiceLaunchCommandResolution.Resolved -> result.command
            is CoordinatorServiceLaunchCommandResolution.Rejected -> error(result.failure)
        }

    private data class EndpointFixture(val kast: Path, val home: Path, val environment: Map<String, String>)
}
