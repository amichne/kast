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
internal class WatchedStart(val sync: NativeWatchSync, val barrier: NativeWatchBarrier?) {
    /** The reports of the barrier's watcher; none where no watcher runs. */
    val reports: NativeWatchReports = barrier?.reports ?: NativeWatchReports()
}

/**
 * The decision, the watcher's reports that the rescan applies, and what its completion records: the applied reports,
 * the rescan's cost, and for a full rescan the roots it proved.
 */
internal class NativeWatchRescan(
    val observation: NativeWatchObservation,
    private val reports: NativeWatchReports,
    private val completed: () -> Unit = {},
) {
    private val batch = reports.pending()

    val reported: List<NativeWatchReport>
        get() = batch.reports

    val full: Boolean
        get() = observation.rescan == NativeWatchRescanMode.FULL

    /** Records that this rescan completed, then continues with [next]. */
    fun scanned(next: () -> Unit) {
        reports.settle(batch)
        completed()
        next()
    }
}

/**
 * Remembers which root generation the last completed full rescan ran under. A change made before the watcher began
 * watching a root is never reported, so reports are trusted only after a full rescan that started under the same
 * generation. It also picks the cheaper of two correct refreshes: where a full rescan is quicker than the watcher's
 * event latency, waiting for the barrier only slows the read, so it rescans and probes the barrier again every
 * [PROBE_INTERVAL] reads. One per refresh port; the decision runs on the EDT, the records on other threads.
 */
internal class NativeWatchFreshness(
    private val barrier: () -> NativeWatchBarrier? = NativeWatchBarrier::current,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    @Volatile private var scannedGeneration: Long? = null

    @Volatile private var lastSyncNanos: Long? = null

    @Volatile private var lastFullNanos: Long? = null

    private var skipped = 0

    /** Syncs the watcher when waiting for it is the cheaper refresh, then calls [start] once from any thread. */
    fun sync(start: (WatchedStart) -> Unit) {
        val current = barrier() ?: return start(WatchedStart(NativeWatchSync.NO_WATCHER, null))
        if (!prefersSync()) return start(WatchedStart(NativeWatchSync.RESCAN_QUICKER, current))
        val began = nanoTime()
        current.sync { sync ->
            // Only a written cookie measures the watcher's latency; the other outcomes return at once.
            if (sync == NativeWatchSync.SYNCED || sync == NativeWatchSync.TIMED_OUT) lastSyncNanos = nanoTime() - began
            start(WatchedStart(sync, current))
        }
    }

    fun decide(watched: WatchedStart, sessions: List<RefreshSessionRoots>): NativeWatchRescan {
        val decision =
            when (val sync = watched.sync) {
                NativeWatchSync.NO_WATCHER ->
                    NativeWatchRescan(
                        NativeWatchObservation(sync, NativeWatchCoverage.NOT_EXAMINED, NativeWatchRescanMode.PLATFORM),
                        watched.reports,
                    )
                NativeWatchSync.WATCHER_STOPPED,
                NativeWatchSync.ROOTS_SETTLING,
                NativeWatchSync.COOKIE_UNWRITABLE,
                NativeWatchSync.TIMED_OUT -> full(watched, NativeWatchCoverage.NOT_EXAMINED, proves = null)
                NativeWatchSync.SYNCED,
                NativeWatchSync.RESCAN_QUICKER -> examined(watched, sessions)
            }
        log.info("kast_native_watch " + Json.encodeToString(decision.observation))
        return decision
    }

    @Synchronized
    private fun prefersSync(): Boolean {
        val wait = lastSyncNanos
        val full = lastFullNanos
        if (wait == null || full == null || wait < full) return true
        skipped += 1
        if (skipped < PROBE_INTERVAL) return false
        skipped = 0
        return true
    }

    private fun examined(watched: WatchedStart, sessions: List<RefreshSessionRoots>): NativeWatchRescan {
        val generation =
            watched.barrier?.coveringGeneration(
                recursive = sessions.filter { it.recursive }.flatMap { it.roots }.map { it.path },
                flat = sessions.filterNot { it.recursive }.flatMap { it.roots }.map { it.path },
            ) ?: return full(watched, NativeWatchCoverage.UNCOVERED, proves = null)
        return when {
            generation != scannedGeneration -> full(watched, NativeWatchCoverage.UNSCANNED, proves = generation)
            watched.sync == NativeWatchSync.SYNCED ->
                NativeWatchRescan(
                    NativeWatchObservation(
                        watched.sync,
                        NativeWatchCoverage.COVERED,
                        NativeWatchRescanMode.REPORTED_ONLY,
                    ),
                    watched.reports,
                )
            else -> full(watched, NativeWatchCoverage.COVERED, proves = generation)
        }
    }

    /** A full rescan; its completion records its cost and, when [proves] is set, that the generation is fresh. */
    private fun full(watched: WatchedStart, coverage: NativeWatchCoverage, proves: Long?): NativeWatchRescan {
        val began = nanoTime()
        val observation = NativeWatchObservation(watched.sync, coverage, NativeWatchRescanMode.FULL)
        return NativeWatchRescan(observation, watched.reports) {
            lastFullNanos = nanoTime() - began
            if (proves != null) scannedGeneration = proves
        }
    }

    private companion object {
        const val PROBE_INTERVAL = 16
        val log: Logger = Logger.getInstance(NativeWatchFreshness::class.java)
    }
}
