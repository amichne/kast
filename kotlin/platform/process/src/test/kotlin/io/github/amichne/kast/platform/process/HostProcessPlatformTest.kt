package io.github.amichne.kast.platform.process

import io.github.amichne.kast.distribution.contract.RuntimeTarget
import io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.distribution.managed.ManagedHeadlessInstallation
import io.github.amichne.kast.distribution.managed.ManagedHeadlessLaunch
import io.github.amichne.kast.distribution.managed.managedHeadlessFixture
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class HostProcessPlatformTest {
    private fun launch(directory: Path): ManagedHeadlessLaunch {
        val fixture = managedHeadlessFixture(directory)
        val install =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessInstallation>>(
                    ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home"))
                )
                .value
        return assertInstanceOf<Refinement.Refined<ManagedHeadlessLaunch>>(
                ManagedHeadlessLaunch.prepare(
                    install,
                    "/usr/bin:/bin",
                    HostIdleShutdown.Disabled,
                    HostHeapPolicy.Inherit,
                    ReadLimits.Default,
                )
            )
            .value
    }

    @Test
    fun `both Linux targets retain standard input EOF the private environment and exit status`(@TempDir root: Path) {
        for (target in listOf(RuntimeTarget.LINUX_ARM64, RuntimeTarget.LINUX_X64)) {
            val specification = launch(Files.createDirectory(root.resolve(target.name)))
            val executable = Path.of(specification.installation.launch.executable)
            Files.writeString(
                executable,
                """
                #!/bin/sh
                if read -r value; then exit 92; fi
                printf '%s\n' "${'$'}1" "${'$'}HOME" "${'$'}IDEA_JDK" "${'$'}GRADLE_USER_HOME" "${'$'}PATH"
                printf '%s\n' 'captured error' >&2
                exit 17
                """
                    .trimIndent(),
            )
            val platform = HostProcessPlatform.forTarget(target)
            val owned = assertInstanceOf<Refinement.Refined<HostChild>>(platform.start(specification)).value
            assertEquals(17, owned.exitStatus().toCompletableFuture().get(10, TimeUnit.SECONDS))
            assertFalse(owned.isAlive)
            val output = Files.readAllLines(specification.launcherLog)
            assertTrue(output.first().startsWith("heap_source="))
            val expected =
                listOf("HOME", "IDEA_JDK", "GRADLE_USER_HOME", "PATH").map { specification.environment.getValue(it) }
            assertEquals(listOf("kast-headless") + expected + "captured error", output.drop(1))
        }
    }

    @Test
    fun `a mismatched target or borrowed output prevents starting a child`(@TempDir root: Path) {
        val specification = launch(root)
        for (target in listOf(RuntimeTarget.MACOS_X64, RuntimeTarget.MACOS_ARM64)) {
            val result = HostProcessPlatform.forTarget(target).start(specification)
            assertEquals(Refinement.Rejected(HostStartFailure.WRONG_LAYOUT), result)
            assertFalse(Files.exists(specification.launcherLog))
        }
        val borrowed = Files.writeString(root.resolve("borrowed"), "untouched")
        Files.createSymbolicLink(specification.launcherLog, borrowed)
        val result = HostProcessPlatform.forTarget(RuntimeTarget.LINUX_X64).start(specification)
        assertEquals(Refinement.Rejected(HostStartFailure.FILES_UNAVAILABLE), result)
        assertEquals("untouched", Files.readString(borrowed))
    }

    @Test
    fun `a live process at the wrong executable or start never grants shutdown`(@TempDir root: Path) {
        val installation = launch(root).installation
        val self = ProcessHandle.current()
        val start = self.info().startInstant().orElseThrow().toEpochMilli()
        assertEquals(
            Refinement.Rejected(ProcessObservationFailure.START_MISMATCH),
            ManagedHostControl.observe(installation, self.pid(), start + 1),
        )
        assertEquals(
            Refinement.Rejected(ProcessObservationFailure.EXECUTABLE_MISMATCH),
            ManagedHostControl.observe(installation, self.pid(), start),
        )
    }

    @Test
    fun `the observer itself cannot be adopted as a surviving Host`() {
        val self = ProcessHandle.current()
        val info = self.info()
        assertEquals(
            Refinement.Rejected(ProcessObservationFailure.UNAVAILABLE),
            watchHost(self.pid(), info.startInstant().orElseThrow().toEpochMilli(), info.command().orElseThrow()),
        )
    }
}
