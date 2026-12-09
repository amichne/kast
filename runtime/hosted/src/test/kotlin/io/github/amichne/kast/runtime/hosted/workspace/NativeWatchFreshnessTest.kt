package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.testFramework.LightVirtualFile
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchCoverage.COVERED
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchCoverage.NOT_EXAMINED
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchCoverage.UNCOVERED
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchCoverage.UNSCANNED
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchRescanMode.FULL
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchRescanMode.PLATFORM
import io.github.amichne.kast.runtime.hosted.workspace.NativeWatchRescanMode.REPORTED_ONLY
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeWatchFreshnessTest {
    @TempDir lateinit var state: Path

    private val source = Source()
    private val platform = Platform()

    private val sessions =
        listOf(
            RefreshSessionRoots(recursive = false, listOf(file("/w"))),
            RefreshSessionRoots(recursive = true, listOf(file("/w/src/main"), file("/w/src/test"))),
        )

    private fun barrier(): NativeWatchBarrier =
        NativeWatchBarrier(NativeWatchCookies(state.resolve("cookies")), platform).also { it.attach(source) }

    private fun NativeWatchFreshness.synced(barrier: NativeWatchBarrier) =
        decide(WatchedStart(NativeWatchSync.SYNCED, barrier), sessions)

    @Test
    fun `without a Kast watcher the platform decides`() {
        val rescan = NativeWatchFreshness().decide(WatchedStart(NativeWatchSync.NO_WATCHER, null), sessions)
        assertEquals(NativeWatchObservation(NativeWatchSync.NO_WATCHER, NOT_EXAMINED, PLATFORM), rescan.observation)
        assertEquals(false, rescan.full)
    }

    @Test
    fun `every barrier failure rescans every planned root without proving freshness`() {
        val failures =
            listOf(
                NativeWatchSync.WATCHER_STOPPED,
                NativeWatchSync.ROOTS_SETTLING,
                NativeWatchSync.COOKIE_UNWRITABLE,
                NativeWatchSync.TIMED_OUT,
            )
        for (failure in failures) {
            val freshness = NativeWatchFreshness()
            source.roots = covering(generation = 1)
            val rescan = freshness.decide(WatchedStart(failure, barrier()), sessions)
            assertEquals(NativeWatchObservation(failure, NOT_EXAMINED, FULL), rescan.observation)
            rescan.scanned {}
            assertEquals(UNSCANNED, freshness.synced(barrier()).observation.coverage, "$failure")
        }
    }

    @Test
    fun `a synced read outside the watched roots rescans every planned root`() {
        source.roots = NativeWatchRoots(listOf("/w/src/main"), listOf("/w"), generation = 1)
        val rescan = NativeWatchFreshness().synced(barrier())
        assertEquals(NativeWatchObservation(NativeWatchSync.SYNCED, UNCOVERED, FULL), rescan.observation)
    }

    @Test
    fun `reports are trusted only after a full rescan completes under the same roots`() {
        val freshness = NativeWatchFreshness()
        val barrier = barrier()
        source.roots = covering(generation = 1)
        val first = freshness.synced(barrier)
        assertEquals(NativeWatchObservation(NativeWatchSync.SYNCED, UNSCANNED, FULL), first.observation)
        assertEquals(UNSCANNED, freshness.synced(barrier).observation.coverage)
        val completed = mutableListOf<String>()
        first.scanned { completed += "first" }
        assertEquals(listOf("first"), completed)
        val trusted = freshness.synced(barrier)
        assertEquals(NativeWatchObservation(NativeWatchSync.SYNCED, COVERED, REPORTED_ONLY), trusted.observation)
        assertEquals(false, trusted.full)
        source.roots = covering(generation = 2)
        assertEquals(UNSCANNED, freshness.synced(barrier).observation.coverage)
    }

    @Test
    fun `a rescan that proved older roots does not prove newer ones`() {
        val freshness = NativeWatchFreshness()
        val barrier = barrier()
        source.roots = covering(generation = 1)
        val older = freshness.synced(barrier)
        source.roots = covering(generation = 2)
        older.scanned {}
        assertEquals(UNSCANNED, freshness.synced(barrier).observation.coverage)
    }

    @Test
    fun `the observation encodes every decision field by name`() {
        assertEquals(
            """{"sync":"SYNCED","coverage":"COVERED","rescan":"REPORTED_ONLY"}""",
            Json.encodeToString(NativeWatchObservation(NativeWatchSync.SYNCED, COVERED, REPORTED_ONLY)),
        )
    }

    private fun covering(generation: Long) = NativeWatchRoots(listOf("/w/src"), listOf("/w"), generation)

    private fun file(path: String): LightVirtualFile =
        object : LightVirtualFile(path.substringAfterLast('/')) {
            override fun getPath(): String = path
        }

    private class Source : NativeWatchSource {
        var roots = NativeWatchRoots.NONE

        override fun running(): Boolean = true

        override fun watchedRoots(): NativeWatchRoots = roots
    }

    private class Platform : NativeWatchPlatform {
        override fun watch(directory: String) = error("a decision never watches a directory")

        override fun settling(): Boolean = false

        override fun expire(arrival: CompletableFuture<Unit>) = error("a decision never writes a cookie")
    }
}
