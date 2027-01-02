package io.github.amichne.kast.coordinator

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DetachedServiceReportTest {
    @Test
    fun `a service that refuses to start gives its reason at once`() = withCoordinatorPayload { root, _ ->
        val executable = root.resolve("share/kast/libexec/kast-management")
        Files.createDirectories(executable.parent)
        Files.writeString(executable, "fixture")
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"))
        val command = checkNotNull(SemanticServiceLaunch.admit(root, root, emptyMap()))
        Files.createDirectories(command.state)
        Files.setPosixFilePermissions(command.state, PosixFilePermissions.fromString("rwx------"))
        Files.writeString(command.log, rejection(CoordinatorServerFailure.INTERRUPTED))
        Files.setPosixFilePermissions(command.log, PosixFilePermissions.fromString("rw-------"))
        val reported = rejection(CoordinatorServerFailure.SOCKET_PATH_REJECTED)
        val pauses = mutableListOf<String>()
        val host =
            LinuxPersistentCoordinatorServiceHost(
                userRuntimeBase = Files.createDirectory(root.resolve("run-user")),
                detach = { launch ->
                    Files.writeString(
                        launch.log,
                        "Picked up JAVA_TOOL_OPTIONS\n${reported.take(PARTIAL)}",
                        CREATE,
                        APPEND,
                    )
                    LaunchctlInvocation.Completed
                },
                observe = { SemanticPublicationState.Missing },
                pause = {
                    pauses += "pause"
                    Files.writeString(command.log, reported.drop(PARTIAL), APPEND)
                },
                invoke = { arguments, _ -> error("No manager can receive $arguments") },
            )
        assertEquals(
            Refinement.Rejected(PersistentCoordinatorServiceFailure.SOCKET_PATH_REJECTED),
            host.submitSemantic(command),
        )
        assertEquals(1, pauses.size)
    }

    private fun rejection(failure: CoordinatorServerFailure): String =
        Json.encodeToString(CoordinatorServerRejection(failure)) + "\n"

    private companion object {
        /** The first read sees a line that the service did not complete. */
        const val PARTIAL = 10
    }
}
