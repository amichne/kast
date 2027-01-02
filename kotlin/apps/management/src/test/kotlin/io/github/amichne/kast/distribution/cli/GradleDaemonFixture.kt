package io.github.amichne.kast.distribution.cli

import java.nio.file.Files
import java.nio.file.Path

/** A live process with the command of a Gradle daemon and the log that such a daemon writes. */
internal class GradleDaemonFixture(gradleHome: Path) : AutoCloseable {
    private val files = Files.createTempDirectory(gradleHome, "daemon-fixture-")
    private val last = files.resolve("last")
    private val process =
        ProcessBuilder("/bin/sh", "-c", ENDS, GradleDaemon.MAIN_CLASS, "$last", "${files.resolve("to")}")
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()
    val pid: Long = process.pid()
    val log: Path =
        Files.createDirectories(gradleHome.resolve("daemon/9.9.4")).resolve("daemon-$pid.out.log").also {
            Files.createFile(it)
        }
    val alive: Boolean
        get() = process.isAlive

    fun builds(directory: Path) =
        write(
            "[$SERVER.DefaultIncomingConnectionHandler] Received command: " +
                "Build{id=fc471e63-9ea0-48b4-8414-297ec7b57a47, currentDir=$directory}.",
            "[$SERVER.DaemonRegistryUpdater] Marking the daemon as busy, address: [c591f8d5 port:45067]",
        )

    /** The log of [other] gets its present text again when this process receives its signal. */
    fun writesAtItsEnd(other: GradleDaemonFixture) {
        Files.createSymbolicLink(files.resolve("to"), other.log)
        Files.copy(other.log, last)
    }

    fun finishes() = write("[$SERVER.DaemonRegistryUpdater] Marking the daemon as idle, address: [c591f8d5 port:45067]")

    fun write(vararg messages: String) {
        Files.writeString(
            log,
            Files.readString(log) + messages.joinToString("") { "2027-01-01T23:01:45.837+0000 [INFO] $it\n" },
        )
    }

    override fun close() {
        process.outputStream.close()
        val _ = process.waitFor()
    }

    private companion object {
        const val ENDS = """trap 'test ! -e "$1" || cat "$1" >> "$2"; exit 0' TERM; read -r line"""
        const val SERVER = "org.gradle.launcher.daemon.server"
    }
}
