package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.impl.local.LocalFileSystemImpl
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.Serializable

/** Whether a read may rescan only the paths the native watcher reported, and why not when it may not. */
@Serializable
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
    /** The last full rescan took less time than the last barrier wait, so this read rescans without waiting. */
    RESCAN_QUICKER,
}

/** The watcher a barrier observes: whether its process runs, and the roots it last received. */
internal interface NativeWatchSource {
    fun running(): Boolean

    fun watchedRoots(): NativeWatchRoots
}

/** The platform effects of a barrier: watching the cookie directory, pending root updates, and the allowance. */
internal interface NativeWatchPlatform {
    fun watch(directory: String)

    fun settling(): Boolean

    /** Fails [arrival] if the cookie has not arrived within the allowance. */
    fun expire(arrival: CompletableFuture<Unit>)
}

private object IntellijNativeWatchPlatform : NativeWatchPlatform {
    private const val ALLOWANCE_MILLISECONDS = 2_000L

    override fun watch(directory: String) {
        LocalFileSystem.getInstance().addRootToWatch(directory, false)
    }

    override fun settling(): Boolean =
        (LocalFileSystem.getInstance() as? LocalFileSystemImpl)?.fileWatcher?.isSettingRoots ?: true

    override fun expire(arrival: CompletableFuture<Unit>) {
        arrival.orTimeout(ALLOWANCE_MILLISECONDS, TimeUnit.MILLISECONDS)
    }
}

/**
 * The ordering barrier between the native watcher and a read: a fresh cookie file in a watched, Host-private directory.
 * The watcher reports changes in the order the file system made them, and [reported] keeps each report before it
 * releases a cookie, so once the cookie is reported every change made before the read arrived is among the [reports].
 * Every outcome other than [NativeWatchSync.SYNCED] keeps the full rescan.
 */
internal class NativeWatchBarrier(
    private val cookies: NativeWatchCookies = NativeWatchCookies(PathManager.getSystemDir().resolve(COOKIE_DIRECTORY)),
    private val platform: NativeWatchPlatform = IntellijNativeWatchPlatform,
) {
    /** Every change that the watcher reported and that no completed refresh has applied. */
    val reports = NativeWatchReports()

    private val pending = ConcurrentHashMap<String, CompletableFuture<Unit>>()
    private val sequence = AtomicLong()

    // A cookie left by an earlier Host never shares a name with this one's.
    private val prefix = "sync-${UUID.randomUUID()}-"

    @Volatile private var source: NativeWatchSource? = null

    @Volatile private var watching = false

    fun attach(source: NativeWatchSource) {
        this.source = source
    }

    /** Calls [done] exactly once, from a watcher, timer or caller thread; never blocks the caller. */
    fun sync(done: (NativeWatchSync) -> Unit) {
        val running = source ?: return done(NativeWatchSync.NO_WATCHER)
        if (!running.running()) return done(NativeWatchSync.WATCHER_STOPPED)
        if (!watching) return done(watchCookieDirectory())
        if (platform.settling()) return done(NativeWatchSync.ROOTS_SETTLING)
        val name = prefix + sequence.incrementAndGet()
        val arrival = CompletableFuture<Unit>()
        pending[name] = arrival
        when (cookies.create(name)) {
            NativeWatchCookieWrite.WRITTEN -> Unit
            NativeWatchCookieWrite.FAILED -> {
                pending.remove(name)
                return done(NativeWatchSync.COOKIE_UNWRITABLE)
            }
        }
        arrival.whenComplete { _, failure ->
            pending.remove(name)
            cookies.remove(name)
            done(if (failure == null) NativeWatchSync.SYNCED else NativeWatchSync.TIMED_OUT)
        }
        platform.expire(arrival)
    }

    /**
     * The root update under which the watcher holds every planned root, or null while an update is pending or a root is
     * missing. A full rescan proves freshness only for the update it ran under.
     */
    fun coveringGeneration(recursive: Collection<String>, flat: Collection<String>): Long? {
        val running = source ?: return null
        if (platform.settling()) return null
        val roots = running.watchedRoots()
        return roots.generation.takeIf { recursive.all(roots::holdsRecursively) && flat.all(roots::holds) }
    }

    /** Keeps [report] for the next refresh, and then releases each pending cookie that it covers. */
    fun reported(report: NativeWatchReport) {
        when (report) {
            is NativeWatchReport.Changed -> reportedEntry(report.path, report)
            is NativeWatchReport.CreatedOrDeleted -> reportedEntry(report.path, report)
            is NativeWatchReport.Directory ->
                if (report.path.trimEnd('/') == cookies.directory) releaseAll() else reports.record(report)
            is NativeWatchReport.Tree -> {
                reports.record(report)
                if ("${cookies.directory}/".startsWith("${report.path.trimEnd('/')}/")) releaseAll()
            }
            NativeWatchReport.Everything -> {
                reports.record(report)
                releaseAll()
            }
        }
    }

    /** The cookies are no input of a read, so no refresh applies their reports. */
    private fun reportedEntry(path: String, report: NativeWatchReport) {
        if (path.substringBeforeLast('/') == cookies.directory)
            pending.remove(path.substringAfterLast('/'))?.complete(Unit)
        else reports.record(report)
    }

    private fun releaseAll() = pending.keys.toList().forEach { pending.remove(it)?.complete(Unit) }

    /** The first sync adds the cookie directory to the watch roots; that update is still pending, so it cannot sync. */
    private fun watchCookieDirectory(): NativeWatchSync =
        when (cookies.prepare()) {
            NativeWatchCookieWrite.FAILED -> NativeWatchSync.COOKIE_UNWRITABLE
            NativeWatchCookieWrite.WRITTEN -> {
                platform.watch(cookies.directory)
                watching = true
                NativeWatchSync.ROOTS_SETTLING
            }
        }

    companion object {
        const val COOKIE_DIRECTORY = "kast-watch-sync"

        /** The barrier of this Host, or null where the managed headless descriptor is not installed. */
        fun current(): NativeWatchBarrier? =
            ApplicationManager.getApplication().getService(NativeWatchBarrier::class.java)
    }
}
