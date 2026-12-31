package io.github.amichne.kast.distribution.managed

import io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class ManagedHeadlessGradleImportOptionsTest {
    @Test
    fun `private launch publishes one complete Gradle model without download progress events`(
        @TempDir directory: Path
    ) {
        assertEquals(
            listOf(
                "-Dgradle.phased.sync.enabled=false",
                "-Dgradle.output.sync.progress.events=false",
                "-Dgradle.compatibility.update.interval=0",
            ),
            privateLaunchOptions(directory).filter { it.startsWith("-Dgradle.") },
        )
    }

    @Test
    fun `private launch never binds an unresolved project SDK to a machine JDK`(@TempDir directory: Path) {
        assertEquals(
            listOf("-Dunknown.sdk.auto=false"),
            privateLaunchOptions(directory).filter { it.startsWith("-Dunknown.sdk") },
        )
    }

    @Test
    fun `private launch downloads neither the Gradle version list nor the Marketplace plugin list`(
        @TempDir directory: Path
    ) {
        val downloads = listOf("-Dgradle.compatibility.", "-Didea.plugins.host=")
        assertEquals(
            listOf("-Dgradle.compatibility.update.interval=0", "-Didea.plugins.host=https://plugins.invalid"),
            privateLaunchOptions(directory).filter { option -> downloads.any(option::startsWith) },
        )
    }

    @Test
    fun `private launch records where each scanned library is`(@TempDir directory: Path) {
        assertEquals(
            listOf("-Dintellij.indexes.diagnostics.should.dump.provider.root.paths=true"),
            privateLaunchOptions(directory).filter { it.startsWith("-Dintellij.indexes.") },
        )
    }

    private fun privateLaunchOptions(directory: Path): List<String> {
        val fixture = managedHeadlessFixture(directory)
        val installation =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessInstallation>>(
                    ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home"))
                )
                .value
        val launch =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessLaunch>>(
                    ManagedHeadlessLaunch.prepare(
                        installation,
                        "/usr/bin:/bin",
                        HostIdleShutdown.Disabled,
                        HostHeapPolicy.Inherit,
                        ReadLimits.Default,
                    )
                )
                .value
        return launch.options.lines()
    }
}
