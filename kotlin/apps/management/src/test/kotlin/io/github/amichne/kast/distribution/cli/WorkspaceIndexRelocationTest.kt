package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.contract.gradle.CheckoutEvidence
import io.github.amichne.kast.distribution.contract.gradle.GradleModelRelocationRecord
import io.github.amichne.kast.distribution.contract.gradle.SavedGradleImport
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceIndexRelocationTest {
    @Test
    fun `a private archive moves its model to another checkout of the same build`(@TempDir temporary: Path) {
        val archive = PreparedBuild(temporary)
        val recipient = archive.open()
        val system = recipient.state.resolve("system")
        val record = readContainerRecord<GradleModelRelocationRecord>(GradleModelRelocationRecord.path(system))
        assertTrue(record is Refinement.Refined, record.toString())
        val move = (record as Refinement.Refined).value
        assertEquals(archive.origin.toString(), move.from)
        assertEquals(recipient.workspace.toString(), move.to)
        val seed = seedResult(recipient) as WorkspaceSeedResult.SnapshotSeeded
        assertEquals(WorkspaceSeedAffinity.SAME_BUILD_INPUTS, seed.affinity)
        assertEquals("index", Files.readString(system.resolve("index/saved")))
        val cache = "projects/checkout.${Integer.toHexString(move.to.hashCode())}"
        assertEquals("gradle-model", Files.readString(system.resolve("$cache/external_build_system/project.dat")))
        assertTrue(move.files.all { Files.isRegularFile(system.resolve(it)) })
        assertFalse(Files.exists(system.resolve("$cache/project-model-cache")))
        assertFalse(Files.exists(archive.origin))
        assertTrue(Files.isRegularFile(archive.savedModel))
        assertFalse(Files.exists(GradleModelRelocationRecord.path(archive.snapshot)))
    }

    @Test
    fun `an archive with the checkout of its import tells the recipient to compare it`(@TempDir temporary: Path) {
        val evidence = CheckoutEvidence.Known(portableCheckout("a"))
        val archive = PreparedBuild(temporary, checkout = evidence)
        assertEquals(IndexModel.Present.Portable, archive.model)
        val system = archive.open().state.resolve("system")
        val project = Files.list(system.resolve("kast-projects")).use { it.toList().single() }
        val saved = Files.readString(project.resolve(".idea/workspace.xml"))
        assertTrue(SavedGradleImport.ARCHIVED in saved, saved)
        assertFalse(SavedGradleImport.CHECKOUT in saved, saved)
    }

    @Test
    fun `the libraries that the import wrote travel beside the model`(@TempDir temporary: Path) {
        val library = extractedLibrary("lib-commonMain.klib")
        val archive =
            PreparedBuild(temporary, checkout = CheckoutEvidence.Known(portableCheckout("a", listOf(library))))
        val system = archive.open().state.resolve("system")
        val record = readContainerRecord<GradleModelRelocationRecord>(GradleModelRelocationRecord.path(system))
        val move = (record as Refinement.Refined).value
        assertEquals(1, move.files.count { it.endsWith("/.idea/kast-libraries/lib-commonMain.klib") })
        val same = archive.reopen().state.resolve("system/kast-projects")
        val copies = Files.walk(same).use { paths -> paths.filter { it.endsWith("lib-commonMain.klib") }.toList() }
        assertEquals(listOf("library"), copies.map(Files::readString))
    }

    @Test
    fun `another build receives the portable index alone`(@TempDir temporary: Path) {
        val archive = PreparedBuild(temporary)
        assertOnlyIndex(archive.open("rootProject.name = \"other\""))
    }

    @Test
    fun `a prepared export without build evidence stays at version two`(@TempDir temporary: Path) {
        assertOnlyIndex(PreparedBuild(temporary, settings = null).open())
    }

    @Test
    fun `a changed project file in the snapshot prevents relocation even when build files match`(
        @TempDir temporary: Path
    ) {
        val archive = PreparedBuild(temporary)
        Files.writeString(archive.savedModel, "tampered")
        assertOnlyIndex(archive.open())
    }

    @Test
    fun `a missing cache JAR relative to the original root prevents relocation`(@TempDir temporary: Path) {
        val archive = PreparedBuild(temporary)
        Files.delete(archive.binaries.first())
        assertOnlyIndex(archive.open())
    }

    @Test
    fun `a version three archive at its original path keeps the root-bound cache`(@TempDir temporary: Path) {
        val archive = PreparedBuild(temporary)
        val system = archive.reopen().state.resolve("system")
        val cache = "projects/donor.${Integer.toHexString(archive.origin.toString().hashCode())}"
        assertEquals("workspace-model", Files.readString(system.resolve("$cache/project-model-cache/cache.data")))
        assertFalse(Files.exists(GradleModelRelocationRecord.path(system)))
    }

    private fun assertOnlyIndex(recipient: AdmittedContainer) {
        val system = recipient.state.resolve("system")
        assertEquals("index", Files.readString(system.resolve("index/saved")))
        assertFalse(Files.exists(GradleModelRelocationRecord.path(system)))
        assertFalse(Files.exists(system.resolve("projects")))
        assertFalse(Files.exists(system.resolve("kast-projects")))
    }
}

/** Only the ZIP and the shared Gradle home survive the move between checkouts. */
private class PreparedBuild(
    private val temporary: Path,
    settings: String? = SETTINGS,
    checkout: CheckoutEvidence? = null,
) {
    private val store = artifactStore(temporary)
    private val runtime = containerRuntimeFixture(store)
    val origin: Path
    val binaries: List<Path>
    val snapshot: Path
    val savedModel: Path
    val model: IndexModel

    init {
        val donor = checkout(temporary, "donor", settings)
        origin = donor.workspace
        replaceExit(donor, exitRecord())
        val zip = temporary.resolve("prepared.zip")
        val version = if (settings == null) 2 else if (checkout == null) 3 else 4
        binaries = cachedLibraryArtifact(store, donor, zip, expectedVersion = version, checkout = checkout)
        model = (readIndexLibraries(zip) as Refinement.Refined).value.manifest.model
        deleteTree(store.containers)
        deleteTree(origin)
        assertEquals(
            WorkspaceIndexImport.Installed(donor.id.text),
            importWorkspaceIndex(store, runtime, store.sharedGradleHome, zip),
        )
        assertFalse(Files.exists(store.containers))
        snapshot = store.root.resolve("shared/seeds").resolve(snapshots(store).single()).resolve("system")
        val cache = "projects/donor.${Integer.toHexString(origin.toString().hashCode())}"
        savedModel = snapshot.resolve("$cache/external_build_system/project.dat")
        binaries.forEach {
            Files.createDirectories(it.parent)
            Files.createFile(it)
        }
    }

    fun open(settings: String = SETTINGS): AdmittedContainer =
        checkout(Files.createDirectories(temporary.resolve("job/nested")), "checkout", settings)

    fun reopen(): AdmittedContainer = checkout(temporary, "donor", SETTINGS)

    private fun checkout(parent: Path, name: String, settings: String?): AdmittedContainer {
        val admitted = creation(store, parent, name, null, WorkspaceDependencySharing.SHARED)
        if (settings != null) Files.writeString(admitted.workspace.resolve("settings.gradle.kts"), settings)
        Files.writeString(admitted.workspace.resolve("Source.kt"), "class ${name.replaceFirstChar { it.uppercase() }}")
        return (store.create(admitted, runtime) as Refinement.Refined).value
    }

    private companion object {
        const val SETTINGS = "rootProject.name = \"demo\""
    }
}
