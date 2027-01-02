package io.github.amichne.kast.distribution.managed

import io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class ManagedHeadlessLocaleTest {
    @Test
    fun `a JVM with the Host environment can name a file outside ASCII`(@TempDir directory: Path) {
        val fixture = managedHeadlessFixture(directory, "263.8311.190")
        val installation =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessInstallation>>(
                    ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home"))
                )
                .value
        val launch =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessLaunch>>(
                    ManagedHeadlessLaunch.prepare(
                        runtime = installation,
                        executablePath = "/usr/bin:/bin",
                        idleShutdown = HostIdleShutdown.Disabled,
                        maxHeap = HostHeapPolicy.Inherit,
                        readLimits = ReadLimits.Default,
                    )
                )
                .value
        val settings = Files.createFile(directory.resolve("settings"))
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val jvm =
            ProcessBuilder(java, "-XshowSettings:properties", "-version")
                .redirectErrorStream(true)
                .redirectOutput(settings.toFile())
                .apply {
                    environment().clear()
                    environment().putAll(launch.environment)
                }
                .start()
        assertEquals(0, jvm.waitFor())
        assertEquals(
            listOf("sun.jnu.encoding = UTF-8"),
            Files.readAllLines(settings).map { it.trim() }.filter { it.startsWith("sun.jnu.encoding") },
        )
    }
}
