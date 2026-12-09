package io.github.amichne.kast.runtime.hosted.workspace

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KastNativeFileWatcherTest {
    @Test
    fun `each new set of roots is a new update, and a repeated set is not`() {
        val watcher = KastNativeFileWatcher()
        assertSame(NativeWatchRoots.NONE, watcher.watchedRoots())
        watcher.setWatchRoots(listOf("/w/src"), listOf("/w"), false)
        val first = watcher.watchedRoots()
        watcher.setWatchRoots(listOf("/w/src"), listOf("/w"), false)
        assertSame(first, watcher.watchedRoots())
        watcher.setWatchRoots(listOf("/w/src", "/w/lib"), listOf("/w"), false)
        val second = watcher.watchedRoots()
        assertTrue(second.generation > first.generation)
        assertTrue(second.holdsRecursively("/w/lib/a"))
    }

    @Test
    fun `shutting down drops every root`() {
        val watcher = KastNativeFileWatcher()
        watcher.setWatchRoots(listOf("/w/src"), listOf("/w"), false)
        watcher.setWatchRoots(listOf("/w/src"), listOf("/w"), true)
        assertSame(NativeWatchRoots.NONE, watcher.watchedRoots())
        assertFalse(watcher.watchedRoots().holds("/w"))
    }

    @Test
    fun `a flat root holds itself but not its descendants`() {
        val roots = NativeWatchRoots(listOf("/w/src/"), listOf("/w/"), generation = 1)
        assertTrue(roots.holds("/w"))
        assertFalse(roots.holds("/w/build.gradle.kts"))
        assertFalse(roots.holdsRecursively("/w"))
        assertTrue(roots.holdsRecursively("/w/src"))
        assertFalse(roots.holdsRecursively("/w/srcgen"))
        assertEquals(1L, roots.generation)
    }
}
