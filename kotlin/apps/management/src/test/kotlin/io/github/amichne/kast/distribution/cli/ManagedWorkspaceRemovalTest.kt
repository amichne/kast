package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ManagedWorkspaceRemovalTest {
    @Test
    fun `deleted external Gradle home does not revoke workspace retirement or removal`(@TempDir temporary: Path) {
        val (store, container) = removalWorkspace(temporary)
        Files.delete(container.gradleHome)
        assertTrue(store.workspace(container.workspace) is Refinement.Refined)
        assertEquals(
            Refinement.Refined(listOf(WorkspaceHostStop.Stopped(container.workspace.toString()))),
            stopManagedWorkspaces(store, WorkspaceScope.All, container.workspace) { Refinement.Refined(Unit) },
        )
        val proofs = captureWorkspaceRemovals(store) {}
        removeWorkspaceProfiles(store, proofs)
        assertFalse(Files.exists(store.containers))
        assertTrue(Files.isDirectory(container.workspace))
    }

    @Test
    fun `uninstall recovers an inactive owned profile with a malformed record`(@TempDir temporary: Path) {
        val (store, container) = removalWorkspace(temporary)
        Files.writeString(container.directory.resolve("container.json"), "invalid")
        val proofs = captureWorkspaceRemovals(store) {}
        removeWorkspaceProfiles(store, proofs)
        assertFalse(Files.exists(store.containers))
        assertTrue(Files.isDirectory(container.workspace))
        assertTrue(Files.isDirectory(container.gradleHome))
    }

    @Test
    fun `rejected profile recovery refuses an active profile and a held query lease`(@TempDir temporary: Path) {
        val (store, container) = removalWorkspace(temporary)
        val lease = (ContainerQueryLease.acquire(container) as Refinement.Refined).value
        Files.writeString(container.directory.resolve("container.json"), "invalid")
        lease.use { assertThrows(ManagementRejected::class.java) { captureWorkspaceRemovals(store) {} } }
        val lock = Files.writeString(container.home.resolve(".lock"), "active")
        assertThrows(ManagementRejected::class.java) { captureWorkspaceRemovals(store) {} }
        assertEquals("active", Files.readString(lock))
        assertTrue(Files.exists(container.directory.resolve("container.json")))
    }

    @Test
    fun `Finder metadata does not poison global lifecycle operations`(@TempDir temporary: Path) {
        val (store, container) = removalWorkspace(temporary)
        Files.writeString(store.containers.resolve(".DS_Store"), "Finder metadata")
        assertEquals(
            Refinement.Refined(listOf(WorkspaceHostStop.Stopped(container.workspace.toString()))),
            stopManagedWorkspaces(store, WorkspaceScope.All, container.workspace) { Refinement.Refined(Unit) },
        )
        removeWorkspaceProfiles(store, captureWorkspaceRemovals(store) {})
        assertFalse(Files.exists(store.containers))
    }

    @Test
    fun `removal requires retirement and preserves repository and external Gradle home`(@TempDir temporary: Path) {
        val (store, container) = removalWorkspace(temporary)
        assertThrows(ManagementRejected::class.java) { captureWorkspaceRemovals(store) {} }
        assertTrue(Files.exists(container.directory))
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(container))
        val proofs = captureWorkspaceRemovals(store) {}
        val sentinel = Files.writeString(container.gradleHome.resolve("sentinel"), "external")
        Files.createSymbolicLink(container.home.resolve("external"), container.gradleHome)
        // Resume after an interrupted deletion without reconstructing a partially erased generation.
        Files.delete(container.configuration)
        removeWorkspaceProfiles(store, proofs)
        removeWorkspaceProfiles(store, proofs)
        assertFalse(Files.exists(store.containers))
        assertEquals("external", Files.readString(sentinel))
        assertTrue(Files.isDirectory(container.workspace))
        assertTrue(Files.isDirectory(container.runtime.root))
    }

    @Test
    fun `unproven mutation evidence and replaced directory keep workspace state`(@TempDir temporary: Path) {
        val (store, container) = removalWorkspace(temporary)
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(container))
        val evidence = Files.createDirectories(container.home.resolve(".kast/unknown")).resolve("recovery")
        Files.writeString(evidence, "unresolved")
        assertThrows(ManagementRejected::class.java) { captureWorkspaceRemovals(store) {} }
        assertEquals("unresolved", Files.readString(evidence))
        Files.delete(evidence)
        Files.delete(evidence.parent)
        Files.delete(evidence.parent.parent)
        val proofs = captureWorkspaceRemovals(store) {}
        Files.move(container.directory, temporary.resolve("retained"))
        Files.createDirectory(container.directory, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
        val foreign = Files.writeString(container.directory.resolve("foreign"), "protected")
        assertThrows(ManagementRejected::class.java) { removeWorkspaceProfiles(store, proofs) }
        assertEquals("protected", Files.readString(foreign))
    }

    @Test
    fun `interrupted reclamation retains its proof while the root reappears`(@TempDir temporary: Path) {
        val (store, container) = removalWorkspace(temporary)
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(container))
        val proof = captureWorkspaceRemovals(store) {}.single()
        val receipt = store.containers.resolve(".removing-${container.id.text}.json")
        writeContainerRecord(receipt, WorkspaceReclamation(container.workspace.toString(), proof))
        val detached = store.containers.resolve(".removing-${container.id.text}")
        Files.move(container.directory, detached)
        Files.delete(detached.resolve("config/environment"))
        reclaimVanishedWorkspaces(store)
        assertTrue(Files.exists(receipt))
        assertTrue(Files.exists(detached.resolve("container.json")))
        Files.delete(container.workspace)
        reclaimVanishedWorkspaces(store)
        assertFalse(Files.exists(receipt))
        assertFalse(Files.exists(detached))
        assertTrue(Files.isDirectory(container.runtime.root))
        assertTrue(Files.isDirectory(container.gradleHome))
        reclaimVanishedWorkspaces(store)
        assertFalse(Files.exists(container.directory))
    }

    @Test
    fun `uninstall removes only its shared Gradle cache without following external links`(@TempDir temporary: Path) {
        val root = temporary.toRealPath().resolve("kast")
        val shared = root.resolveSibling("kast-workspaces").resolve("shared/gradle")
        assertTrue(privateContainerDirectory(shared) is Refinement.Refined)
        val external = Files.createDirectory(temporary.resolve("external"))
        val sentinel = Files.writeString(external.resolve("sentinel"), "external")
        Files.writeString(shared.resolve("cache"), "owned")
        Files.createSymbolicLink(shared.resolve("external"), external)
        val snapshot = shared.resolveSibling("seeds").resolve("snapshot")
        assertTrue(privateContainerDirectory(snapshot) is Refinement.Refined)
        Files.writeString(snapshot.resolve("library-index"), "owned")
        val jdk = shared.resolveSibling("jdks").resolve("jbr")
        assertTrue(privateContainerDirectory(jdk) is Refinement.Refined)
        val launcher = Files.writeString(jdk.resolve("java"), "owned")
        Files.setPosixFilePermissions(launcher, java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"))
        cleanupRemovedWorkspaceStore(root)
        assertFalse(Files.exists(root.resolveSibling("kast-workspaces")))
        assertEquals("external", Files.readString(sentinel))
    }

    @Test
    fun `foreign shared siblings and recovery evidence block cache deletion`(@TempDir temporary: Path) {
        val root = temporary.toRealPath().resolve("kast")
        val shared = root.resolveSibling("kast-workspaces").resolve("shared/gradle")
        assertTrue(privateContainerDirectory(shared) is Refinement.Refined)
        val cache = Files.writeString(shared.resolve("cache"), "protected")
        val foreign = Files.writeString(shared.resolveSibling("foreign"), "foreign")
        assertThrows(ManagementRejected::class.java) { cleanupRemovedWorkspaceStore(root) }
        assertEquals("protected", Files.readString(cache))
        assertEquals("foreign", Files.readString(foreign))
        Files.delete(foreign)
        val evidence =
            Files.writeString(Files.createDirectory(shared.resolve(".kast")).resolve("recovery"), "unresolved")
        assertThrows(ManagementRejected::class.java) { cleanupRemovedWorkspaceStore(root) }
        assertEquals("protected", Files.readString(cache))
        assertEquals("unresolved", Files.readString(evidence))
    }
}

private fun removalWorkspace(temporary: Path): Pair<ContainerStore, AdmittedContainer> {
    val store =
        ContainerStore(
            temporary.toRealPath().resolve("store"),
            (ContainerPlatform.current() as Refinement.Refined).value,
        )
    val workspace = Files.createDirectory(temporary.resolve("project")).toRealPath()
    val gradle = Files.createDirectory(temporary.resolve("gradle")).toRealPath()
    val container =
        (store.create(
                ContainerCommand.Create("workspace", workspace.toString(), gradle.toString(), false),
                workspace,
                containerRuntimeFixture(store),
            ) as Refinement.Refined)
            .value
    return store to container
}
