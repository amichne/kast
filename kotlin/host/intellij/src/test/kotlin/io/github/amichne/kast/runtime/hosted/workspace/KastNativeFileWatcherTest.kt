package io.github.amichne.kast.runtime.hosted.workspace

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KastNativeFileWatcherTest {
    @Test
    fun `every root update and every acknowledgement starts a new generation`() {
        val watcher = KastNativeFileWatcher()
        assertSame(NativeWatchRoots.NONE, watcher.watchedRoots())
        watcher.setWatchRoots(listOf("/w/src"), listOf("/w"), false)
        assertEquals(1L, watcher.watchedRoots().generation)
        watcher.rootsAcknowledged()
        assertEquals(2L, watcher.watchedRoots().generation)
        assertTrue(watcher.watchedRoots().holdsRecursively("/w/src/a"))
        // A restarted process acknowledges the same roots again: the time it was down is not covered.
        watcher.rootsAcknowledged()
        assertEquals(3L, watcher.watchedRoots().generation)
        watcher.setWatchRoots(listOf("/w/src"), listOf("/w"), false)
        assertEquals(4L, watcher.watchedRoots().generation)
    }

    @Test
    fun `shutting down drops every root without reusing a generation`() {
        val watcher = KastNativeFileWatcher()
        watcher.setWatchRoots(listOf("/w/src"), listOf("/w"), false)
        watcher.setWatchRoots(listOf("/w/src"), listOf("/w"), true)
        assertFalse(watcher.watchedRoots().holds("/w"))
        assertEquals(2L, watcher.watchedRoots().generation)
        watcher.setWatchRoots(listOf("/w/src"), listOf("/w"), false)
        assertEquals(3L, watcher.watchedRoots().generation)
    }

    @Test
    fun `a flat root holds itself but not its descendants`() {
        val roots = NativeWatchRoots(listOf("/w/src/"), listOf("/w/"), generation = 1)
        assertTrue(roots.holds("/w"))
        assertFalse(roots.holds("/w/build.gradle.kts"))
        assertFalse(roots.holdsRecursively("/w"))
        assertTrue(roots.holdsRecursively("/w/src"))
        assertFalse(roots.holdsRecursively("/w/srcgen"))
        assertEquals(2L, roots.next().generation)
        assertTrue(roots.next().holds("/w"))
    }
}
