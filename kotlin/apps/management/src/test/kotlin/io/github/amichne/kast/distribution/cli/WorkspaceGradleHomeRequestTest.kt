package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironment
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A request that states the workspace's own Gradle home asks for the same Host as a request that states none. */
class WorkspaceGradleHomeRequestTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `stating the recorded Gradle home asks for the same Host as omitting it`() {
        val case = GradleHomeCase(temporary)
        val omitted = case.request(emptyMap())

        assertEquals(omitted, case.request(mapOf(GRADLE_HOME to case.recorded.toString())))
        val link = Files.createSymbolicLink(temporary.resolve("gradle-link"), case.recorded)
        assertEquals(omitted, case.request(mapOf(GRADLE_HOME to link.toString())))
    }

    @Test
    fun `another Gradle home stays a difference that names only the Gradle home`() {
        val case = GradleHomeCase(temporary)
        val omitted = case.request(emptyMap())
        val other = Files.createDirectory(temporary.toRealPath().resolve("other-gradle"))

        for (home in listOf(other, temporary.toRealPath().resolve("missing-gradle"))) {
            val requested = case.request(mapOf(GRADLE_HOME to home.toString()))
            assertEquals(
                RequestedHostSettings(omitted.environment + (GRADLE_HOME to home.toString()), omitted.delegated),
                requested,
            )
            assertNotEquals(omitted, requested)
        }
    }

    @Test
    fun `delegated inputs other than the Gradle home stay in the delegated identity`() {
        val case = GradleHomeCase(temporary)
        val selection = mapOf(GradleImportEnvironment.VARIABLES_SETTING to "TOKEN")
        val first = case.request(selection + ("TOKEN" to "first"))

        assertNotEquals(first.delegated, case.request(selection + ("TOKEN" to "second")).delegated)
        assertEquals(
            first,
            case.request(selection + ("TOKEN" to "first") + (GRADLE_HOME to case.recorded.toString())),
        )
    }
}

private const val GRADLE_HOME = "GRADLE_USER_HOME"

/** One created workspace whose recorded Gradle home is the default that its store selected. */
private class GradleHomeCase(temporary: Path) {
    private val fixture = productFixture(temporary)
    private val root: CanonicalRoot
    val recorded: Path

    init {
        val workspace = Files.createDirectory(temporary.resolve("workspace")).toRealPath()
        Files.writeString(workspace.resolve("settings.gradle.kts"), "")
        root = (FilesystemCanonicalRootDiscovery.discover(workspace) as CanonicalRootDiscovery.Discovered).root
        recorded =
            (ManagedWorkspaceQuery.open(
                    fixture.installation,
                    root,
                    emptyMap(),
                    WorkspaceSeedHostProbe { _, _, _ -> error("empty store has no donors") },
                ) as Refinement.Refined)
                .value
                .use { Path.of(it.environment.getValue(GRADLE_HOME)) }
    }

    fun request(environment: Map<String, String>): RequestedHostSettings =
        (ManagedWorkspaceQuery.openExisting(fixture.installation, root, environment) as Refinement.Refined).value.use {
            it.requestedHost
        }
}
