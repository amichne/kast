package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.contract.gradle.GradleModelRelocationRecord
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A new workspace receives a stopped sibling's imported Gradle model for its first Host to move. */
class WorkspaceSeedModelTest {
    @Test
    fun `a stopped sibling's complete model reaches the recipient's layout with a relocation record`(
        @TempDir temporary: Path
    ) {
        val (store, runtime, gradle) = stores(temporary)
        val donor = sibling(store, runtime, temporary, gradle, "donor")
        replaceExit(donor, exitRecord())
        val donorFiles = projectFixture(donor)
        val recipient = sibling(store, runtime, temporary, gradle, "recipient")
        val system = recipient.state.resolve("system")
        val record =
            (readContainerRecord<GradleModelRelocationRecord>(GradleModelRelocationRecord.path(system))
                    as Refinement.Refined)
                .value
        assertEquals(donor.workspace.toString(), record.from)
        assertEquals(recipient.workspace.toString(), record.to)
        val donorLayout = IndexProjectLayout(donor.workspace)
        val recipientLayout = IndexProjectLayout(recipient.workspace)
        // Every selected file but the root-bound workspace model cache moves, with only its selected components.
        val expected = donorFiles.mapNotNull { (name, content) ->
            when (val placement = donorLayout.relocated(name.removePrefix("system/"), recipientLayout)) {
                is ProjectFilePlacement.Moved -> placement.name to content
                ProjectFilePlacement.RootBound -> null
                ProjectFilePlacement.Foreign -> fail("the fixture holds only project files: $name")
            }
        }
        assertEquals(expected.map { it.first }.sorted(), record.files)
        for ((name, content) in expected) assertTrue(content in Files.readString(system.resolve(name)), name)
        assertTrue(record.files.none { "project-model-cache" in it })
        assertTrue(record.files.all { name -> "private-value" !in Files.readString(system.resolve(name)) })
        val stored = Files.walk(system.resolve("projects")).use { paths -> paths.filter(Files::isRegularFile).count() }
        assertEquals(record.files.count { it.startsWith("projects/") }.toLong(), stored)
    }

    @Test
    fun `a running sibling's model reaches a new workspace from the snapshot that saved it`(@TempDir temporary: Path) {
        val (store, runtime, gradle) = stores(temporary)
        val donor = sibling(store, runtime, temporary, gradle, "donor")
        replaceExit(donor, exitRecord())
        projectFixture(donor)
        // The first recipient's seed captures the stopped donor's index and model into the snapshot.
        sibling(store, runtime, temporary, gradle, "first")
        // The donor runs again and its live model is not readable as a seed.
        val launch = SelectedIdeInstallation.resolve(donor.runtime.home) as SelectedIdeLaunch.Resolved
        val plugins = SelectedIdeInstallation.pluginRoot(launch, donor.home) as Refinement.Refined
        Files.writeString(plugins.value.value.parent.resolve(".lock"), "running")
        Files.walk(donor.state.resolve("system/projects")).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::delete)
        }
        val recipient = sibling(store, runtime, temporary, gradle, "recipient")
        assertTrue(seedResult(recipient) is WorkspaceSeedResult.SnapshotSeeded)
        val system = recipient.state.resolve("system")
        val record =
            (readContainerRecord<GradleModelRelocationRecord>(GradleModelRelocationRecord.path(system))
                    as Refinement.Refined)
                .value
        assertEquals(donor.workspace.toString(), record.from)
        assertEquals(recipient.workspace.toString(), record.to)
        assertTrue(record.files.isNotEmpty())
        assertTrue(record.files.all { Files.isRegularFile(system.resolve(it)) })
    }

    @Test
    fun `a sibling without a complete model gives the recipient its index alone`(@TempDir temporary: Path) {
        val (store, runtime, gradle) = stores(temporary)
        val donor = sibling(store, runtime, temporary, gradle, "donor")
        replaceExit(donor, exitRecord())
        val donorFiles = projectFixture(donor)
        // The module table names a module whose file is gone, so the model is incomplete.
        Files.delete(donor.state.resolve(donorFiles.keys.single { it.endsWith("/demo.xml") }))
        assertIndexAlone(sibling(store, runtime, temporary, gradle, "recipient"))
    }

    @Test
    fun `a donor with other build files gives the recipient its index alone`(@TempDir temporary: Path) {
        val (store, runtime, gradle) = stores(temporary)
        val donor = sibling(store, runtime, temporary, gradle, "donor", "rootProject.name = \"other\"")
        replaceExit(donor, exitRecord())
        projectFixture(donor)
        assertIndexAlone(sibling(store, runtime, temporary, gradle, "recipient"))
    }

    private fun assertIndexAlone(recipient: AdmittedContainer) {
        assertTrue(seedResult(recipient) is WorkspaceSeedResult.Seeded)
        assertFalse(Files.exists(GradleModelRelocationRecord.path(recipient.state.resolve("system"))))
        assertFalse(Files.exists(recipient.state.resolve("system/projects")))
        assertFalse(Files.exists(recipient.state.resolve("system/kast-projects")))
    }

    private fun stores(temporary: Path): Triple<ContainerStore, AdmittedContainerRuntime, Path> {
        val store =
            ContainerStore(
                temporary.toRealPath().resolve("store"),
                platform(),
                WorkspaceSeedHostProbe { _, _, _ -> WorkspaceSeedEndpoint.HOST_UNAVAILABLE },
            )
        val gradle = Files.createDirectory(temporary.resolve("gradle")).toRealPath()
        return Triple(store, containerRuntimeFixture(store), gradle)
    }

    /** A shared workspace whose build files decide its donor's affinity. */
    private fun sibling(
        store: ContainerStore,
        runtime: AdmittedContainerRuntime,
        temporary: Path,
        gradle: Path,
        name: String,
        settings: String = "rootProject.name = \"demo\"",
    ): AdmittedContainer {
        val admitted = creation(store, temporary, name, gradle, WorkspaceDependencySharing.SHARED)
        Files.writeString(admitted.workspace.resolve("settings.gradle.kts"), settings)
        return (store.create(admitted, runtime) as Refinement.Refined).value
    }
}
