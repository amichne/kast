package io.github.amichne.kast.coordinator

import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.kernel.Validation
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RetiredSemanticStateTest {
    @Test
    fun `retirement consumes owned coordinator artifacts and preserves invocation state`() =
        withFenceableCoordinatorPayload { root, _ ->
            runBlocking {
                val command = semanticLaunchFixture(root)
                val run = Files.createDirectories(root.resolve("state/run"))
                val invocations = Files.createDirectory(run.resolve("one-shot"))
                val lock = Files.writeString(run.resolve("c.sock.lock"), "")
                Files.writeString(command.log, "coordinator log")
                Files.writeString(command.lock, "")
                val _ = fenceInstallation(root)
                val foreign = Files.writeString(command.state.resolve("foreign"), "preserve")
                assertEquals(
                    SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN,
                    retireFencedSemanticCoordinator(root, root),
                )
                assertTrue(Files.isRegularFile(lock))
                assertEquals("preserve", Files.readString(foreign))
                Files.delete(foreign)

                assertEquals(SemanticCoordinatorRetirement.ABSENT, retireFencedSemanticCoordinator(root, root))
                assertFalse(Files.exists(command.state))
                assertFalse(Files.exists(lock))
                assertTrue(Files.isDirectory(invocations))
                assertEquals(SemanticCoordinatorRetirement.ABSENT, retireFencedSemanticCoordinator(root, root))
            }
        }

    @Test
    fun `retirement consumes an abandoned startup and preserves a live one`() =
        withFenceableCoordinatorPayload { root, _ ->
            runBlocking {
                val command = semanticLaunchFixture(root)
                Files.writeString(command.log, "coordinator log")
                val _ = fenceInstallation(root)
                val live = checkNotNull(ServiceProcessIncarnation.capture(ProcessHandle.current()))
                writeServiceState(command.readiness, starting(root, live))
                val retained = Files.readAllBytes(command.readiness)
                assertEquals(
                    SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN,
                    retireFencedSemanticCoordinator(root, root),
                )
                assertArrayEquals(retained, Files.readAllBytes(command.readiness))

                Files.delete(command.readiness)
                writeServiceState(command.readiness, starting(root, exitedProcess()))
                assertEquals(SemanticCoordinatorRetirement.EXITED, retireFencedSemanticCoordinator(root, root))
                assertFalse(Files.exists(command.state))
            }
        }

    @Test
    fun `retirement consumes the coordinator state that an earlier release keyed by its Codex home`() =
        withFenceableCoordinatorPayload { root, _ ->
            runBlocking {
                val legacy = semanticLaunchFixture(root, InstalledSemanticCoordinator.legacyReadinessPath(root, root))
                Files.writeString(legacy.log, "coordinator log")
                Files.writeString(legacy.lock, "")
                val codexFile = Files.writeString(legacy.state.resolve("launch-environment"), "preserve")
                val _ = fenceInstallation(root)
                writeServiceState(legacy.readiness, starting(root, exitedProcess()))

                assertEquals(SemanticCoordinatorRetirement.EXITED, retireFencedSemanticCoordinator(root, root))
                assertFalse(Files.exists(legacy.readiness))
                assertFalse(Files.exists(legacy.log))
                assertFalse(Files.exists(legacy.lock))
                assertEquals("preserve", Files.readString(codexFile))

                Files.delete(codexFile)
                assertEquals(SemanticCoordinatorRetirement.ABSENT, retireFencedSemanticCoordinator(root, root))
                assertFalse(Files.exists(InstallationLayout.of(root).state.legacyBrokers))
            }
        }

    private fun starting(root: Path, process: ServiceProcessIncarnation) =
        CoordinatorServiceStateDocument.Starting(
            COORDINATOR_SERVICE_STATE_SCHEMA_VERSION,
            semanticServiceIdentity(root),
            UUID.randomUUID().toString(),
            COORDINATOR_VERSION,
            process,
        )

    @Test
    fun `retirement completes after the exact alias was already detached`() = withCoordinatorPayload { root, _ ->
        val run = Files.createDirectories(root.resolve("n".repeat(110)).resolve("state/run"))
        Files.setPosixFilePermissions(run, PosixFilePermissions.fromString("rwx------"))
        val socket = run.resolve("c.sock")
        val selected = CoordinatorEndpointAliases.prepare(run) as Validation.Validated
        val alias = selected.value.alias
        try {
            assertTrue(Files.isSymbolicLink(alias))
            Files.delete(alias)
            assertTrue(Files.isRegularFile(run.resolve("endpoint-alias.json")))
            assertEquals(Validation.validated(Unit), CoordinatorEndpointAliases.retire(socket))
            assertFalse(Files.exists(run.resolve("endpoint-alias.json")))
            assertTrue(Files.isDirectory(run))
        } finally {
            if (selected.value.validate() is Validation.Validated) Files.delete(alias)
        }
    }
}

internal fun semanticLaunchFixture(
    root: Path,
    readiness: Path = InstalledSemanticCoordinator.readinessPath(root),
): SemanticServiceLaunch {
    val executable = root.resolve("share/kast/libexec/kast-management")
    Files.createDirectories(executable.parent)
    Files.writeString(executable, "fixture")
    Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"))
    val command = checkNotNull(SemanticServiceLaunch.admit(root, root, emptyMap(), readiness))
    for (directory in generateSequence(command.state) { it.parent }.takeWhile { it != root }.toList().reversed()) {
        Files.createDirectories(directory)
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
    }
    return command
}
