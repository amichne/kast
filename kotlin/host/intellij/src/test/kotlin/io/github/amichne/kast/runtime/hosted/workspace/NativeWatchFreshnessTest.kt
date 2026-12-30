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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    fun `each rescan applies the pending reports, and only its completion settles them`() {
        val barrier = barrier()
        source.roots = covering(generation = 1)
        val change = NativeWatchReport.Changed("/w/build.gradle.kts")
        barrier.reported(change)
        val failed = NativeWatchFreshness().synced(barrier)
        assertEquals(listOf(change), failed.reported)
        val freshness = NativeWatchFreshness()
        val full = freshness.synced(barrier)
        assertEquals(listOf(change), full.reported)
        val later = NativeWatchReport.Changed("/w/src/main/A.kt")
        barrier.reported(later)
        full.scanned {}
        val trusted = freshness.synced(barrier)
        assertEquals(REPORTED_ONLY, trusted.observation.rescan)
        assertEquals(listOf(later), trusted.reported)
        trusted.scanned {}
        assertEquals(emptyList<NativeWatchReport>(), freshness.synced(barrier).reported)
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
    fun `a read that skips the barrier still rescans fully and proves the generation`() {
        val freshness = NativeWatchFreshness()
        val barrier = barrier()
        source.roots = covering(generation = 1)
        val quicker = WatchedStart(NativeWatchSync.RESCAN_QUICKER, barrier)
        val first = freshness.decide(quicker, sessions)
        assertEquals(NativeWatchObservation(NativeWatchSync.RESCAN_QUICKER, UNSCANNED, FULL), first.observation)
        first.scanned {}
        assertEquals(
            NativeWatchObservation(NativeWatchSync.RESCAN_QUICKER, COVERED, FULL),
            freshness.decide(quicker, sessions).observation,
        )
        assertEquals(REPORTED_ONLY, freshness.synced(barrier).observation.rescan)
    }

    @Test
    fun `the barrier is skipped while a full rescan is quicker, and probed again every sixteen reads`() {
        val clock = Clock()
        val barrier = NativeWatchBarrier(NativeWatchCookies(state.resolve("cookies")), platform)
        barrier.attach(source)
        val freshness = NativeWatchFreshness(barrier = { barrier }, nanoTime = clock::now)
        val starts = mutableListOf<NativeWatchSync>()
        freshness.sync { starts += it.sync }
        assertEquals(listOf(NativeWatchSync.ROOTS_SETTLING), starts)
        // Without a measured rescan, every read waits for the barrier.
        freshness.sync { starts += it.sync }
        clock.now += 50
        barrier.reported(NativeWatchReport.Everything)
        val rescan = freshness.decide(WatchedStart(NativeWatchSync.TIMED_OUT, barrier), sessions)
        clock.now += 10
        rescan.scanned {}
        starts.clear()
        repeat(16) { freshness.sync { starts += it.sync } }
        assertEquals(List(15) { NativeWatchSync.RESCAN_QUICKER }, starts.take(15))
        assertEquals(emptyList<NativeWatchSync>(), starts.drop(15))
        clock.now += 5
        barrier.reported(NativeWatchReport.Everything)
        assertEquals(NativeWatchSync.SYNCED, starts.last())
        // The probe took less time than the rescan, so the next read waits for the barrier again.
        freshness.sync { starts += it.sync }
        assertEquals(16, starts.size)
        barrier.reported(NativeWatchReport.Everything)
        assertEquals(NativeWatchSync.SYNCED, starts.drop(16).single())
    }

    @Test
    fun `a Host without a barrier starts at once without one`() {
        val starts = mutableListOf<WatchedStart>()
        NativeWatchFreshness(barrier = { null }).sync { starts += it }
        assertEquals(NativeWatchSync.NO_WATCHER, starts.single().sync)
        assertEquals(null, starts.single().barrier)
    }

    @Test
    fun `the observation encodes every decision field by name`() {
        val encoded =
            Json.parseToJsonElement(
                    Json.encodeToString(NativeWatchObservation(NativeWatchSync.SYNCED, COVERED, REPORTED_ONLY))
                )
                .jsonObject
        assertEquals(
            mapOf("sync" to "SYNCED", "coverage" to "COVERED", "rescan" to "REPORTED_ONLY"),
            encoded.mapValues { it.value.jsonPrimitive.content },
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

    private class Clock {
        var now = 0L
    }

    private class Platform : NativeWatchPlatform {
        override fun watch(directory: String) = Unit

        override fun settling(): Boolean = false

        override fun expire(arrival: CompletableFuture<Unit>) = Unit
    }
}
