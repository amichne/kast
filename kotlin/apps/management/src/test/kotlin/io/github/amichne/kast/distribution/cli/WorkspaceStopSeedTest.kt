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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** An explicit stop saves the index, so the request that starts the Host again does not wait for the copy. */
class WorkspaceStopSeedTest {
    @TempDir lateinit var temporary: Path

    private val transfers = mutableListOf<String>()

    @Test
    fun `a stop saves the index and the next start transfers nothing`() {
        // The command that stops a Host has no endpoint probe. The recorded retirement is its proof.
        val stopping = store(WorkspaceSeedEndpoint.UNPROVEN)
        val donor = settledWorkspace(stopping)
        assertEquals(WorkspaceStopOutcome.Stopped(listOf(donor.workspace.toString())), stop(stopping))
        assertEquals(listOf(donor.state.resolve("system").toString()), transfers)
        assertTrue(WorkspaceSeedSnapshots(stopping).holds(donor))
        assertEquals(
            StoppedHostCapture.Offered(WorkspaceSeedSnapshotOutcome.Unchanged),
            store(WorkspaceSeedEndpoint.HOST_UNAVAILABLE).captureStoppedHostSnapshot(donor),
        )
        assertEquals(1, transfers.size)
    }

    @Test
    fun `a stop that leaves the lock of a lost Host saves nothing`() {
        val store = store(WorkspaceSeedEndpoint.HOST_UNAVAILABLE)
        val donor = settledWorkspace(store)
        Files.writeString(ideLock(donor), "left by a lost Host")
        assertEquals(WorkspaceStopOutcome.Stopped(listOf(donor.workspace.toString())), stop(store))
        assertFalse(WorkspaceSeedSnapshots(store).holds(donor))
        assertEquals(emptyList<String>(), transfers)
    }

    @Test
    fun `a stop before a removal saves nothing`() {
        val store = store(WorkspaceSeedEndpoint.UNPROVEN)
        val donor = settledWorkspace(store)
        assertEquals(
            WorkspaceStopOutcome.Stopped(listOf(donor.workspace.toString())),
            stop(store, StoppedHostIndex.LEAVE),
        )
        assertFalse(WorkspaceSeedSnapshots(store).holds(donor))
        assertEquals(emptyList<String>(), transfers)
    }

    private fun stop(store: ContainerStore, index: StoppedHostIndex = StoppedHostIndex.SAVE): WorkspaceStopOutcome =
        workspaceStopOutcome(
            stopManagedWorkspaces(store = store, scope = WorkspaceScope.All, directory = temporary, index = index) {
                Refinement.Refined(Unit)
            }
        )

    /** The index directories stand in for a filesystem clone, and each transfer is counted. */
    private fun store(endpoint: WorkspaceSeedEndpoint) =
        ContainerStore(
            root = temporary.toRealPath().resolve("store"),
            platform = (ContainerPlatform.current() as Refinement.Refined).value,
            seedHostProbe = { _, _, _ -> endpoint },
            seedClone = { source, destination, _ ->
                transfers += source.toString()
                for (storage in WORKSPACE_SEED_STORAGE) Files.createDirectories(destination.resolve(storage))
                WorkspaceSeedClone.Completed
            },
        )

    private fun settledWorkspace(store: ContainerStore): AdmittedContainer {
        val creation =
            creation(
                store = store,
                temporary = temporary,
                name = "donor",
                gradle = null,
                sharing = WorkspaceDependencySharing.SHARED,
            )
        val donor = (store.create(creation, containerRuntimeFixture(store)) as Refinement.Refined).value
        for (storage in WORKSPACE_SEED_STORAGE) Files.createDirectories(donor.state.resolve("system/$storage"))
        writeContainerRecord(
            HostExitRecord.path(donor.state),
            HostExitRecord(
                HostExitReason.SETTLED,
                HostExitIndexState.SMART,
                "123e4567-e89b-12d3-a456-426614174000",
            ),
        )
        return donor
    }

    private fun ideLock(container: AdmittedContainer): Path {
        val launch = SelectedIdeInstallation.resolve(container.runtime.home) as SelectedIdeLaunch.Resolved
        val plugins = SelectedIdeInstallation.pluginRoot(launch, container.home) as Refinement.Refined
        return plugins.value.value.parent.resolve(".lock")
    }
}
