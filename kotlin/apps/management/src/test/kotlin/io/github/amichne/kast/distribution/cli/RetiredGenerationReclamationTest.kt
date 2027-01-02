package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class RetiredGenerationReclamationTest : RetiredProfileLockFixture() {
    @Test
    fun `a workspace keeps one index storage after each of many runtime changes`() {
        val gradle = Files.writeString(Files.createDirectories(host.home.resolve(".gradle")).resolve("kept"), "private")
        for (change in 1..5) {
            index(host)
            changeRuntime("runtime $change")
            index(host)
            assertEquals(listOf(host.profile), generations(), "change $change")
            assertEquals(listOf(indexOf(host)), indexes(), "change $change")
        }
        assertEquals("private", Files.readString(gradle))
    }

    @Test
    fun `an unsettled generation keeps its evidence and loses it when a later change finds it settled`() {
        changeRuntime("recovering")
        val recovering = host
        index(recovering)
        // Only the Host that owns an unknown state family can settle it.
        val evidence = Files.createDirectories(recovering.home.resolve(".kast/unknown"))
        changeRuntime("second")
        assertTrue(Files.isDirectory(evidence))
        assertTrue(Files.notExists(indexOf(recovering)))
        assertEquals(setOf(recovering.profile, host.profile), generations().toSet())

        Files.delete(evidence)
        changeRuntime("third")
        assertEquals(listOf(host.profile), generations())
    }

    @Test
    fun `a generation with an unproven IDE lock is not changed`() {
        changeRuntime("locked")
        val locked = host
        index(locked)
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(locked))
        val plugins = (selectedContainerPlugins(locked) as Refinement.Refined).value
        Files.writeString(plugins.parent.resolve(".lock"), "1")
        host = (store.rebuildRetiredGeneration(locked, runtime("second")) as Refinement.Refined).value
        assertTrue(Files.exists(indexOf(locked)))
    }

    @Test
    fun `a change removes what an interrupted change left`() {
        changeRuntime("first")
        val staged = Files.createDirectories(host.directory.resolve("generations/.creating-lost/state/system"))
        val detached = Files.createDirectories(host.directory.resolve(".retired-lost/state/home"))
        changeRuntime("second")
        assertTrue(Files.notExists(staged.parent.parent))
        assertTrue(Files.notExists(detached.parent.parent))
    }

    private fun changeRuntime(payload: String) {
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(host))
        host = (store.rebuildRetiredGeneration(host, runtime(payload)) as Refinement.Refined).value
    }

    private fun runtime(payload: String) = containerRuntimeFixture(store, payload, launcher = fixtureLauncher())

    private fun indexOf(container: AdmittedContainer): Path = container.state.resolve("system/index/data")

    private fun index(container: AdmittedContainer) {
        Files.createDirectories(indexOf(container).parent)
        Files.writeString(indexOf(container), "index")
    }

    private fun generations(): List<Path> = Files.list(host.directory.resolve("generations")).use { it.toList() }

    private fun indexes(): List<Path> =
        Files.walk(host.directory).use { paths -> paths.filter { it.endsWith("system/index/data") }.toList() }
}
