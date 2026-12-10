package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitIndexState
import io.github.amichne.kast.distribution.contract.HostExitReason
import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceIndexArtifactTest {
    @Test
    fun `an exported index seeds a new workspace in a fresh store at the same paths`(@TempDir temporary: Path) {
        val producer = artifactStore(temporary)
        val runtime = containerRuntimeFixture(producer)
        val donor = create(producer, temporary, "donor", runtime)
        recordExit(donor)
        Files.writeString(donor.state.resolve("system/index/library-index"), "settled")
        Files.writeString(donor.state.resolve("system/caches/records"), "file records")
        Files.createDirectories(donor.state.resolve("system/projects"))
        Files.writeString(donor.state.resolve("system/projects/model"), "names the donor's workspace")
        val artifact = temporary.resolve("index.zip")
        val retired = mutableListOf<ContainerId>()

        val exported =
            exportWorkspaceIndex(producer, donor.owned, artifact) {
                retired += it.id
                Refinement.Refined(Unit)
            }

        assertTrue(exported is WorkspaceIndexExport.Exported, exported.toString())
        assertEquals(listOf(donor.id), retired)
        val names = ZipFile(artifact.toFile()).use { zip -> zip.entries().toList().map { it.name } }
        assertEquals("kast-index.json", names.first())
        assertTrue("system/index/library-index" in names && "system/caches/records" in names, names.toString())
        assertFalse(names.any { it.startsWith("system/projects") }, names.toString())

        // Another machine with the same paths: the installer restores the same runtime, but no container or snapshot.
        deleteTree(producer.root.resolve("containers"))
        deleteTree(producer.root.resolve("shared"))
        val consumer = artifactStore(temporary)
        assertEquals(
            WorkspaceIndexImport.Installed(donor.id.text),
            importWorkspaceIndex(consumer, runtime, consumer.sharedGradleHome, artifact),
        )
        val recipient = create(consumer, temporary, "recipient", runtime)
        assertEquals(
            WorkspaceSeedResult.SnapshotSeeded(donor.id.text, WorkspaceSeedTransfer.Cloned),
            seedResult(recipient),
        )
        assertEquals("settled", Files.readString(recipient.state.resolve("system/index/library-index")))
        assertEquals("file records", Files.readString(recipient.state.resolve("system/caches/records")))
        assertFalse(Files.exists(recipient.state.resolve("system/projects/model")))
    }

    @Test
    fun `an imported index seeds by copy where the filesystem refuses to clone`(@TempDir temporary: Path) {
        val producer = artifactStore(temporary)
        val runtime = containerRuntimeFixture(producer)
        val artifact = exportedArtifact(producer, temporary, runtime)
        deleteTree(producer.root.resolve("containers"))
        deleteTree(producer.root.resolve("shared"))
        // ext4, tmpfs, and XFS without reflink refuse every clone.
        val consumer =
            ContainerStore(
                producer.root,
                producer.platform,
                { _, _, _ -> WorkspaceSeedEndpoint.UNPROVEN },
                { _, _, _ -> WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED) },
            )
        val imported = importWorkspaceIndex(consumer, runtime, consumer.sharedGradleHome, artifact)
        val donor = (imported as WorkspaceIndexImport.Installed).donor
        val recipient = create(consumer, temporary, "recipient", runtime)
        assertEquals(
            WorkspaceSeedResult.SnapshotSeeded(
                donor,
                WorkspaceSeedTransfer.Copied(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED),
            ),
            seedResult(recipient),
        )
        assertEquals("settled", Files.readString(recipient.state.resolve("system/index/library-index")))
        assertEquals("file records", Files.readString(recipient.state.resolve("system/caches/records")))
    }

    @Test
    fun `an import names every fact that differs and installs nothing`(@TempDir temporary: Path) {
        val platform = (ContainerPlatform.current() as Refinement.Refined).value
        val artifact = IndexTarget(IndexStorage(platform, "263.1", "a".repeat(64)), Path.of("/a/store"), Path.of("/g"))
        val local = IndexTarget(IndexStorage(platform, "263.1", "b".repeat(64)), Path.of("/b/store"), Path.of("/g"))
        assertEquals(
            IndexImportDecision.Rejected(
                listOf(
                    IndexMismatch.Storage(artifact.storage, local.storage),
                    IndexMismatch.StoreRoot(artifact.storeRoot.toString(), local.storeRoot.toString()),
                )
            ),
            decideIndexImport(artifact, local),
        )
        assertEquals(
            IndexImportDecision.Accepted(WorkspaceSeedSnapshots.snapshotKey(local.storage, local.gradleHome)),
            decideIndexImport(local, local),
        )

        val store = artifactStore(temporary)
        val runtime = containerRuntimeFixture(store)
        val artifactFile = exportedArtifact(store, temporary, runtime)
        val elsewhere = Files.createDirectories(temporary.resolve("other-gradle")).toRealPath()
        assertEquals(
            WorkspaceIndexImport.Mismatched(
                listOf(IndexMismatch.GradleHome(store.sharedGradleHome.toString(), elsewhere.toString()))
            ),
            importWorkspaceIndex(store, runtime, elsewhere, artifactFile),
        )
        assertEquals(emptyList<String>(), snapshots(store))
    }

    @Test
    fun `an entry outside index storage or a missing manifest rejects the whole artifact`(@TempDir temporary: Path) {
        val store = artifactStore(temporary)
        val runtime = containerRuntimeFixture(store)
        val exported = exportedArtifact(store, temporary, runtime)
        deleteTree(store.root.resolve("shared/seeds"))
        for (hostile in listOf("system/index/../../../escape", "system/projects/model", "/system/index/absolute")) {
            val artifact = rewritten(exported, temporary.resolve("hostile.zip")) { add(hostile to "payload") }
            assertEquals(
                WorkspaceIndexImport.Defective(IndexArtifactDefect.ENTRY_REJECTED),
                importWorkspaceIndex(store, runtime, store.sharedGradleHome, artifact),
                hostile,
            )
            assertEquals(emptyList<String>(), snapshots(store), hostile)
        }
        assertFalse(Files.exists(temporary.resolve("escape")))
        val unordered = rewritten(exported, temporary.resolve("unordered.zip")) { add(0, "system/index/first" to "x") }
        assertEquals(
            WorkspaceIndexImport.Defective(IndexArtifactDefect.MANIFEST_MISSING),
            importWorkspaceIndex(store, runtime, store.sharedGradleHome, unordered),
        )
        val partial =
            rewritten(exported, temporary.resolve("partial.zip")) { removeAll { it.first.startsWith("system/caches") } }
        assertEquals(
            WorkspaceIndexImport.Defective(IndexArtifactDefect.STORAGE_INCOMPLETE),
            importWorkspaceIndex(store, runtime, store.sharedGradleHome, partial),
        )
        assertEquals(emptyList<String>(), snapshots(store))
    }

    @Test
    fun `export refuses a running Host, an unsettled index, and a failed stop without writing`(
        @TempDir temporary: Path
    ) {
        val store = artifactStore(temporary)
        val runtime = containerRuntimeFixture(store)
        val output = temporary.resolve("index.zip")
        val unsettled = create(store, temporary, "unsettled", runtime)
        assertEquals(
            WorkspaceIndexExport.Rejected(IndexExportFailure.NotSettled(ContainerFailure.INVALID_RECORD)),
            exportWorkspaceIndex(store, unsettled.owned, output) { Refinement.Refined(Unit) },
        )
        val running = create(store, temporary, "running", runtime)
        recordExit(running)
        markRunning(running)
        assertEquals(
            WorkspaceIndexExport.Rejected(IndexExportFailure.HostRunning),
            exportWorkspaceIndex(store, running.owned, output) { Refinement.Refined(Unit) },
        )
        val failing = create(store, temporary, "failing", runtime)
        recordExit(failing)
        assertEquals(
            WorkspaceIndexExport.Rejected(IndexExportFailure.Retirement(ContainerFailure.SHUTDOWN_FAILED)),
            exportWorkspaceIndex(store, failing.owned, output) {
                Refinement.Rejected(ContainerFailure.SHUTDOWN_FAILED)
            },
        )
        assertEquals(
            listOf("failing", "running", "store", "unsettled"),
            Files.list(temporary).use { entries ->
                entries.map { it.fileName.toString() }.filter { !it.startsWith("payload-") }.sorted().toList()
            },
        )
    }
}

