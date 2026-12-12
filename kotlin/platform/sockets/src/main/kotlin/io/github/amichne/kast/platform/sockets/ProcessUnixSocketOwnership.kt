package io.github.amichne.kast.platform.sockets

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** A successful connection proves reachability. Require the launched process to hold the socket. */
internal object ProcessUnixSocketOwnership {
    internal fun matchesOwnerRecords(pid: Long, target: Path, lines: List<String>): Boolean =
        lines.firstOrNull() == "p$pid" &&
            lines.none { it.startsWith("p") && it != "p$pid" } &&
            lines.any { it == "n$target" || it == "n$target type=STREAM" }

    fun holds(pid: Long, target: Path, timeoutMillis: Long): Boolean {
        if (pid <= 0 || timeoutMillis <= 0) return false
        val lsof =
            listOf("/usr/sbin/lsof", "/usr/bin/lsof").firstOrNull { Files.isExecutable(Path.of(it)) } ?: return false
        var probe: Process? = null
        try {
            probe =
                ProcessBuilder(lsof, "-nP", "-a", "-p", pid.toString(), "-U", "-F", "pfn", target.toString())
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            if (!probe.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                return false
            }
            if (probe.exitValue() != 0) return false
            val lines = probe.inputStream.bufferedReader().use { it.readLines() }
            return matchesOwnerRecords(pid, target, lines)
        } catch (_: IOException) {
            return false
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        } catch (_: SecurityException) {
            return false
        } finally {
            if (probe?.isAlive == true) probe.destroyForcibly()
        }
    }
}
