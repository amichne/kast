package io.github.amichne.kast.coordinator

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceEnrollmentTest {
    @Test
    fun `a replaced parent directory rejects without reading foreign registrations`(@TempDir directory: Path) {
        val root = directory.toRealPath()
        val first = Files.createDirectory(root.resolve("a"))
        val second = Files.createDirectory(root.resolve("b"))
        val parent = root.resolve("config")
        val store = WorkspaceEnrollmentStore(parent.resolve("workspaces.json"))
        assertInstanceOf(Refinement.Refined::class.java, store.enroll(first))
        val foreign = Files.createDirectory(root.resolve("foreign"))
        val foreignDocument = """{"schemaVersion":2,"revision":2,"roots":["$second"]}"""
        Files.writeString(foreign.resolve("workspaces.json"), foreignDocument)
        Files.move(parent, root.resolve("held-config"))
        Files.createSymbolicLink(parent, foreign)
        assertInstanceOf(WorkspaceRegistryRead.Rejected::class.java, store.snapshot())
        assertInstanceOf(Refinement.Rejected::class.java, store.enroll(first))
        assertEquals(foreignDocument, Files.readString(foreign.resolve("workspaces.json")))
    }

    @Test
    fun `a foreign lock rejects the write and keeps the registry`(@TempDir directory: Path) {
        val root = directory.toRealPath()
        val first = Files.createDirectory(root.resolve("a"))
        val second = Files.createDirectory(root.resolve("b"))
        val store = WorkspaceEnrollmentStore(root.resolve("config/workspaces.json"))
        assertInstanceOf(Refinement.Refined::class.java, store.enroll(first))
        val lock = root.resolve("config/workspaces.json.lock")
        Files.delete(lock)
        Files.createSymbolicLink(lock, root.resolve("foreign"))
        assertEquals(Refinement.Rejected(EnrollmentFailure.WRITE_REJECTED), store.enroll(second))
        assertEquals(listOf(first), registered(store))
    }

    @Test
    fun `concurrent distinct roots remain registered`(@TempDir directory: Path) {
        val root = directory.toRealPath()
        val first = Files.createDirectory(root.resolve("a"))
        val second = Files.createDirectory(root.resolve("b"))
        val store = WorkspaceEnrollmentStore(root.resolve("state/workspace.json"))
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results =
                listOf(first, second)
                    .map { candidate ->
                        pool.submit<Refinement<WorkspaceRegistrationAcknowledgement, EnrollmentFailure>> {
                            store.enroll(candidate)
                        }
                    }
                    .map { it.get() }
            assertEquals(2, results.count { it is Refinement.Refined })
            assertEquals(setOf(first, second), registered(store).toSet())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `corrupt enrollment does not become unenrolled or get overwritten`(@TempDir directory: Path) {
        val file = directory.toRealPath().resolve("workspace.json")
        Files.writeString(file, "{")
        val store = WorkspaceEnrollmentStore(file)
        assertInstanceOf(WorkspaceRegistryRead.Rejected::class.java, store.snapshot())
        assertInstanceOf(Refinement.Rejected::class.java, store.enroll(directory))
        assertEquals("{", Files.readString(file))
    }

    @Test
    fun `registrations coalesce root aliases and keep nested roots distinct`(@TempDir directory: Path) {
        val root = directory.toRealPath()
        val parent = Files.createDirectory(root.resolve("parent"))
        val child = Files.createDirectory(parent.resolve("child"))
        val alias = Files.createSymbolicLink(root.resolve("alias"), child)
        val store = WorkspaceEnrollmentStore(root.resolve("state/workspaces.json"))
        for (candidate in listOf(parent, child, alias)) {
            val _ = store.enroll(candidate)
        }
        val snapshot = (store.snapshot() as WorkspaceRegistryRead.Read).snapshot
        assertEquals(setOf(parent, child), registered(store).toSet())
        assertEquals(2, snapshot.workspaces.size)
        assertEquals(2, snapshot.revision.value)
    }

    private fun registered(store: WorkspaceEnrollmentStore): List<Path> =
        (store.snapshot() as WorkspaceRegistryRead.Read).snapshot.workspaces.map { it.root.path }
}
