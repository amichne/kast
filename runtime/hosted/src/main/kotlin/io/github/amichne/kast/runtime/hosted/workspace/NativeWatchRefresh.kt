package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.diagnostic.Logger
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** How much of the planned refresh a read rescans. */
@Serializable
internal enum class NativeWatchRescanMode {
    /** No Kast watcher runs here; the platform decides, as it always has. */
    PLATFORM,
    /** Only the paths the synced watcher reported since the last refresh. */
    REPORTED_ONLY,
    /** Every planned root, as if no watcher ran. */
    FULL,
}

/** Whether the watcher's applied roots let a synced read trust its reports for the planned roots. */
@Serializable
internal enum class NativeWatchCoverage {
    /** No synced watcher, so coverage was not examined. */
    NOT_EXAMINED,
    /** The watcher holds every planned root, and a full rescan has run since it began watching them. */
    COVERED,
    /** A planned root is outside the watcher's roots, or a root update is still pending. */
    UNCOVERED,
    /** The watcher holds every planned root, but no full rescan has run since it began watching them. */
    UNSCANNED,
}

/** One read's rescan decision, as the Host log records it. */
@Serializable
internal data class NativeWatchObservation(
    val sync: NativeWatchSync,
    val coverage: NativeWatchCoverage,
    val rescan: NativeWatchRescanMode,
)

/** A read's barrier outcome, and the barrier whose watcher it describes. */
internal class WatchedStart(val sync: NativeWatchSync, val barrier: NativeWatchBarrier?)

/** Syncs this Host's watcher, if it runs one, then calls [start] once from any thread. */
internal fun syncNativeWatch(start: (WatchedStart) -> Unit) {
    val barrier = NativeWatchBarrier.current()
    if (barrier == null) start(WatchedStart(NativeWatchSync.NO_WATCHER, null))
    else barrier.sync { start(WatchedStart(it, barrier)) }
}

/** The decision, and the root update a completed full rescan proves fresh. */
internal class NativeWatchRescan(
    val observation: NativeWatchObservation,
    val provesGeneration: Long?,
    private val record: (Long) -> Unit = {},
) {
    val full: Boolean
        get() = observation.rescan == NativeWatchRescanMode.FULL

    /** Records that this rescan completed, then continues with [next]. */
    fun scanned(next: () -> Unit) {
        provesGeneration?.let(record)
        next()
    }
}

/**
 * Remembers which root update the last completed full rescan ran under. A change made before the watcher began watching
 * a root is never reported, so reports are trusted only after a full rescan that started under the same applied roots.
 * One per refresh port; the decision runs on the EDT, the record on refresh completion.
 */
internal class NativeWatchFreshness {
    @Volatile private var scannedGeneration: Long? = null

    fun decide(watched: WatchedStart, sessions: List<RefreshSessionRoots>): NativeWatchRescan {
        val decision =
            when (val sync = watched.sync) {
                NativeWatchSync.NO_WATCHER ->
                    rescan(sync, NativeWatchCoverage.NOT_EXAMINED, NativeWatchRescanMode.PLATFORM)
                NativeWatchSync.WATCHER_STOPPED,
                NativeWatchSync.ROOTS_SETTLING,
                NativeWatchSync.COOKIE_UNWRITABLE,
                NativeWatchSync.TIMED_OUT -> rescan(sync, NativeWatchCoverage.NOT_EXAMINED, NativeWatchRescanMode.FULL)
                NativeWatchSync.SYNCED -> synced(watched.barrier, sessions)
            }
        log.info("kast_native_watch " + Json.encodeToString(decision.observation))
        return decision
    }

    private fun synced(barrier: NativeWatchBarrier?, sessions: List<RefreshSessionRoots>): NativeWatchRescan {
        val generation =
            barrier?.coveringGeneration(
                recursive = sessions.filter { it.recursive }.flatMap { it.roots }.map { it.path },
                flat = sessions.filterNot { it.recursive }.flatMap { it.roots }.map { it.path },
            ) ?: return rescan(NativeWatchSync.SYNCED, NativeWatchCoverage.UNCOVERED, NativeWatchRescanMode.FULL)
        return if (generation == scannedGeneration)
            rescan(NativeWatchSync.SYNCED, NativeWatchCoverage.COVERED, NativeWatchRescanMode.REPORTED_ONLY)
        else
            NativeWatchRescan(
                NativeWatchObservation(
                    NativeWatchSync.SYNCED,
                    NativeWatchCoverage.UNSCANNED,
                    NativeWatchRescanMode.FULL,
                ),
                provesGeneration = generation,
                record = { scannedGeneration = it },
            )
    }

    private fun rescan(sync: NativeWatchSync, coverage: NativeWatchCoverage, mode: NativeWatchRescanMode) =
        NativeWatchRescan(NativeWatchObservation(sync, coverage, mode), provesGeneration = null)

    private companion object {
        val log: Logger = Logger.getInstance(NativeWatchFreshness::class.java)
    }
}
