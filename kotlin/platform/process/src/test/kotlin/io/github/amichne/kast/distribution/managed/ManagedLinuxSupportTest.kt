package io.github.amichne.kast.distribution.managed

import io.github.amichne.kast.distribution.contract.RuntimeTarget
import io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.process.HostProcessInput
import io.github.amichne.kast.platform.process.HostProcessPlatform
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class ManagedLinuxSupportTest {
    @Test
    fun `bundled Linux fonts are named by absolute path in a private configuration`(@TempDir directory: Path) {
        val fixture = managedHeadlessFixture(directory)
        val installation =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessInstallation>>(
                    ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home"))
                )
                .value
        fun launch(): ManagedHeadlessLaunch =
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
        fun input() =
            assertInstanceOf<Refinement.Refined<HostProcessInput>>(
                    HostProcessPlatform.forTarget(RuntimeTarget.LINUX_X64).prepare(launch())
                )
                .value
        val withoutSupport = input()
        assertEquals(null, withoutSupport.environment["FONTCONFIG_FILE"])
        assertEquals(Refinement.Refined(Unit), withoutSupport.publish())
        assertFalse(Files.exists(fixture.state.resolve("fonts.conf")))

        val support = Files.createDirectories(Path.of(fixture.launch.home).resolve("lib/kast-linux-support"))
        val specification = input()
        val configuration = fixture.state.resolve("fonts.conf")
        assertEquals(configuration.toString(), specification.environment["FONTCONFIG_FILE"])
        assertEquals(support.resolve("lib").toString(), specification.environment["LD_LIBRARY_PATH"])
        assertEquals(null, specification.environment["FONTCONFIG_PATH"])
        assertEquals(Refinement.Refined(Unit), specification.publish())
        assertEquals(
            "<fontconfig><dir>$support/fonts</dir><cachedir prefix=\"xdg\">fontconfig</cachedir></fontconfig>\n",
            Files.readString(configuration),
        )
    }

    @Test
    fun `a font directory with markup characters stays one XML text node`() {
        val support = ManagedLinuxSupport.Bundled(Path.of("/opt/a&b<c>/support"), Path.of("/state"))
        assertEquals(
            "<fontconfig><dir>/opt/a&amp;b&lt;c&gt;/support/fonts</dir>" +
                "<cachedir prefix=\"xdg\">fontconfig</cachedir></fontconfig>\n",
            support.fontConfigurationContent,
        )
    }
}
