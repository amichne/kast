package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.notification.NotificationListener
import com.intellij.openapi.util.Pair
import com.intellij.openapi.vfs.impl.local.NativeFileWatcherImpl
import com.intellij.openapi.vfs.local.FileWatcherNotificationSink
import com.intellij.openapi.vfs.local.PluggableFileWatcher

/** The watch roots the watcher last received, as the platform's canonical paths, and which update delivered them. */
internal class NativeWatchRoots(
    private val sentRecursive: List<String>,
    private val sentFlat: List<String>,
    val generation: Long,
) {
    private val recursive = sentRecursive.map { it.trimEnd('/') }
    private val flat = sentFlat.map { it.trimEnd('/') }.toSet()

    /** Whether [recursive] and [flat] are exactly the roots this update sent, which the watcher does not send again. */
    fun same(recursive: List<String>, flat: List<String>): Boolean = sentRecursive == recursive && sentFlat == flat

    fun holdsRecursively(path: String): Boolean = recursive.any { path == it || path.startsWith("$it/") }

    fun holds(path: String): Boolean = path in flat || holdsRecursively(path)

    companion object {
        val NONE = NativeWatchRoots(emptyList(), emptyList(), 0)
    }
}

/**
 * The platform's native file watcher for the managed headless Host. The platform turns the watcher off in a
 * command-line application, which the Host is; this one honors only the explicit `idea.filewatcher.disabled` property.
 * It reports through [NativeWatchBarrier], which lets a read rescan only what changed.
 */
internal class KastNativeFileWatcher : NativeFileWatcherImpl(), NativeWatchSource {
    @Volatile
    var appliedRoots: NativeWatchRoots = NativeWatchRoots.NONE
        private set

    private val generations = java.util.concurrent.atomic.AtomicLong()

    override fun running(): Boolean = isOperational

    override fun watchedRoots(): NativeWatchRoots = appliedRoots

    override fun isDisabled(): Boolean = java.lang.Boolean.getBoolean(DISABLED_PROPERTY)

    override fun initialize(sink: FileWatcherNotificationSink) {
        val barrier = NativeWatchBarrier.current()
        if (barrier == null) {
            super.initialize(sink)
            return
        }
        super.initialize(BarrierReportingSink(sink, barrier))
        barrier.attach(this)
    }

    override fun setWatchRoots(recursive: List<String>, flat: List<String>, shuttingDown: Boolean) {
        // Recorded before the roots are sent, so coverage is never claimed for roots the platform still applies.
        val applied = appliedRoots
        appliedRoots =
            when {
                shuttingDown -> NativeWatchRoots.NONE
                applied.same(recursive, flat) -> applied
                else -> NativeWatchRoots(recursive.toList(), flat.toList(), generations.incrementAndGet())
            }
        super.setWatchRoots(recursive, flat, shuttingDown)
    }

    private companion object {
        const val DISABLED_PROPERTY = "idea.filewatcher.disabled"
    }
}

/**
 * Passes every report to the platform first, then to the barrier, so a reported cookie follows every earlier report.
 */
private class BarrierReportingSink(
    private val platform: FileWatcherNotificationSink,
    private val barrier: NativeWatchBarrier,
) : FileWatcherNotificationSink {
    override fun notifyManualWatchRoots(watcher: PluggableFileWatcher, roots: Collection<String>) =
        platform.notifyManualWatchRoots(watcher, roots)

    override fun notifyMapping(mapping: Collection<Pair<String, String>>) = platform.notifyMapping(mapping)

    override fun notifyDirtyPath(path: String) {
        platform.notifyDirtyPath(path)
        barrier.reported(path)
    }

    override fun notifyPathCreatedOrDeleted(path: String) {
        platform.notifyPathCreatedOrDeleted(path)
        barrier.reported(path)
    }

    override fun notifyDirtyDirectory(path: String) {
        platform.notifyDirtyDirectory(path)
        barrier.reportedDirectory(path)
    }

    override fun notifyDirtyPathRecursive(path: String) {
        platform.notifyDirtyPathRecursive(path)
        barrier.reportedTree(path)
    }

    override fun notifyReset(path: String?) {
        platform.notifyReset(path)
        barrier.reportedTree(path)
    }

    override fun notifyUserOnFailure(message: String, listener: NotificationListener?) =
        platform.notifyUserOnFailure(message, listener)
}
