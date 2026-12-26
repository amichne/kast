package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSource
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
    fun `another Gradle home in the caller environment is rejected and names the recorded home`() {
        val case = GradleHomeCase(temporary)
        val other = Files.createDirectory(temporary.toRealPath().resolve("other-gradle"))
        val missing = temporary.toRealPath().resolve("missing-gradle")

        for (home in listOf(other, missing)) {
            val conflict = case.conflict(home, ConfigurationSource.PROCESS_ENVIRONMENT, "PROCESS_ENVIRONMENT")
            val environment = mapOf(GRADLE_HOME to home.toString())
            assertEquals(conflict, case.existing(environment))
            assertEquals(conflict, case.prepare(environment))
        }
        val _ = case.request(emptyMap())
    }

    @Test
    fun `another saved Gradle home is rejected and names the file that sets it`() {
        val case = GradleHomeCase(temporary)
        val other = Files.createDirectory(temporary.toRealPath().resolve("other-gradle"))
        val installation = Files.createDirectories(case.installation.resolve("config")).resolve("environment")
        Files.writeString(installation, "$GRADLE_HOME=$other\n")

        val rejected = case.conflict(other, ConfigurationSource.SAVED_INSTALLATION, installation.toString())
        assertEquals(rejected, case.existing(emptyMap()))
        val _ = case.request(mapOf(GRADLE_HOME to case.recorded.toString()))
    }

    @Test
    fun `status compares a saved Gradle home that does not exist instead of failing`() {
        val case = GradleHomeCase(temporary)
        val saved = Files.createDirectories(case.installation.resolve("config")).resolve("environment")
        assertEquals(Observation.verified(WorkspaceDependencyMatch.MATCHES_CREATION), case.savedMatch())

        Files.writeString(saved, "$GRADLE_HOME=${temporary.toRealPath().resolve("missing-gradle")}\n")

        assertEquals(Observation.verified(WorkspaceDependencyMatch.DIFFERS_FROM_CREATION), case.savedMatch())
    }

    @Test
    fun `a workspace created with its own Gradle home accepts a request that omits it`() {
        val own = Files.createDirectory(temporary.toRealPath().resolve("own-gradle"))
        val case = GradleHomeCase(temporary, mapOf(GRADLE_HOME to own.toString()))

        assertEquals(own, case.recorded)
        assertEquals(case.request(mapOf(GRADLE_HOME to own.toString())), case.request(emptyMap()))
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

/** One created workspace. [recorded] is the Gradle home that its creation under [creation] fixed. */
private class GradleHomeCase(temporary: Path, creation: Map<String, String> = emptyMap()) {
    private val fixture = productFixture(temporary)
    private val root: CanonicalRoot
    val installation: Path = fixture.installation
    val recorded: Path

    init {
        val workspace = Files.createDirectory(temporary.resolve("workspace")).toRealPath()
        Files.writeString(workspace.resolve("settings.gradle.kts"), "")
        root = (FilesystemCanonicalRootDiscovery.discover(workspace) as CanonicalRootDiscovery.Discovered).root
        recorded = (prepare(creation) as Refinement.Refined).value.use { Path.of(it.environment.getValue(GRADLE_HOME)) }
    }

    fun prepare(environment: Map<String, String>) =
        ManagedWorkspaceQuery.open(
            installation,
            root,
            environment,
            WorkspaceSeedHostProbe { _, _, _ -> error("empty store has no donors") },
        )

    fun existing(environment: Map<String, String>) = ManagedWorkspaceQuery.openExisting(installation, root, environment)

    fun request(environment: Map<String, String>): RequestedHostSettings =
        (existing(environment) as Refinement.Refined).value.use { it.requestedHost }

    fun savedMatch(): Observation<WorkspaceDependencyMatch> =
        requireNotNull(readWorkspaceStatuses(installation.parent, WorkspaceScope.All, installation.parent).value)
            .filterIsInstance<ManagedWorkspaceStatus.Recorded>()
            .single()
            .savedDependencyConfiguration

    fun conflict(requested: Path, source: ConfigurationSource, location: String) =
        Refinement.Rejected(
            WorkspaceConfigurationConflict.GradleHome(
                recorded.toString(),
                requested.toString(),
                source,
                location,
                root.path.toString(),
            )
        )
}