private const val LIFETIME = "123e4567-e89b-12d3-a456-426614174000"

private fun artifactStore(temporary: Path): ContainerStore =
    ContainerStore(
        temporary.toRealPath().resolve("store"),
        (ContainerPlatform.current() as Refinement.Refined).value,
        { _, _, _ -> WorkspaceSeedEndpoint.UNPROVEN },
        ::copyStorage,
    )

private fun exportedArtifact(store: ContainerStore, temporary: Path, runtime: AdmittedContainerRuntime): Path {
    val donor = create(store, temporary, "donor", runtime)
    recordExit(donor)
    Files.writeString(donor.state.resolve("system/index/library-index"), "settled")
    Files.writeString(donor.state.resolve("system/caches/records"), "file records")
    val artifact = temporary.resolve("index.zip")
    val exported = exportWorkspaceIndex(store, donor.owned, artifact) { Refinement.Refined(Unit) }
    assertTrue(exported is WorkspaceIndexExport.Exported, exported.toString())
    return artifact
}

/** Rewrites an artifact's entries in order; a name ending in `/` is a directory. */
private fun rewritten(
    source: Path,
    target: Path,
    edit: MutableList<Pair<String, String>>.() -> Unit,
): Path {
    val entries =
        ZipFile(source.toFile()).use { zip ->
            zip.entries().toList().map {
                it.name to zip.getInputStream(it).use { input -> String(input.readAllBytes()) }
            }
        }
    val edited = entries.toMutableList().apply(edit)
    Files.deleteIfExists(target)
    ZipOutputStream(Files.newOutputStream(target)).use { output ->
        for ((name, content) in edited) {
            output.putNextEntry(ZipEntry(name))
            output.write(content.toByteArray())
            output.closeEntry()
        }
    }
    return target
}

