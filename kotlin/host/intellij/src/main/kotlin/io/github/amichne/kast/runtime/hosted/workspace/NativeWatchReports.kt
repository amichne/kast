package io.github.amichne.kast.runtime.hosted.workspace

/** One change that the native watcher reported, in the terms of the platform's notification sink. */
internal sealed interface NativeWatchReport {
    /** The content or the attributes of the file at [path] changed. */
    data class Changed(val path: String) : NativeWatchReport

    /** The entry at [path] appeared or went away, so its parent has other children. */
    data class CreatedOrDeleted(val path: String) : NativeWatchReport

    /** The directory at [path] or its direct children changed. */
    data class Directory(val path: String) : NativeWatchReport

    /** Anything below [path] can have changed. */
    data class Tree(val path: String) : NativeWatchReport

    /** Anything can have changed. */
    data object Everything : NativeWatchReport
}

/**
 * The reports that no completed refresh has applied. The platform keeps its own copy, which a read cannot rely on: a
 * task of the platform takes it once per second and marks the files a moment later, and only a recursive session
 * applies it. Each report stays here until [settle], so a failed refresh loses none.
 *
 * Reports arrive also while no read runs, for example from a build. More than [capacity] of them become
 * [NativeWatchReport.Everything].
 */
internal class NativeWatchReports(private val capacity: Int = 10_000) {
    /** The reports that a refresh applies. It says nothing about a report that came after [through]. */
    class Batch internal constructor(val reports: List<NativeWatchReport>, internal val through: Long)

    // Each report with the number of its latest arrival.
    private val pending = LinkedHashMap<NativeWatchReport, Long>()
    private var latest = 0L

    init {
        require(capacity > 0)
    }

    @Synchronized
    fun record(report: NativeWatchReport) {
        latest += 1
        if (pending.size == capacity && report !in pending) {
            pending.clear()
            pending[NativeWatchReport.Everything] = latest
        } else pending[report] = latest
    }

    @Synchronized fun pending(): Batch = Batch(pending.keys.toList(), latest)

    /** A refresh that applied [batch] completed. A report that came again since then stays. */
    @Synchronized
    fun settle(batch: Batch) {
        pending.keys -= pending.filterValues { it <= batch.through }.keys
    }
}
