package io.github.amichne.kast.platform.process

import io.github.amichne.kast.platform.filesystem.HostProcessMarker
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.time.Instant

/** Compares the process number in the IDE's marker with the processes of this machine. It changes nothing. */
internal fun observeHostMarker(
    profile: Path,
    processes: Path = profile.fileSystem.getPath("/proc"),
): HostProcessMarker {
    val marker = HostProcessMarker.path(profile)
    return try {
        if (Files.notExists(marker, NOFOLLOW_LINKS)) return HostProcessMarker.ABSENT
        if (!Files.isRegularFile(marker, NOFOLLOW_LINKS)) return HostProcessMarker.UNREADABLE
        val writtenAt = Files.getLastModifiedTime(marker, NOFOLLOW_LINKS).toInstant()
        val text = Files.newInputStream(marker, NOFOLLOW_LINKS).use { it.readNBytes(MAXIMUM_PID_BYTES + 1) }
        val pid = text.decodeToString().takeIf(decimalPid::matches)?.toLong() ?: return HostProcessMarker.UNREADABLE
        when (MarkedProcess.observe(pid, processes).relationTo(writtenAt)) {
            MarkerWriter.POSSIBLE -> HostProcessMarker.POSSIBLE_WRITER
            MarkerWriter.EXITED -> HostProcessMarker.EXITED_WRITER
        }
    } catch (_: IOException) {
        HostProcessMarker.UNREADABLE
    } catch (_: SecurityException) {
        HostProcessMarker.UNREADABLE
    }
}

private enum class MarkerWriter {
    EXITED,
    POSSIBLE,
}

private sealed interface MarkedProcess {
    data object Absent : MarkedProcess

    /** An exited process that no parent reaped. A container's first process may never reap it. */
    data object Unreaped : MarkedProcess

    data class Running(val startedAt: Instant) : MarkedProcess

    data object Unobservable : MarkedProcess

    /** IntelliJ writes the marker after its process starts, so a process that started later cannot be the writer. */
    fun relationTo(writtenAt: Instant): MarkerWriter =
        when (this) {
            Absent,
            Unreaped -> MarkerWriter.EXITED
            is Running -> if (startedAt > writtenAt) MarkerWriter.EXITED else MarkerWriter.POSSIBLE
            Unobservable -> MarkerWriter.POSSIBLE
        }

    companion object {
        /** On Linux, [ProcessHandle] also finds a thread by its number, as IntelliJ's own check does. */
        fun observe(pid: Long, processes: Path): MarkedProcess {
            val process = ProcessHandle.of(pid).orElse(null) ?: return Absent
            if (awaitsReaping(processes.resolve("$pid/stat"))) return Unreaped
            return process.info().startInstant().map<MarkedProcess>(::Running).orElse(Unobservable)
        }

        /** The state follows the parenthesized command, which can contain parentheses. Only Linux has this file. */
        private fun awaitsReaping(stat: Path): Boolean =
            try {
                Files.readString(stat, Charsets.ISO_8859_1).substringAfterLast(") ", "").startsWith("Z")
            } catch (_: IOException) {
                false
            }
    }
}

private const val MAXIMUM_PID_BYTES = 10
private val decimalPid = Regex("[1-9][0-9]{0,9}")
