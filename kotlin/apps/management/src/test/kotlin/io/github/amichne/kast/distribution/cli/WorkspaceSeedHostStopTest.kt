package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitIndexState
import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.contract.gradle.GradleModelRelocationRecord
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostIndexProgress
import io.github.amichne.kast.protocol.contract.HostModelActivity
import io.github.amichne.kast.protocol.contract.HostPreparationProgress
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceSeedHostStopTest {
    @Test
    fun `the first matching query retires one idle Host under lease and saves its settled work`(@TempDir root: Path) {
        val fixture = RunningWorkspace(root)
        val donor = fixture.donor
        val first = fixture.create("first")
        val seeded = seedResult(first) as WorkspaceSeedResult.Seeded
        assertEquals(donor.id.text, seeded.donor)
        assertEquals(WorkspaceSeedAffinity.SAME_BUILD_INPUTS, seeded.affinity)
        assertEquals("flushed", Files.readString(first.state.resolve("system/index/saved")))
        assertTrue(Files.isRegularFile(GradleModelRelocationRecord.path(first.state.resolve("system"))))
        assertTrue(admitContainerRetirement(donor) is Refinement.Refined)
        assertTrue(WorkspaceSeedSnapshots(fixture.store).holds(donor))

        // The Host has restarted. Its snapshot must prevent another interruption.
        fixture.restart()
        val second = fixture.create("second")
        assertTrue(seedResult(second) is WorkspaceSeedResult.SnapshotSeeded)
        assertTrue(Files.isRegularFile(GradleModelRelocationRecord.path(second.state.resolve("system"))))
        assertEquals(1, fixture.attempts)
    }

    @Test
    fun `an active workspace query prevents even asking the Host to stop`(@TempDir root: Path) {
        val fixture = RunningWorkspace(root)
        val lease = ContainerQueryLease.acquire(fixture.donor) as Refinement.Refined
        lease.value.use {
            val recipient = fixture.create("recipient")
            assertEquals(WorkspaceSeedResult.DonorsBusy, seedResult(recipient))
            assertEquals(0, fixture.attempts)
            assertFalse(Files.exists(recipient.state.resolve("system/index/saved")))
        }
    }

    @Test
    fun `another build or an unrelated repository cannot interrupt a Host`(@TempDir root: Path) {
        val fixture = RunningWorkspace(root)
        val _ = fixture.create("changed", settings = "rootProject.name = \"other\"")
        Files.createDirectory(fixture.donor.workspace.resolve(".git"))
        val _ = fixture.create("unrelated")
        assertEquals(0, fixture.attempts)
    }

    @Test
    fun `unproven repository identity cannot authorize interrupting another build`(@TempDir root: Path) {
        val fixture = RunningWorkspace(root)
        Files.writeString(fixture.donor.workspace.resolve(".git"), "gitdir: absent")
        Files.delete(root.resolve(".git"))
        Files.writeString(root.resolve(".git"), "gitdir: unknown")
        val _ = fixture.create("unrelated")
        assertEquals(0, fixture.attempts)
        assertFalse(ideStopped(fixture.donor))
    }

    @Test
    fun `an external Gradle home cannot authorize stopping a private donor or saving its snapshot`(
        @TempDir root: Path
    ) {
        val fixture = RunningWorkspace(root, WorkspaceDependencySharing.PRIVATE)
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(fixture.create("first")))
        assertEquals(0, fixture.attempts)
        fixture.closeHost()
        // Existing stopped-donor behavior for an explicitly shared external Gradle home is unchanged.
        assertTrue(seedResult(fixture.create("second")) is WorkspaceSeedResult.Seeded)
        assertFalse(WorkspaceSeedSnapshots(fixture.store).holds(fixture.donor))
    }

    @Test
    fun `preparation or indexing progress rules out an idle stop`(@TempDir root: Path) {
        val fixture = RunningWorkspace(root)
        fixture.progress(index = HostIndexProgress.Indexing(17))
        val _ = fixture.create("indexing")
        fixture.progress(model = HostModelActivity.RESOLVING)
        val _ = fixture.create("resolving")
        fixture.progress(preparation = HostPreparationProgress.None)
        val _ = fixture.create("unprepared")
        assertEquals(0, fixture.attempts)
    }

    @Test
    fun `an idle stop refusal leaves the donor running and the recipient cold`(@TempDir root: Path) {
        val fixture = RunningWorkspace(root)
        fixture.stop = { WorkspaceSeedStop.DECLINED }
        val recipient = fixture.create("recipient")
        assertEquals(1, fixture.attempts)
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(recipient))
        assertFalse(ideStopped(fixture.donor))
        assertTrue(admitContainerRetirement(fixture.donor) is Refinement.Rejected)
    }

    @Test
    fun `a stale exit record cannot establish that the requested Host flushed the index`(@TempDir root: Path) {
        val fixture = RunningWorkspace(root)
        fixture.stop = {
            fixture.closeHost(exitRecord().copy(hostLifetime = "123e4567-e89b-12d3-a456-426614174001"))
            WorkspaceSeedStop.EXITED
        }
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(fixture.create("recipient")))
        assertFalse(WorkspaceSeedSnapshots(fixture.store).holds(fixture.donor))
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(fixture.create("another")))
    }

    @Test
    fun `a stopped Host reporting unfinished indexing cannot contribute`(@TempDir root: Path) {
        val fixture = RunningWorkspace(root)
        fixture.stop = {
            fixture.closeHost(exitRecord().copy(index = HostExitIndexState.DUMB))
            WorkspaceSeedStop.EXITED
        }
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(fixture.create("recipient")))
        assertFalse(WorkspaceSeedSnapshots(fixture.store).holds(fixture.donor))
    }

    @Test
    fun `an announced exit with a live profile lock never authorizes a copy`(@TempDir root: Path) {
        val fixture = RunningWorkspace(root)
        fixture.stop = {
            replaceExit(fixture.donor, exitRecord())
            WorkspaceSeedStop.EXITED
        }
        assertEquals(WorkspaceSeedResult.NoEligibleDonor, seedResult(fixture.create("recipient")))
        assertFalse(WorkspaceSeedSnapshots(fixture.store).holds(fixture.donor))
    }

    private class RunningWorkspace(
        private val root: Path,
        sharing: WorkspaceDependencySharing = WorkspaceDependencySharing.SHARED,
    ) : WorkspaceSeedHostProbe {
        val store = ContainerStore(root.toRealPath().resolve("store"), platform(), this)
        private val runtime = containerRuntimeFixture(store)
        private val gradle = Files.createDirectory(root.resolve("gradle")).toRealPath()

        init {
            Files.createDirectory(root.resolve(".git"))
        }

        val donor = create("donor", sharing)
        private val lock = lockFile()
        var attempts = 0
        var stop: () -> WorkspaceSeedStop = {
            closeHost()
            WorkspaceSeedStop.EXITED
        }

        init {
            Files.createDirectories(donor.state.resolve("system/index"))
            Files.createDirectories(donor.state.resolve("system/caches"))
            Files.writeString(donor.state.resolve("system/index/saved"), "live")
            val _ = projectFixture(donor)
            restart()
            progress()
        }

        fun create(
            name: String,
            policy: WorkspaceDependencySharing = WorkspaceDependencySharing.SHARED,
            settings: String = "rootProject.name = \"demo\"",
        ): AdmittedContainer {
            val admitted = creation(store, root, name, gradle, policy)
            Files.writeString(admitted.workspace.resolve("settings.gradle.kts"), settings)
            return (store.create(admitted, runtime) as Refinement.Refined).value
        }

        private fun lockFile(): Path {
            val launch = SelectedIdeInstallation.resolve(donor.runtime.home) as SelectedIdeLaunch.Resolved
            val plugins = SelectedIdeInstallation.pluginRoot(launch, donor.home) as Refinement.Refined
            return plugins.value.value.parent.resolve(".lock")
        }

        fun progress(
            preparation: HostPreparationProgress = HostPreparationProgress.Ready,
            model: HostModelActivity = HostModelActivity.IDLE,
            index: HostIndexProgress = HostIndexProgress.Smart,
        ) {
            val path = donor.state.resolve(HostProgressRecord.FILE_NAME)
            Files.deleteIfExists(path)
            writeContainerRecord(path, HostProgressRecord(exitRecord().hostLifetime, 42, preparation, model, index, 1))
        }

        fun restart() {
            Files.writeString(lock, "42")
            Files.deleteIfExists(HostExitRecord.path(donor.state))
            Files.deleteIfExists(donor.directory.resolve("generation-retirement.json"))
        }

        fun closeHost(exit: HostExitRecord = exitRecord()) {
            Files.writeString(donor.state.resolve("system/index/saved"), "flushed")
            replaceExit(donor, exit)
            Files.delete(lock)
        }

        override fun inspect(runtime: Path, state: Path, home: Path): WorkspaceSeedEndpoint =
            if (Files.exists(lock)) WorkspaceSeedEndpoint.UNPROVEN else WorkspaceSeedEndpoint.HOST_UNAVAILABLE

        override fun stopIfIdle(target: WorkspaceSeedTarget): WorkspaceSeedStop {
            assertEquals(donor.workspace, target.workspace)
            assertEquals(donor.home, target.home)
            assertEquals(donor.state, target.state)
            assertEquals(42L, target.pid)
            assertEquals(exitRecord().hostLifetime, target.hostLifetime)
            assertEquals(Refinement.Rejected(ContainerFailure.BUSY), ContainerQueryLease.acquire(donor))
            attempts++
            return stop()
        }
    }
}
