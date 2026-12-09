package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.impl.local.LocalFileSystemImpl
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Whether a read may rescan only the paths the native watcher reported, and why not when it may not. */
@kotlinx.serialization.Serializable
internal enum class NativeWatchSync {
    /** The watcher reported a cookie written after the read arrived, so every earlier change is already recorded. */
    SYNCED,
    /** No Kast watcher runs in this Host, as in a desktop IDE, whose refresh keeps rescanning its roots. */
    NO_WATCHER,
    /** The watcher process is not running. */
    WATCHER_STOPPED,
    /** Watch roots are being applied, so a change under a new root may go unreported. */
    ROOTS_SETTLING,
    /** The cookie could not be written into its private directory. */
    COOKIE_UNWRITABLE,
    /** The watcher did not report the cookie within the allowance. */
    TIMED_OUT,
}

/**
 * The ordering barrier between the native watcher and a read: a fresh cookie file in a watched, Host-private directory.
 * The watcher reports changes in the order the file system made them, and [KastNativeFileWatcher] passes each report to
 * the platform before it tells this barrier, so once the cookie is reported every change made before the read arrived
 * is among the platform's dirty paths. Every outcome other than [NativeWatchSync.SYNCED] keeps the full rescan.
 */
internal class NativeWatchBarrier(
    private val cookies: NativeWatchCookies = NativeWatchCookies(PathManager.getSystemDir().resolve(COOKIE_DIRECTORY)),
    private val allowance: Duration = SYNC_ALLOWANCE,
) {
    private val pending = ConcurrentHashMap<String, CompletableFuture<Unit>>()
    private val sequence = AtomicLong()

    @Volatile private var watcher: KastNativeFileWatcher? = null

    @Volatile private var directoryWatch: LocalFileSystem.WatchRequest? = null

    fun attach(watcher: KastNativeFileWatcher) {
        this.watcher = watcher
    }

    /** Calls [done] exactly once, from a watcher, timer or caller thread; never blocks the caller. */
    fun sync(done: (NativeWatchSync) -> Unit) {
        val running = watcher ?: return done(NativeWatchSync.NO_WATCHER)
        if (!running.isOperational) return done(NativeWatchSync.WATCHER_STOPPED)
        if (!watchCookieDirectory() || settling()) return done(NativeWatchSync.ROOTS_SETTLING)
        val name = COOKIE_PREFIX + sequence.incrementAndGet()
        val arrival = CompletableFuture<Unit>()
        pending[name] = arrival
        when (cookies.create(name)) {
            NativeWatchCookieWrite.WRITTEN -> Unit
            NativeWatchCookieWrite.FAILED -> {
                pending.remove(name)
                return done(NativeWatchSync.COOKIE_UNWRITABLE)
            }
        }
        arrival.orTimeout(allowance.inWholeMilliseconds, TimeUnit.MILLISECONDS).whenComplete { _, failure ->
            pending.remove(name)
            cookies.remove(name)
            done(if (failure == null) NativeWatchSync.SYNCED else NativeWatchSync.TIMED_OUT)
        }
    }

    /**
     * The root update under which the watcher holds every planned root, or null while an update is pending or a root is
     * missing. A full rescan proves freshness only for the update it ran under.
     */
    fun coveringGeneration(recursive: Collection<String>, flat: Collection<String>): Long? {
        val running = watcher ?: return null
        if (settling()) return null
        val roots = running.appliedRoots
        return roots.generation.takeIf { recursive.all(roots::holdsRecursively) && flat.all(roots::holds) }
    }

    /** A report of one path: the cookie it names has arrived. */
    fun reported(path: String) {
        if (path.substringBeforeLast('/').endsWith("/$COOKIE_DIRECTORY"))
            pending.remove(path.substringAfterLast('/'))?.complete(Unit)
    }

    /**
     * A report that marks everything under [path] dirty, or everything when it is null: every pending cookie under it
     * has arrived, because the platform rescans the whole tree.
     */
    fun reportedTree(path: String?) {
        if (path == null || "${cookies.directory}/".startsWith("${path.trimEnd('/')}/")) releaseAll()
    }

    /** A report that the entries of the directory [path] changed: it names the cookies only for their own directory. */
    fun reportedDirectory(path: String) {
        if (path.trimEnd('/') == cookies.directory) releaseAll()
    }

    private fun releaseAll() = pending.keys.toList().forEach { pending.remove(it)?.complete(Unit) }

    private fun watchCookieDirectory(): Boolean {
        if (directoryWatch != null) return true
        if (cookies.prepare() != NativeWatchCookieWrite.WRITTEN) return false
        directoryWatch = LocalFileSystem.getInstance().addRootToWatch(cookies.directory, false)
        // The roots it adds are still being applied; this read keeps the full rescan.
        return false
    }

    private fun settling(): Boolean =
        (LocalFileSystem.getInstance() as? LocalFileSystemImpl)?.fileWatcher?.isSettingRoots ?: true

    companion object {
        const val COOKIE_DIRECTORY = "kast-watch-sync"
        private const val COOKIE_PREFIX = "sync-"
        private val SYNC_ALLOWANCE = 2.seconds

        /** The barrier of this Host, or null where the managed headless descriptor is not installed. */
        fun current(): NativeWatchBarrier? =
            ApplicationManager.getApplication().getService(NativeWatchBarrier::class.java)
    }
}