private fun snapshots(store: ContainerStore): List<String> {
    val seeds = store.root.resolve("shared/seeds")
    if (Files.notExists(seeds)) return emptyList()
    return Files.list(seeds)
        .use { entries -> entries.map { it.fileName.toString() }.toList() }
        .filter { !it.endsWith(".lock") }
}

private fun deleteTree(root: Path) {
    if (Files.notExists(root)) return
    Files.walk(root).use { paths -> for (path in paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path) }
}

/** Stands in for a filesystem clone with a real copy, so the recipient's bytes prove where its storage came from. */
private fun copyStorage(source: Path, destination: Path, scope: WorkspaceSeedScope): WorkspaceSeedClone {
    val paths = scope.storage(source).flatMap { directory -> Files.walk(directory).use { it.toList() } }
    for (path in paths) {
        val target = destination.resolve(source.relativize(path))
        if (Files.isDirectory(path)) Files.createDirectories(target) else Files.copy(path, target)
    }
    return WorkspaceSeedClone.Completed
}

private fun create(
    store: ContainerStore,
    temporary: Path,
    name: String,
    runtime: AdmittedContainerRuntime,
): AdmittedContainer {
    val workspace = Files.createDirectories(temporary.resolve(name)).toRealPath()
    val creation =
        (store.admitCreation(
                ContainerCommand.Create(name, null, null, false),
                workspace,
                WorkspaceDependencySharing.SHARED,
            ) as Refinement.Refined)
            .value
    return (store.create(creation, runtime) as Refinement.Refined).value
}

private fun recordExit(container: AdmittedContainer) {
    for (storage in WORKSPACE_SEED_STORAGE) Files.createDirectories(container.state.resolve("system/$storage"))
    writeContainerRecord(
        HostExitRecord.path(container.state),
        HostExitRecord(HostExitReason.SETTLED, HostExitIndexState.SMART, LIFETIME),
    )
}

/** A running IDE holds its configuration lock. */
private fun markRunning(container: AdmittedContainer) {
    val launch = SelectedIdeInstallation.resolve(container.runtime.home) as SelectedIdeLaunch.Resolved
    val plugins = SelectedIdeInstallation.pluginRoot(launch, container.home) as Refinement.Refined
    Files.writeString(plugins.value.value.parent.resolve(".lock"), "running")
}

private fun seedResult(container: AdmittedContainer): WorkspaceSeedResult =
    (readContainerRecord<WorkspaceSeedRecord>(container.state.resolve("workspace-seed.json")) as Refinement.Refined)
        .value
        .result
