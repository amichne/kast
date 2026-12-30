package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.notification.NotificationListener
import com.intellij.openapi.util.Pair
import com.intellij.openapi.vfs.impl.local.NativeFileWatcherImpl
import com.intellij.openapi.vfs.local.FileWatcherNotificationSink
import com.intellij.openapi.vfs.local.PluggableFileWatcher

/**
 * The watch roots the watcher last received, as the platform's canonical paths, and the generation that names this
 * application of them. Every root update and every acknowledgement from the watcher process, including the one after a
 * process restart, starts a new generation: reports cannot cover a time the process did not watch.
 */
internal class NativeWatchRoots(recursive: Collection<String>, flat: Collection<String>, val generation: Long) {
    private val recursive = recursive.map { it.trimEnd('/') }
    private val flat = flat.map { it.trimEnd('/') }.toSet()

    fun holdsRecursively(path: String): Boolean = recursive.any { path == it || path.startsWith("$it/") }

    fun holds(path: String): Boolean = path in flat || holdsRecursively(path)

    /** The same roots under the next generation. */
    fun next(): NativeWatchRoots = NativeWatchRoots(recursive, flat, generation + 1)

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
    @Volatile private var appliedRoots: NativeWatchRoots = NativeWatchRoots.NONE

    private val rootsLock = Any()

    override fun running(): Boolean = isOperational

    override fun watchedRoots(): NativeWatchRoots = appliedRoots

    override fun isDisabled(): Boolean = java.lang.Boolean.getBoolean(DISABLED_PROPERTY)

    override fun initialize(sink: FileWatcherNotificationSink) {
        val barrier = NativeWatchBarrier.current()
        if (barrier == null) {
            super.initialize(sink)
            return
        }
        super.initialize(BarrierReportingSink(sink, barrier, this))
        barrier.attach(this)
    }

    override fun setWatchRoots(recursive: List<String>, flat: List<String>, shuttingDown: Boolean) {
        // Recorded before the roots are sent, so coverage is never claimed for roots the platform still applies.
        // Only the record is locked: the reader thread that acknowledges roots must never wait on a root write.
        synchronized(rootsLock) {
            // Generations only grow, so a rescan proved under earlier roots never matches later ones.
            val generation = appliedRoots.generation + 1
            appliedRoots =
                if (shuttingDown) NativeWatchRoots(emptyList(), emptyList(), generation)
                else NativeWatchRoots(recursive, flat, generation)
        }
        super.setWatchRoots(recursive, flat, shuttingDown)
    }

    /** The watcher process applied its roots, after an update or after it restarted. */
    fun rootsAcknowledged() {
        synchronized(rootsLock) { appliedRoots = appliedRoots.next() }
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
    private val watcher: KastNativeFileWatcher,
) : FileWatcherNotificationSink {
    override fun notifyManualWatchRoots(watcher: PluggableFileWatcher, roots: Collection<String>) {
        platform.notifyManualWatchRoots(watcher, roots)
        if (watcher === this.watcher) this.watcher.rootsAcknowledged()
    }

    override fun notifyMapping(mapping: Collection<Pair<String, String>>) = platform.notifyMapping(mapping)

    override fun notifyDirtyPath(path: String) {
        platform.notifyDirtyPath(path)
        barrier.reported(NativeWatchReport.Changed(path))
    }

    override fun notifyPathCreatedOrDeleted(path: String) {
        platform.notifyPathCreatedOrDeleted(path)
        barrier.reported(NativeWatchReport.CreatedOrDeleted(path))
    }

    override fun notifyDirtyDirectory(path: String) {
        platform.notifyDirtyDirectory(path)
        barrier.reported(NativeWatchReport.Directory(path))
    }

    override fun notifyDirtyPathRecursive(path: String) {
        platform.notifyDirtyPathRecursive(path)
        barrier.reported(NativeWatchReport.Tree(path))
    }

    override fun notifyReset(path: String?) {
        platform.notifyReset(path)
        barrier.reported(if (path == null) NativeWatchReport.Everything else NativeWatchReport.Tree(path))
    }

    override fun notifyUserOnFailure(message: String, listener: NotificationListener?) =
        platform.notifyUserOnFailure(message, listener)
}
