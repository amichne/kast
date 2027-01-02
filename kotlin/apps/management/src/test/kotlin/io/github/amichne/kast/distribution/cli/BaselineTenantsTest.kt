package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BaselineUser
import io.github.amichne.kast.distribution.contract.baseline.BaselineUserKind
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Who a replacement of the baseline may stop, whom it must name, and what it removes for its own checkout. */
class BaselineTenantsTest {
    @TempDir lateinit var temporary: Path

    private val stopped = mutableListOf<Path>()

    @Test
    fun `an idle Host of the checkout is stopped and no copy of its index is saved`() {
        val store = store()
        val own = workspace(store, "own")
        assertEquals(none, tenants(store, own).remaining(VacancyMode.CHECK, VacancyScope.GRADLE_HOME))
        assertEquals(emptyList<Path>(), stopped)
        assertEquals(none, tenants(store, own).remaining(VacancyMode.STOP, VacancyScope.GRADLE_HOME))
        assertEquals(listOf(own.workspace), stopped)
        assertEquals(none, tenants(store, own).remaining(VacancyMode.STOP, VacancyScope.GRADLE_HOME))
        assertEquals(listOf(own.workspace), stopped, "a retired Host is not stopped again")
        assertFalse(WorkspaceSeedSnapshots(store).holds(own))
    }

    @Test
    fun `a request, a refused stop and an unsettled edit name the own checkout`() {
        val store = store()
        val own = workspace(store, "own")
        val lease = refined(ContainerQueryLease.acquire(own))
        for (mode in VacancyMode.entries) assertEquals(
            named(host(own, "BUSY")),
            tenants(store, own).remaining(mode, VacancyScope.WORKSPACE),
        )
        lease.close()
        val refusing =
            BaselineTenants(store, own.workspace, own.gradleHome) {
                Refinement.Rejected(ContainerFailure.SHUTDOWN_FAILED)
            }
        assertEquals(
            named(host(own, "SHUTDOWN_FAILED")),
            refusing.remaining(VacancyMode.STOP, VacancyScope.WORKSPACE),
        )
        val record = privateDirectory(own.home.resolve(".kast")).resolve("unproven")
        Files.writeString(record, "evidence")
        val users = tenants(store, own).remaining(VacancyMode.STOP, VacancyScope.WORKSPACE)
        assertEquals(own.workspace.toString(), refined(users).single().project)
        assertEquals("evidence", Files.readString(record))
    }

    @Test
    fun `a Host of another project is named only when Gradle files move, and it is never stopped`() {
        val store = store()
        val own = workspace(store, "own")
        val other = workspace(store, "other")
        val lock = Files.writeString(ideLock(other), ProcessHandle.current().pid().toString())
        val tenants = tenants(store, own)
        for (mode in VacancyMode.entries) {
            assertEquals(none, tenants.remaining(mode, VacancyScope.WORKSPACE))
            assertEquals(
                named(host(other, "PROFILE_LOCK_UNPROVEN")),
                tenants.remaining(mode, VacancyScope.GRADLE_HOME),
            )
        }
        assertFalse(other.workspace in stopped)
        Files.delete(lock)
        assertEquals(none, tenants.remaining(VacancyMode.STOP, VacancyScope.GRADLE_HOME))
        val damaged = other.directory.resolve("container.json")
        Files.writeString(damaged, "damaged")
        val users = refined(tenants.remaining(VacancyMode.CHECK, VacancyScope.GRADLE_HOME))
        assertEquals(other.directory.toString(), users.single().project)
    }

    @Test
    fun `only an idle daemon of the checkout is stopped`() {
        val store = store()
        val own = workspace(store, "own")
        val tenants = tenants(store, own)
        val other = Files.createDirectory(own.workspace.resolve("nested-project"))
        for (project in listOf(own.workspace, other)) Files.createFile(project.resolve("settings.gradle.kts"))
        GradleDaemonFixture(own.gradleHome).use { daemon ->
            fun users(mode: VacancyMode) = tenants.remaining(mode, VacancyScope.GRADLE_HOME)
            fun user(project: String, state: String) =
                named(BaselineUser(BaselineUserKind.GRADLE_DAEMON, project, "process ${daemon.pid}, $state"))
            assertEquals(user("", "state not in its log"), users(VacancyMode.STOP))
            daemon.builds(other)
            assertEquals(user(other.toString(), "busy"), users(VacancyMode.STOP))
            daemon.finishes()
            assertEquals(user(other.toString(), "idle"), users(VacancyMode.STOP))
            daemon.builds(own.workspace)
            assertEquals(user(own.workspace.toString(), "busy"), users(VacancyMode.STOP))
            daemon.finishes()
            assertEquals(none, users(VacancyMode.CHECK))
            assertTrue(daemon.alive)
            assertEquals(none, users(VacancyMode.STOP))
            assertFalse(daemon.alive)
        }
    }

