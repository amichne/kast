package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class RetiredProfileReclamationTest : RetiredProfileLockFixture() {
    @Test
    fun `a runtime switch cannot grant reclamation of a recovered original profile`() {
        val retired = restoreRetiredMarker()
        assertEquals(success(), stop { refused })
        val current = retiredReplacement()
        assertProtected(current, retired)
        assertTrue(Files.notExists(journal))
        releaseAndReclaim()
    }

    @Test
    fun `resuming reclamation rechecks a prior generation below the generations directory`() {
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(host))
        removePrivateEndpoints()
        host = replace("intermediate")
        preparePrivateEndpoints()
        val retired = cleanStop()
        val current = retiredReplacement()
        val proof = captureWorkspaceRemovals(store) {}.single()
        writeContainerRecord(journal, WorkspaceReclamation(host.workspace.toString(), proof))
        Files.writeString(lock, retired.pid.toString())
        assertProtected(current, retired)
        assertTrue(Files.exists(journal))
        releaseAndReclaim()
    }

    private val journal: Path
        get() = store.containers.resolve(".removing-${host.id.text}.json")

    private val sharedData: Path
        get() = host.gradleHome.resolve("unrelated-cache")

    private fun replace(payload: String): AdmittedContainer {
        val runtime = containerRuntimeFixture(store, payload, launcher = Files.readAllBytes(Path.of("/bin/cat")))
        val current = (store.rebuildRetiredGeneration(host, runtime) as Refinement.Refined).value
        assertNotEquals(host.profile, current.profile)
        assertEquals(Refinement.Refined(Unit), resumeContainerState(current))
        return current
    }

    private fun retiredReplacement(): AdmittedContainer {
        val current = replace("replacement")
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(current))
        assertTrue(ideStopped(current))
        return current
    }

    private fun assertProtected(current: AdmittedContainer, retired: RetiredHostIdentity) {
        val config = Files.readString(current.configuration)
        val evidence = Files.writeString(host.state.resolve("retained-change"), "preserve")
        Files.writeString(sharedData, "shared")
        Files.delete(host.workspace.resolve("settings.gradle.kts"))
        Files.delete(host.workspace)
        reclaimVanishedWorkspaces(store)
        assertTrue(Files.exists(lock))
        assertEquals(retired.pid.toString(), Files.readString(lock))
        assertEquals("preserve", Files.readString(evidence))
        assertEquals(config, Files.readString(current.configuration))
        assertEquals(Refinement.Refined(Unit), admitContainerRetirement(current))
        assertEquals("shared", Files.readString(sharedData))
    }

    private fun releaseAndReclaim() {
        Files.delete(lock)
        reclaimVanishedWorkspaces(store)
        assertTrue(Files.notExists(host.directory))
        assertTrue(Files.notExists(journal))
        assertTrue(Files.isDirectory(host.runtime.root))
        assertEquals("shared", Files.readString(sharedData))
    }
}
