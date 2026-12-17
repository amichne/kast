package io.github.amichne.kast.distribution.managed

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class ManagedHeadlessInstallationTest {
    @Test
    fun `private state admits exact assembly and rejects borrowed HOME`(@TempDir directory: Path) {
        val fixture = fixture(directory)
        val admitted =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessInstallation>>(
                    ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home"))
                )
                .value
        assertEquals(fixture.launch, admitted.launch)
        assertEquals(fixture.state, admitted.state)
        assertEquals(fixture.plugins, admitted.plugins)
        assertEquals(
            Refinement.Rejected(ManagedHeadlessInstallationFailure.SHARED_STATE),
            ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.root),
        )
    }

    @Test
    fun `263 assembly preserves the platform record and rejects an unreviewed successor`(@TempDir directory: Path) {
        val fixture = fixture(directory, "263.7307.200")
        val actual =
            assertInstanceOf<Refinement.Refined<ManagedHeadlessInstallation>>(
                    ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home"))
                )
                .value
        assertEquals("263.7307.200", actual.assembly.platformBuild)
        assertEquals("263.7307.200-IJ", actual.assembly.kotlinPluginBuild)
        val original = Json.decodeFromString<ManagedHeadlessAssemblyRecord>(Files.readString(fixture.manifest))
        Files.writeString(
            fixture.manifest,
            Json.encodeToString(original.copy(platformBuild = "264.1.1", kotlinPluginBuild = "264.1.1-IJ")),
        )
        assertEquals(
            Refinement.Rejected(ManagedHeadlessInstallationFailure.INVALID_ASSEMBLY),
            ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home")),
        )
    }

    @Test
    fun `shutdown reads the assembly of a recorded runtime such as the pinned baseline`(@TempDir directory: Path) {
        // Shutdown admits this record before it stops an existing Host, so a recorded older line stays readable.
        for ((index, build) in listOf(pinnedBaselinePlatformBuild(), "262.10315.125").withIndex()) {
            val fixture = fixture(Files.createDirectory(directory.resolve("r$index")), build)
            val home = fixture.state.resolve("home")
            val resolved = ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, home)
            val actual = assertInstanceOf<Refinement.Refined<ManagedHeadlessInstallation>>(resolved).value
            assertEquals(build, actual.assembly.platformBuild)
        }
    }

    @Test
    fun `changed bootstrap rejects ownership`(@TempDir directory: Path) {
        val fixture = fixture(directory)
        Files.writeString(fixture.bootstrap, "changed")
        assertEquals(
            Refinement.Rejected(ManagedHeadlessInstallationFailure.BOOTSTRAP_CHANGED),
            ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home")),
        )
    }

    @Test
    fun `missing assembly never selects desktop`(@TempDir directory: Path) {
        val fixture = fixture(directory)
        Files.delete(fixture.manifest)
        assertEquals(
            Refinement.Rejected(ManagedHeadlessInstallationFailure.INVALID_ASSEMBLY),
            ManagedHeadlessInstallation.resolve(fixture.launch, fixture.state, fixture.state.resolve("home")),
        )
    }

    private fun fixture(directory: Path, build: String = "263.8311.190") = managedHeadlessFixture(directory, build)
}