    @Test
    fun `an interrupted change waits for a busy daemon of each project and ends an idle one`() {
        val store = store()
        val own = workspace(store, "own")
        val other = workspace(store, "other")
        Files.createFile(other.workspace.resolve("settings.gradle.kts"))
        GradleDaemonFixture(own.gradleHome).use { daemon ->
            daemon.builds(other.workspace)
            val busy =
                BaselineUser(
                    kind = BaselineUserKind.GRADLE_DAEMON,
                    project = other.workspace.toString(),
                    detail = "process ${daemon.pid}, busy",
                )
            assertEquals(named(busy), tenants(store, own).occupants())
            assertTrue(daemon.alive)
            daemon.finishes()
            assertEquals(none, tenants(store, own).occupants())
            assertFalse(daemon.alive)
        }
        val lock = Files.writeString(ideLock(other), ProcessHandle.current().pid().toString())
        assertEquals(named(host(other, "PROFILE_LOCK_UNPROVEN")), tenants(store, own).occupants())
        Files.delete(lock)
        val lease = refined(ContainerQueryLease.acquire(own))
        assertEquals(named(host(own, "BUSY")), tenants(store, own).occupants())
        val elsewhere =
            BaselineTenants(store, own.workspace, temporary.resolve("another-gradle-home")) { fail("no Host stops") }
        assertEquals(none, elsewhere.occupants(), "its Host uses another Gradle home")
        lease.close()
    }

    @Test
    fun `a daemon that takes the build of another project while the first one stops is kept and named`() {
        val store = store()
        val own = workspace(store, "own")
        val other = Files.createDirectory(own.workspace.resolve("nested-project"))
        for (project in listOf(own.workspace, other)) Files.createFile(project.resolve("settings.gradle.kts"))
        val daemons = List(2) { GradleDaemonFixture(own.gradleHome) }
        try {
            val (first, second) = daemons.sortedBy { it.pid }
            second.builds(other)
            first.writesAtItsEnd(second)
            for (daemon in daemons) {
                daemon.builds(own.workspace)
                daemon.finishes()
            }
            val expected = BaselineUser(BaselineUserKind.GRADLE_DAEMON, "$other", "process ${second.pid}, busy")
            assertEquals(named(expected), tenants(store, own).remaining(VacancyMode.STOP, VacancyScope.GRADLE_HOME))
            assertFalse(first.alive)
            assertTrue(second.alive)
        } finally {
            daemons.forEach { it.close() }
        }
    }

