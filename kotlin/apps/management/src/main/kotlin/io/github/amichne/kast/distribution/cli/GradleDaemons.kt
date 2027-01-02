package io.github.amichne.kast.distribution.cli

import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** What the last state line in the log of a daemon says. */
internal enum class GradleDaemonActivity(val text: String) {
    IDLE("idle"),
    BUSY("busy"),

    /** The log has no state line that this Kast can read. */
    UNRECORDED("state not in its log"),
}

/** The directory of the last build that a daemon served. A daemon that served none belongs to no project. */
internal sealed interface GradleDaemonBuild {
    data class Served(val directory: String) : GradleDaemonBuild

    data object None : GradleDaemonBuild
}

/** A live Gradle daemon of one Gradle home. Its own log names its process, its last build and its state. */
internal class GradleDaemon(
    private val process: ProcessHandle,
    val build: GradleDaemonBuild,
    val activity: GradleDaemonActivity,
) {
    val pid: Long
        get() = process.pid()

    /**
     * Ends an idle daemon as its own idle timeout does, and waits for its exit. The PID must still show the command of
     * a daemon, because another container can have written the log on a shared volume.
     */
    fun stopped(allowance: Duration): Boolean {
        val daemon = process.info().arguments().map { MAIN_CLASS in it }.orElse(false)
        if (!daemon || activity != GradleDaemonActivity.IDLE) return false
        return process.destroy() && exited(allowance)
    }

    private fun exited(allowance: Duration): Boolean =
        try {
            !process.onExit().get(allowance.toMillis(), TimeUnit.MILLISECONDS).isAlive
        } catch (_: TimeoutException) {
            false
        } catch (_: ExecutionException) {
            false
        }

    companion object {
        const val MAIN_CLASS = "org.gradle.launcher.daemon.bootstrap.GradleDaemon"
        private const val SERVER = """^\S+ \[INFO\] \[org\.gradle\.launcher\.daemon\.server\."""
        private val BUILD =
            Regex(
                SERVER +
                    """DefaultIncomingConnectionHandler\] Received command: Build\{id=[^,]+, currentDir=(.+)\}\.$"""
            )
        private val STATE = Regex(SERVER + """DaemonRegistryUpdater\] Marking the daemon as (busy|idle), .*$""")
        private val STATES = mapOf("busy" to GradleDaemonActivity.BUSY, "idle" to GradleDaemonActivity.IDLE)
        private val LOG = Regex("""^daemon-([1-9][0-9]{0,9})\.out\.log$""")

        /**
         * A log older than its process by more than this names an ended daemon, and another program has its PID now.
         */
        private val START_ACCURACY = Duration.ofMinutes(1)

        /**
         * The live daemons of [gradleHome], of every Gradle version and every project, in PID order. Each log is read
         * when the caller takes its daemon, because a daemon can start a build while the caller handles another one.
         */
        fun of(gradleHome: Path): Sequence<GradleDaemon> {
            val versions = gradleHome.resolve("daemon")
            if (!Files.isDirectory(versions, NOFOLLOW_LINKS)) return emptySequence()
            return directories(versions)
                .flatMap(::logs)
                .sortedBy { (_, process) -> process.pid() }
                .asSequence()
                .map { (log, process) -> read(log, process) }
        }

        private fun directories(parent: Path): List<Path> =
            Files.newDirectoryStream(parent).use { entries ->
                entries.filter { Files.isDirectory(it, NOFOLLOW_LINKS) }
            }

        private fun logs(directory: Path): List<Pair<Path, ProcessHandle>> =
            Files.newDirectoryStream(directory, "daemon-*.out.log").use { entries -> entries.flatMap(::running) }

        /** The log of an ended daemon stays, so most logs name no live process. */
        private fun running(log: Path): List<Pair<Path, ProcessHandle>> =
            LOG.findAll(log.fileName.toString())
                .flatMap { ProcessHandle.of(it.groupValues[1].toLong()).stream().toList() }
                .filter { it.isAlive && !reused(log, it) }
                .map { log to it }
                .toList()

        private fun reused(log: Path, process: ProcessHandle): Boolean {
            val written = Files.getLastModifiedTime(log, NOFOLLOW_LINKS).toInstant()
            return process.info().startInstant().map { it > written + START_ACCURACY }.orElse(false)
        }

        private fun read(log: Path, process: ProcessHandle): GradleDaemon {
            var build: GradleDaemonBuild = GradleDaemonBuild.None
            var activity = GradleDaemonActivity.UNRECORDED
            InputStreamReader(Files.newInputStream(log), Charsets.UTF_8).buffered().useLines { lines ->
                for (line in lines) {
                    BUILD.matchEntire(line)?.let { build = GradleDaemonBuild.Served(it.groupValues[1]) }
                    STATE.matchEntire(line)?.let { activity = STATES.getValue(it.groupValues[1]) }
                }
            }
            return GradleDaemon(process, build, activity)
        }
    }
}
