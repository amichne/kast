package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitIndexState
import io.github.amichne.kast.distribution.contract.HostExitReason
import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.ElapsedTimeAllowance
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceSeedSnapshotTest {
    @Test
    fun `a workspace created while its donor runs seeds from the donor's last stop`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val runtime = containerRuntimeFixture(store)
        val donor = create(store, temporary, "donor", runtime)
        recordExit(donor, LIFETIME)
        Files.writeString(donor.state.resolve("system/index/library-index"), "stopped")
        assertEquals(
            WorkspaceSeedResult.Seeded(donor.id.text, WorkspaceSeedTransfer.Cloned),
            seedResult(create(store, temporary, "first", runtime)),
        )
        markRunning(donor)
        Files.writeString(donor.state.resolve("system/index/library-index"), "running")
        val second = create(store, temporary, "second", runtime)
        assertEquals(
            WorkspaceSeedResult.SnapshotSeeded(donor.id.text, WorkspaceSeedTransfer.Cloned),
            seedResult(second),
        )
        assertEquals("stopped", Files.readString(second.state.resolve("system/index/library-index")))
        assertFalse(Files.exists(HostExitRecord.path(second.state)))
    }

    @Test
    fun `a stopped Host saves its storage before restarting only when its endpoint is gone`(@TempDir temporary: Path) {
        // Creation never proves a stopped donor here, so a seed can come only from the snapshot.
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val runtime = containerRuntimeFixture(store)
        val donor = create(store, temporary, "donor", runtime)
        recordExit(donor, LIFETIME)
        Files.writeString(donor.state.resolve("system/index/library-index"), "restarted")
        prepare(donor, runtime, WorkspaceSeedEndpoint.UNPROVEN)
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(create(store, temporary, "unproven", runtime)))
        prepare(donor, runtime, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val restarted = create(store, temporary, "restarted", runtime)
        assertEquals(
            WorkspaceSeedResult.SnapshotSeeded(donor.id.text, WorkspaceSeedTransfer.Cloned),
            seedResult(restarted),
        )
        assertEquals("restarted", Files.readString(restarted.state.resolve("system/index/library-index")))
    }

    @Test
    fun `a Host lifetime is saved once and an incomplete snapshot is never read`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val runtime = containerRuntimeFixture(store)
        val donor = create(store, temporary, "donor", runtime)
        recordExit(donor, LIFETIME)
        val snapshots = WorkspaceSeedSnapshots(store)
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(donor, ::copyIndex))
        assertEquals(WorkspaceSeedSnapshotOutcome.Unchanged, snapshots.capture(donor, ::copyIndex))
        recordExit(donor, "223e4567-e89b-12d3-a456-426614174000")
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(donor, ::copyIndex))
        val snapshot =
            store.root.resolve("shared/seeds").resolve(WorkspaceSeedSnapshots.snapshotKey(runtime, donor.gradleHome))
        Files.delete(snapshot.resolve("seed.json"))
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(create(store, temporary, "incomplete", runtime)))
    }

    @Test
    fun `a filesystem that refuses to clone leaves no snapshot and names its cause`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val donor = create(store, temporary, "donor", containerRuntimeFixture(store))
        recordExit(donor, LIFETIME)
        val refused = WorkspaceSeedClone.Unsupported(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED)
        assertEquals(
            WorkspaceSeedSnapshotOutcome.UnsupportedFilesystem(WorkspaceSeedCloneUnsupported.REFLINK_REFUSED),
            WorkspaceSeedSnapshots(store).capture(donor) { _, _ -> refused },
        )
        val left = Files.list(store.root.resolve("shared/seeds")).use { entries -> entries.toList() }
        assertEquals(emptyList<String>(), left.map { it.fileName.toString() }.filter { !it.endsWith(".lock") })
    }

    @Test
    fun `a private workspace and another IDE distribution share no snapshot`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.UNPROVEN)
        val runtime = containerRuntimeFixture(store)
        val creation =
            (store.admitCreation(
                    ContainerCommand.Create("private", null, null, false),
                    Files.createDirectory(temporary.resolve("private")).toRealPath(),
                    WorkspaceDependencySharing.PRIVATE,
                ) as Refinement.Refined)
                .value
        val private = (store.create(creation, runtime) as Refinement.Refined).value
        recordExit(private, LIFETIME)
        assertEquals(
            WorkspaceSeedSnapshotOutcome.NotShared,
            WorkspaceSeedSnapshots(store).capture(private, ::copyIndex),
        )
        val donor = create(store, temporary, "donor", runtime)
        recordExit(donor, LIFETIME)
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, WorkspaceSeedSnapshots(store).capture(donor, ::copyIndex))
        val other = containerRuntimeFixture(store, "other Host", distribution = "b".repeat(64))
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(create(store, temporary, "other", other)))
    }

    @Test
    fun `a copied settled index outlives its missing workspace until the snapshot holds it`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val runtime = containerRuntimeFixture(store)
        // A development image or CI cache carries this container to a machine without its workspace path.
        val copied = create(store, temporary, "copied", runtime)
        recordExit(copied, LIFETIME)
        Files.writeString(copied.state.resolve("system/index/library-index"), "copied")
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(copied))
        Files.delete(copied.workspace)
        reclaimVanishedWorkspaces(store, runtime)
        assertTrue(Files.isDirectory(copied.directory))
        val recipient = create(store, temporary, "recipient", runtime)
        assertEquals(WorkspaceSeedResult.Seeded(copied.id.text, WorkspaceSeedTransfer.Cloned), seedResult(recipient))
        assertEquals("copied", Files.readString(recipient.state.resolve("system/index/library-index")))
        // The snapshot now holds the copied index, so the container itself is no longer needed.
        reclaimVanishedWorkspaces(store, runtime)
        assertFalse(Files.exists(copied.directory))
        assertTrue(Files.isDirectory(recipient.directory))
    }

    @Test
    fun `a vanished workspace whose index can seed nothing is reclaimed`(@TempDir temporary: Path) {
        val store = snapshotStore(temporary, WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val runtime = containerRuntimeFixture(store)
        val creation =
            (store.admitCreation(
                    ContainerCommand.Create("private", null, null, false),
                    Files.createDirectory(temporary.resolve("private")).toRealPath(),
                    WorkspaceDependencySharing.PRIVATE,
                ) as Refinement.Refined)
                .value
        val private = (store.create(creation, runtime) as Refinement.Refined).value
        val unsettled = create(store, temporary, "unsettled", runtime)
        val other =
            create(
                store,
                temporary,
                "other",
                containerRuntimeFixture(store, "other Host", distribution = "b".repeat(64)),
            )
        for (container in listOf(private, unsettled, other)) {
            if (container != unsettled) recordExit(container, LIFETIME)
            assertEquals(Refinement.Refined(Unit), store.recordRetirement(container))
            Files.delete(container.workspace)
        }
        reclaimVanishedWorkspaces(store, runtime)
        for (container in listOf(private, unsettled, other)) assertFalse(Files.exists(container.directory))
    }
}