    @Test
    fun `a saved index of a project outside Git leaves the shared slot before an import and an undo`() {
        val store = store()
        val own = workspace(store, "own")
        val other = workspace(store, "other")
        val snapshots = WorkspaceSeedSnapshots(store)
        val key = WorkspaceSeedSnapshots.snapshotKey(own.runtime, own.gradleHome)
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(other, ::copied))
        repeat(2) {
            assertEquals(Refinement.Refined(Unit), snapshots.setAside(key))
            assertEquals(Refinement.Refined(Unit), snapshots.discardShared(key))
            assertTrue(snapshots.holds(other))
        }
        assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(own, ::copied))
        assertEquals(Refinement.Refined(Unit), snapshots.setAside(key))
        assertEquals(Refinement.Refined(Unit), snapshots.discardShared(key))
        assertTrue(snapshots.holds(own))
        assertEquals(Refinement.Refined(Unit), tenants(store, own).retireOwnWorkspace(key))
        assertFalse(snapshots.holds(own))
        assertTrue(snapshots.holds(other))
    }

    @Test
    fun `an undo removes an imported index that names a workspace of this machine as its donor`() {
        val store = store()
        val own = workspace(store, "own")
        val snapshots = WorkspaceSeedSnapshots(store)
        val key = WorkspaceSeedSnapshots.snapshotKey(own.runtime, own.gradleHome)
        val source = WorkspaceSeedSnapshotRecord(own.id.text, "2".repeat(36))
        val installed =
            snapshots.install(key, source) { system ->
                for (storage in WORKSPACE_SEED_STORAGE) Files.createDirectories(system.resolve(storage))
                Refinement.Refined(Unit)
            }
        assertEquals(WorkspaceSeedSnapshotInstall.Installed, installed)
        assertTrue(snapshots.holds(key, source))
        assertEquals(Refinement.Refined(Unit), snapshots.setAside(key))
        assertEquals(Refinement.Refined(Unit), snapshots.discardShared(key))
        assertFalse(snapshots.occupied(key))
    }

    @Test
    fun `a log that is older than its process names an ended daemon`() {
        val home = temporary.toRealPath()
        GradleDaemonFixture(home).use { daemon ->
            daemon.builds(home)
            assertEquals(listOf(daemon.pid), GradleDaemon.of(home).map { it.pid }.toList())
            val _ = Files.setLastModifiedTime(daemon.log, FileTime.from(Instant.now() - Duration.ofDays(1)))
            assertEquals(emptyList<Long>(), GradleDaemon.of(home).map { it.pid }.toList())
        }
    }

    @Test
    fun `the retirement removes the workspace of the checkout and keeps every other one`() {
        val store = store()
        val own = workspace(store, "own")
        val other = workspace(store, "other")
        val snapshots = WorkspaceSeedSnapshots(store)
        val key = WorkspaceSeedSnapshots.snapshotKey(own.runtime, own.gradleHome)
        for (donor in listOf(own, other)) {
            Files.createDirectory(donor.workspace.resolve(".git"))
            assertEquals(WorkspaceSeedSnapshotOutcome.Captured, snapshots.capture(donor, ::copied))
            assertTrue(snapshots.holds(donor))
        }
        val tenants = tenants(store, own)
        val lease = refined(ContainerQueryLease.acquire(own))
        assertEquals(Refinement.Rejected(ContainerFailure.BUSY), tenants.retireOwnWorkspace(key))
        assertTrue(Files.exists(own.directory))
        lease.close()
        repeat(2) {
            assertEquals(Refinement.Refined(Unit), tenants.retireOwnWorkspace(key))
            assertFalse(Files.exists(own.directory))
            assertTrue(Files.isDirectory(own.workspace))
            assertFalse(snapshots.holds(own))
            assertTrue(Files.exists(other.directory))
            assertTrue(snapshots.holds(other))
        }
    }

    @Test
    fun `an interrupted retirement is completed by the same request and by a later command`() {
        for (resume in
            listOf<(ContainerStore, AdmittedContainer) -> Unit>(
                { store, own ->
                    assertEquals(Refinement.Refined(Unit), reclaimReplacedWorkspace(store, own.workspace))
                },
                { store, _ -> reclaimVanishedWorkspaces(store) },
            )) {
            val store = store()
            val own = workspace(store, "interrupted-${stopped.size}")
            assertEquals(none, tenants(store, own).remaining(VacancyMode.STOP, VacancyScope.WORKSPACE))
            val proof = captureRemoval(store, own)
            val receipt = store.containers.resolve(".removing-${own.id.text}.json")
            writeContainerRecord(
                receipt,
                WorkspaceReclamation(own.workspace.toString(), proof, ReclamationCause.REPLACED),
            )
            assertEquals(none, tenants(store, own).occupants(), "a removal in part does not hold the change")
            resume(store, own)
            assertFalse(Files.exists(own.directory))
            assertFalse(Files.exists(receipt))
            assertTrue(Files.isDirectory(own.workspace))
        }
    }

    private val none = Refinement.Refined(emptyList<BaselineUser>())

    private fun named(vararg users: BaselineUser) = Refinement.Refined(users.toList())

    private fun <T> refined(outcome: Refinement<T, ContainerFailure>): T =
        when (outcome) {
            is Refinement.Refined -> outcome.value
            is Refinement.Rejected -> fail(outcome.failure.name)
        }

    private fun host(container: AdmittedContainer, detail: String) =
        BaselineUser(BaselineUserKind.HOST, container.workspace.toString(), detail)

    private fun tenants(store: ContainerStore, own: AdmittedContainer) =
        BaselineTenants(store, own.workspace, own.gradleHome) { container ->
            stopped.add(container.workspace)
            Refinement.Refined(Unit)
        }

    private fun store() = ContainerStore(temporary.toRealPath().resolve("store"), platform())

    private fun workspace(store: ContainerStore, name: String): AdmittedContainer {
        val creation =
            creation(
                store = store,
                temporary = temporary,
                name = name,
                gradle = null,
                sharing = WorkspaceDependencySharing.SHARED,
            )
        val container = refined(store.create(creation, containerRuntimeFixture(store)))
        replaceExit(container, exitRecord())
        return container
    }

    private fun copied(source: Path, destination: Path): WorkspaceSeedClone {
        assertTrue(Files.isDirectory(source))
        for (storage in WORKSPACE_SEED_STORAGE) Files.createDirectories(destination.resolve(storage))
        return WorkspaceSeedClone.Completed
    }

    private fun privateDirectory(path: Path): Path =
        Files.createDirectory(path, PosixFilePermissions.asFileAttribute(containerDirectoryMode))

    private fun ideLock(container: AdmittedContainer): Path =
        refined(selectedContainerPlugins(container)).parent.resolve(".lock")
}
