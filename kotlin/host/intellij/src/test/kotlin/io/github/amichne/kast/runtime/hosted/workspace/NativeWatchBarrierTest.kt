package io.github.amichne.kast.runtime.hosted.workspace

import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchSync.COOKIE_UNWRITABLE
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchSync.NO_WATCHER
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchSync.ROOTS_SETTLING
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchSync.SYNCED
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchSync.TIMED_OUT
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchSync.WATCHER_STOPPED
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeoutException
import kotlin.io.path.listDirectoryEntries
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeWatchBarrierTest {
    @TempDir lateinit var state: Path

    private val platform = ScriptedPlatform()
    private val source = ScriptedSource()

    private val directory: Path
        get() = state.resolve("cookies")

    private fun barrier(): NativeWatchBarrier = NativeWatchBarrier(NativeWatchCookies(directory), platform)

    private fun NativeWatchBarrier.syncOnce(): Outcome = Outcome().also { sync(it::record) }

    /** A barrier whose cookie directory the watcher already watches. */
    private fun watched(): NativeWatchBarrier =
        barrier().also {
            it.attach(source)
            assertEquals(ROOTS_SETTLING, it.syncOnce().only())
        }

    @Test
    fun `a Host without a Kast watcher reports no watcher`() {
        assertEquals(NO_WATCHER, barrier().syncOnce().only())
        assertEquals(emptyList<String>(), platform.watched)
    }

    @Test
    fun `a stopped watcher keeps the full rescan`() {
        source.operational = false
        val barrier = barrier().also { it.attach(source) }
        assertEquals(WATCHER_STOPPED, barrier.syncOnce().only())
        assertEquals(emptyList<String>(), platform.watched)
    }

    @Test
    fun `the first sync only adds the cookie directory to the watch roots`() {
        val _ = watched()
        assertEquals(listOf(directory.toRealPath().toString()), platform.watched)
        assertEquals(emptyList<Path>(), directory.listDirectoryEntries())
    }

    @Test
    fun `a pending root update keeps the full rescan without writing a cookie`() {
        val barrier = watched()
        platform.settling = true
        assertEquals(ROOTS_SETTLING, barrier.syncOnce().only())
        assertEquals(emptyList<Path>(), directory.listDirectoryEntries())
    }

    @Test
    fun `a reported cookie syncs the read and is removed`() {
        val barrier = watched()
        val outcome = barrier.syncOnce()
        val cookie = directory.listDirectoryEntries().single()
        assertEquals(emptyList<NativeWatchSync>(), outcome.seen)
        barrier.reported(directory.resolveSibling("other").resolve(cookie.fileName).toString())
        barrier.reported(directory.toRealPath().resolve("unrelated").toString())
        assertEquals(emptyList<NativeWatchSync>(), outcome.seen)
        barrier.reported(directory.toRealPath().resolve(cookie.fileName).toString())
        assertEquals(SYNCED, outcome.only())
        assertEquals(emptyList<Path>(), directory.listDirectoryEntries())
    }

    @Test
    fun `a rescan of the cookie directory or an ancestor releases every pending read`() {
        val real = watched().let { directory.toRealPath() }
        for (report in
            listOf<(NativeWatchBarrier) -> Unit>(
                { it.reportedDirectory(real.toString()) },
                { it.reportedTree(real.parent.toString()) },
                { it.reportedTree(null) },
            )) {
            val barrier = watched()
            val first = barrier.syncOnce()
            val second = barrier.syncOnce()
            barrier.reportedDirectory(real.parent.toString())
            barrier.reportedTree(real.resolveSibling("cookies-other").toString())
            assertEquals(emptyList<NativeWatchSync>(), first.seen + second.seen)
            report(barrier)
            assertEquals(SYNCED, first.only())
            assertEquals(SYNCED, second.only())
        }
    }

    @Test
    fun `a cookie that does not arrive within the allowance times out`() {
        val barrier = watched()
        val outcome = barrier.syncOnce()
        platform.arrivals.single().completeExceptionally(TimeoutException())
        assertEquals(TIMED_OUT, outcome.only())
        assertEquals(emptyList<Path>(), directory.listDirectoryEntries())
        barrier.reportedTree(null)
        assertEquals(TIMED_OUT, outcome.only())
    }

    @Test
    fun `an unwritable cookie directory keeps the full rescan`() {
        Files.writeString(directory, "not a directory")
        val barrier = barrier().also { it.attach(source) }
        assertEquals(COOKIE_UNWRITABLE, barrier.syncOnce().only())
        assertEquals(emptyList<String>(), platform.watched)
    }

    @Test
    fun `a cookie that cannot be written keeps the full rescan`() {
        val barrier = watched()
        Files.delete(directory)
        Files.writeString(directory, "not a directory")
        assertEquals(COOKIE_UNWRITABLE, barrier.syncOnce().only())
        assertEquals(emptyList<CompletableFuture<Unit>>(), platform.arrivals)
    }

    @Test
    fun `coverage names the root update that holds every planned root`() {
        val barrier = barrier().also { it.attach(source) }
        source.roots = NativeWatchRoots(listOf("/w/src/"), listOf("/w"), generation = 4)
        assertEquals(4L, barrier.coveringGeneration(recursive = listOf("/w/src", "/w/src/main"), flat = listOf("/w")))
        assertEquals(4L, barrier.coveringGeneration(recursive = emptyList(), flat = listOf("/w/src/build.gradle.kts")))
        assertNull(barrier.coveringGeneration(recursive = listOf("/w"), flat = emptyList()))
        assertNull(barrier.coveringGeneration(recursive = listOf("/w/srcgen"), flat = emptyList()))
        assertNull(barrier.coveringGeneration(recursive = emptyList(), flat = listOf("/w/build.gradle.kts")))
        platform.settling = true
        assertNull(barrier.coveringGeneration(recursive = listOf("/w/src"), flat = listOf("/w")))
    }

    @Test
    fun `coverage without a watcher holds nothing`() {
        assertNull(barrier().coveringGeneration(recursive = listOf("/w"), flat = emptyList()))
    }

    private class Outcome {
        val seen = mutableListOf<NativeWatchSync>()

        fun record(sync: NativeWatchSync) {
            seen += sync
        }

        fun only(): NativeWatchSync = seen.single()
    }

    private class ScriptedSource : NativeWatchSource {
        var operational = true
        var roots = NativeWatchRoots.NONE

        override fun running(): Boolean = operational

        override fun watchedRoots(): NativeWatchRoots = roots
    }

    private class ScriptedPlatform : NativeWatchPlatform {
        val watched = mutableListOf<String>()
        val arrivals = mutableListOf<CompletableFuture<Unit>>()
        var settling = false

        override fun watch(directory: String) {
            watched += directory
        }

        override fun settling(): Boolean = settling

        override fun expire(arrival: CompletableFuture<Unit>) {
            arrivals += arrival
        }
    }
}
