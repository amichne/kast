package io.github.amichne.kast.coordinator

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal sealed interface DetachedServiceReport {
    data object Nothing : DetachedServiceReport

    data class Rejected(val failure: PersistentCoordinatorServiceFailure) : DetachedServiceReport
}

/** What one detached start added to the service log. Lines of an earlier start do not count. */
internal class DetachedServiceLog private constructor(private val log: Path, private val start: Long) {
    fun report(): DetachedServiceReport {
        val lines = added().substringBeforeLast('\n', "").lineSequence()
        val rejected = lines.mapNotNull(::rejection).lastOrNull() ?: return DetachedServiceReport.Nothing
        return DetachedServiceReport.Rejected(rejected.failure.serviceFailure())
    }

    private fun added(): String {
        if (Files.notExists(log, NOFOLLOW_LINKS)) return ""
        return FileChannel.open(log, READ, NOFOLLOW_LINKS).use { channel ->
            val bytes = ByteBuffer.allocate((channel.size() - start).coerceIn(0, MAXIMUM_ADDED_BYTES).toInt())
            channel.position(maxOf(start, channel.size() - MAXIMUM_ADDED_BYTES))
            while (bytes.hasRemaining() && channel.read(bytes) >= 0) Unit
            StandardCharsets.UTF_8.decode(bytes.flip()).toString()
        }
    }

    companion object {
        fun from(log: Path): DetachedServiceLog =
            DetachedServiceLog(log, if (Files.notExists(log, NOFOLLOW_LINKS)) 0 else Files.size(log))

        private const val MAXIMUM_ADDED_BYTES = 65_536L
    }
}

/** The log also holds the lines of the JVM and of the logger, so a line of another form is no report. */
private fun rejection(line: String): CoordinatorServerRejection? =
    if (!line.startsWith("{")) null
    else
        try {
            Json.decodeFromString<CoordinatorServerRejection>(line)
        } catch (_: SerializationException) {
            null
        }

internal fun CoordinatorServerFailure.serviceFailure(): PersistentCoordinatorServiceFailure =
    when (this) {
        CoordinatorServerFailure.UNAVAILABLE -> PersistentCoordinatorServiceFailure.UNAVAILABLE
        CoordinatorServerFailure.ARGUMENTS_REJECTED -> PersistentCoordinatorServiceFailure.ARGUMENTS_REJECTED
        CoordinatorServerFailure.CONFIGURATION_REJECTED -> PersistentCoordinatorServiceFailure.CONFIGURATION_REJECTED
        CoordinatorServerFailure.KAST_EXECUTABLE_REJECTED ->
            PersistentCoordinatorServiceFailure.KAST_EXECUTABLE_UNAVAILABLE
        CoordinatorServerFailure.USER_HOME_REJECTED -> PersistentCoordinatorServiceFailure.USER_HOME_REJECTED
        CoordinatorServerFailure.CODEX_EXECUTABLE_REJECTED ->
            PersistentCoordinatorServiceFailure.CODEX_EXECUTABLE_UNAVAILABLE
        CoordinatorServerFailure.CODEX_HOME_REJECTED -> PersistentCoordinatorServiceFailure.CODEX_HOME_REJECTED
        CoordinatorServerFailure.STATE_DIRECTORY_REJECTED ->
            PersistentCoordinatorServiceFailure.STATE_DIRECTORY_REJECTED
        CoordinatorServerFailure.PAYLOAD_LIMIT_EXCEEDED -> PersistentCoordinatorServiceFailure.PAYLOAD_LIMIT_EXCEEDED
        CoordinatorServerFailure.SOCKET_PATH_REJECTED -> PersistentCoordinatorServiceFailure.SOCKET_PATH_REJECTED
        CoordinatorServerFailure.PROVIDER_CONFIGURATION_REJECTED ->
            PersistentCoordinatorServiceFailure.PROVIDER_CONFIGURATION_REJECTED
        CoordinatorServerFailure.PROTOCOL_CONFIGURATION_REJECTED ->
            PersistentCoordinatorServiceFailure.PROTOCOL_CONFIGURATION_REJECTED
        CoordinatorServerFailure.KAST_QUALIFICATION_REJECTED ->
            PersistentCoordinatorServiceFailure.KAST_QUALIFICATION_REJECTED
        CoordinatorServerFailure.CATALOG_REJECTED -> PersistentCoordinatorServiceFailure.CATALOG_REJECTED
        CoordinatorServerFailure.CODEX_QUALIFICATION_REJECTED ->
            PersistentCoordinatorServiceFailure.CODEX_QUALIFICATION_REJECTED
        CoordinatorServerFailure.THREAD_STORE_REJECTED -> PersistentCoordinatorServiceFailure.THREAD_STORE_REJECTED
        CoordinatorServerFailure.UPSTREAM_REJECTED -> PersistentCoordinatorServiceFailure.UPSTREAM_REJECTED
        CoordinatorServerFailure.SERVER_REJECTED -> PersistentCoordinatorServiceFailure.SERVER_REJECTED
        CoordinatorServerFailure.READINESS_REJECTED -> PersistentCoordinatorServiceFailure.READINESS_REJECTED
        CoordinatorServerFailure.NATIVE_PROTOCOL_REJECTED ->
            PersistentCoordinatorServiceFailure.NATIVE_PROTOCOL_REJECTED
        CoordinatorServerFailure.DESKTOP_DISCOVERY_REJECTED ->
            PersistentCoordinatorServiceFailure.DESKTOP_DISCOVERY_REJECTED
        CoordinatorServerFailure.INTERRUPTED -> PersistentCoordinatorServiceFailure.INTERRUPTED
    }