private const val LIFETIME = "123e4567-e89b-12d3-a456-426614174000"

private fun snapshotStore(temporary: Path, endpoint: WorkspaceSeedEndpoint): ContainerStore =
    ContainerStore(
        temporary.toRealPath().resolve("store"),
        (ContainerPlatform.current() as Refinement.Refined).value,
        { _, _, _ -> endpoint },
        ::copyStorage,
    )

/** A snapshot holds index storage only. */
private fun copyIndex(source: Path, destination: Path): WorkspaceSeedClone =
    copyStorage(source, destination, WorkspaceSeedScope.INDEX)

/** Stands in for a filesystem clone with a real copy, so the recipient's bytes prove where its storage came from. */
private fun copyStorage(source: Path, destination: Path, scope: WorkspaceSeedScope): WorkspaceSeedClone {
    val storage =
        when (scope) {
            WorkspaceSeedScope.INDEX -> WORKSPACE_SEED_STORAGE
            WorkspaceSeedScope.WORKSPACE ->
                WORKSPACE_SEED_STORAGE + WORKSPACE_PROJECT_STORAGE.filter { Files.isDirectory(source.resolve(it)) }
        }
    val paths = storage.flatMap { directory -> Files.walk(source.resolve(directory)).use { it.toList() } }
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
    val workspace = Files.createDirectory(temporary.resolve(name)).toRealPath()
    val creation =
        (store.admitCreation(
                ContainerCommand.Create(name, null, null, false),
                workspace,
                WorkspaceDependencySharing.SHARED,
            ) as Refinement.Refined)
            .value
    return (store.create(creation, runtime) as Refinement.Refined).value
}

private fun recordExit(container: AdmittedContainer, lifetime: String) {
    for (storage in WORKSPACE_SEED_STORAGE) Files.createDirectories(container.state.resolve("system/$storage"))
    Files.deleteIfExists(HostExitRecord.path(container.state))
    writeContainerRecord(
        HostExitRecord.path(container.state),
        HostExitRecord(HostExitReason.SETTLED, HostExitIndexState.SMART, lifetime),
    )
}

/** A running IDE holds its configuration lock. */
private fun markRunning(container: AdmittedContainer) {
    val launch = SelectedIdeInstallation.resolve(container.runtime.home) as SelectedIdeLaunch.Resolved
    val plugins = SelectedIdeInstallation.pluginRoot(launch, container.home) as Refinement.Refined
    Files.writeString(plugins.value.value.parent.resolve(".lock"), "running")
}

private fun prepare(container: AdmittedContainer, runtime: AdmittedContainerRuntime, endpoint: WorkspaceSeedEndpoint) {
    (ContainerQueryLease.acquire(container) as Refinement.Refined).value.use { lease ->
        val prepared =
            // The copy stands in for clonefile, so the capture also runs where APFS is absent.
            prepareContainerGeneration(
                lease,
                runtime,
                ElapsedTimeAllowance.Unlimited,
                Uncontended,
                { _, _, _ -> endpoint },
                ::copyStorage,
            )
        assertEquals(container.home, (prepared as Refinement.Refined).value.home)
    }
}

private object Uncontended : ContainerPreparationWait {
    override fun elapsed(): Duration = Duration.ZERO

    override fun pause(duration: Duration): Unit = error("unexpected lock contention")

    override fun admitActive(): Refinement<Unit, ContainerFailure> = Refinement.Refined(Unit)
}

private fun seedResult(container: AdmittedContainer): WorkspaceSeedResult =
    (readContainerRecord<WorkspaceSeedRecord>(container.state.resolve("workspace-seed.json")) as Refinement.Refined)
        .value
        .result
