package io.github.amichne.kast.runtime.hosted.workspace

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Whether a cookie file, or its directory, now exists. */
internal enum class NativeWatchCookieWrite {
    WRITTEN,
    FAILED,
}

/**
 * The only writer of watch barrier cookies: empty files in one directory of the Host's private system path. Each cookie
 * has a fresh name, because the native watcher drops a report that repeats a recent path.
 */
internal class NativeWatchCookies(directory: Path) {
    /** The directory as the watcher reports it: its real path once it exists. */
    @Volatile
    var directory: String = directory.toString()
        private set

    private val location = directory

    fun prepare(): NativeWatchCookieWrite =
        try {
            Files.createDirectories(location)
            directory = location.toRealPath().toString()
            NativeWatchCookieWrite.WRITTEN
        } catch (_: IOException) {
            NativeWatchCookieWrite.FAILED
        }

    fun create(name: String): NativeWatchCookieWrite =
        try {
            Files.createFile(location.resolve(name))
            NativeWatchCookieWrite.WRITTEN
        } catch (_: IOException) {
            NativeWatchCookieWrite.FAILED
        }

    /** A cookie that cannot be removed stays until the next Host start; it never affects a read. */
    fun remove(name: String) {
        try {
            Files.deleteIfExists(location.resolve(name))
        } catch (_: IOException) {
            Unit
        }
    }
}
