package io.github.amichne.kast.coordinator

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.unixSocket
import io.ktor.client.request.url
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import java.io.IOException
import java.net.ConnectException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun interface CoordinatorSocketProbe {
    fun probe(path: Path): CoordinatorSocketReachability

    fun probeGeneration(path: Path, generation: UUID): CoordinatorSocketReachability = probe(path)
}

internal enum class CoordinatorSocketReachability {
    REACHABLE,
    UNREACHABLE,
    REJECTED,
}

internal fun interface CoordinatorSocketPathObserver {
    fun observe(path: Path): CoordinatorSocketPathObservation
}

/** Finite Unix socket-path evidence established without following symbolic links. */
internal sealed interface CoordinatorSocketPathObservation {
    /** The leaf or a parent is absent beneath an admitted canonical directory. */
    data object Absent : CoordinatorSocketPathObservation

    data object Socket : CoordinatorSocketPathObservation

    data object WrongType : CoordinatorSocketPathObservation

    data object Rejected : CoordinatorSocketPathObservation
}

internal object JdkCoordinatorSocketPathObserver : CoordinatorSocketPathObserver {
    override fun observe(path: Path): CoordinatorSocketPathObservation {
        if (!path.isAbsolute || path.normalize() != path) {
            return CoordinatorSocketPathObservation.Rejected
        }
        if (CoordinatorEndpointAliases.isReservedSocket(path)) {
            if (Files.notExists(path.parent, LinkOption.NOFOLLOW_LINKS)) return CoordinatorSocketPathObservation.Absent
            return when (val route = CoordinatorEndpointAliases.observe(path)) {
                is io.github.amichne.kast.kernel.Validation.Rejected -> CoordinatorSocketPathObservation.Rejected
                is io.github.amichne.kast.kernel.Validation.Validated ->
                    observe(route.value.physicalDirectory.resolve(path.fileName))
            }
        }
        val parent = path.parent ?: return CoordinatorSocketPathObservation.Rejected
        when (admitParent(parent)) {
            CoordinatorSocketParentAdmission.Absent -> return CoordinatorSocketPathObservation.Absent
            CoordinatorSocketParentAdmission.Rejected -> return CoordinatorSocketPathObservation.Rejected
            CoordinatorSocketParentAdmission.Admitted -> Unit
        }
        val mode =
            try {
                Files.getAttribute(path, UNIX_MODE_ATTRIBUTE, LinkOption.NOFOLLOW_LINKS) as? Int
                    ?: return CoordinatorSocketPathObservation.Rejected
            } catch (_: NoSuchFileException) {
                return CoordinatorSocketPathObservation.Absent
            } catch (_: IOException) {
                return CoordinatorSocketPathObservation.Rejected
            } catch (_: UnsupportedOperationException) {
                return CoordinatorSocketPathObservation.Rejected
            } catch (_: SecurityException) {
                return CoordinatorSocketPathObservation.Rejected
            }
        return if (mode and UNIX_FILE_TYPE_MASK == UNIX_SOCKET_FILE_TYPE) {
            CoordinatorSocketPathObservation.Socket
        } else {
            CoordinatorSocketPathObservation.WrongType
        }
    }

    private fun admitParent(parent: Path): CoordinatorSocketParentAdmission {
        var candidate = parent
        var observation = CoordinatorSocketParentAdmission.Admitted
        while (true) {
            try {
                return if (
                    candidate.toRealPath() == candidate && Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)
                )
                    observation
                else CoordinatorSocketParentAdmission.Rejected
            } catch (_: NoSuchFileException) {
                if (Files.isSymbolicLink(candidate)) return CoordinatorSocketParentAdmission.Rejected
                candidate = candidate.parent ?: return CoordinatorSocketParentAdmission.Rejected
                observation = CoordinatorSocketParentAdmission.Absent
            } catch (_: IOException) {
                return CoordinatorSocketParentAdmission.Rejected
            } catch (_: SecurityException) {
                return CoordinatorSocketParentAdmission.Rejected
            }
        }
    }

    private const val UNIX_MODE_ATTRIBUTE = "unix:mode"
    private const val UNIX_FILE_TYPE_MASK = 0xF000
    private const val UNIX_SOCKET_FILE_TYPE = 0xC000
}

private enum class CoordinatorSocketParentAdmission {
    Admitted,
    Absent,
    Rejected,
}

internal object JdkCoordinatorSocketProbe : CoordinatorSocketProbe {
    private val pathObserver: CoordinatorSocketPathObserver = JdkCoordinatorSocketPathObserver

    override fun probe(path: Path): CoordinatorSocketReachability = observe(path, null)

    override fun probeGeneration(path: Path, generation: UUID): CoordinatorSocketReachability =
        observe(path, generation)

    private fun observe(path: Path, expectedGeneration: UUID?): CoordinatorSocketReachability {
        when (pathObserver.observe(path)) {
            CoordinatorSocketPathObservation.Absent -> return CoordinatorSocketReachability.UNREACHABLE
            CoordinatorSocketPathObservation.WrongType,
            CoordinatorSocketPathObservation.Rejected -> return CoordinatorSocketReachability.REJECTED
            CoordinatorSocketPathObservation.Socket -> Unit
        }
        val route =
            when (val admitted = io.github.amichne.kast.coordinator.runtime.CoordinatorSocketPath.observe(path)) {
                is io.github.amichne.kast.kernel.Validation.Rejected -> return CoordinatorSocketReachability.REJECTED
                is io.github.amichne.kast.kernel.Validation.Validated -> admitted.value
            }
        if (route.revalidate() is io.github.amichne.kast.kernel.Validation.Rejected)
            return CoordinatorSocketReachability.REJECTED
        return try {
            val result = runBlocking(Dispatchers.IO) { exchangeStatus(route.path, expectedGeneration) }
            if (route.revalidate() is io.github.amichne.kast.kernel.Validation.Rejected)
                CoordinatorSocketReachability.REJECTED
            else result
        } catch (failure: Exception) {
            if (failure.hasCause<ConnectException>()) {
                CoordinatorSocketReachability.UNREACHABLE
            } else {
                when (pathObserver.observe(path)) {
                    CoordinatorSocketPathObservation.Absent -> CoordinatorSocketReachability.UNREACHABLE
                    CoordinatorSocketPathObservation.Socket,
                    CoordinatorSocketPathObservation.WrongType,
                    CoordinatorSocketPathObservation.Rejected -> CoordinatorSocketReachability.REJECTED
                }
            }
        }
    }

    private suspend fun exchangeStatus(path: Path, expectedGeneration: UUID?): CoordinatorSocketReachability {
        val client =
            HttpClient(CIO) {
                install(WebSockets) { maxFrameSize = CoordinatorStatusProtocol.maximumMessageBytes.toLong() }
            }
        return try {
            withTimeoutOrNull(READINESS_EXCHANGE_TIMEOUT_MILLIS) {
                val session = client.webSocketSession {
                    url("ws://localhost/kast-runtime")
                    unixSocket(path.toString())
                }
                try {
                    session.send("""{"action":"STATUS","root":""}""")
                    val frame = session.incoming.receiveCatching().getOrNull()
                    val message =
                        (frame as? Frame.Text)?.readText()
                            ?: return@withTimeoutOrNull CoordinatorSocketReachability.REJECTED
                    val document =
                        parseObject(message) ?: return@withTimeoutOrNull CoordinatorSocketReachability.REJECTED
                    val generation = (document["serviceGeneration"] as? JsonPrimitive)?.contentOrNull
                    val epoch = (document["stateEpoch"] as? JsonPrimitive)?.contentOrNull
                    val installation = (document["installationId"] as? JsonPrimitive)?.contentOrNull
                    val admitted =
                        document["status"] == JsonPrimitive("READY") &&
                            document["failure"] == null &&
                            installation?.matches(Regex("sha256:[a-f0-9]{64}")) == true &&
                            canonicalUuid(generation) &&
                            canonicalUuid(epoch) &&
                            (expectedGeneration == null || generation == expectedGeneration.toString())
                    if (admitted) CoordinatorSocketReachability.REACHABLE else CoordinatorSocketReachability.REJECTED
                } finally {
                    session.close()
                }
            } ?: CoordinatorSocketReachability.REJECTED
        } finally {
            client.close()
        }
    }

    private fun parseObject(message: String): JsonObject? =
        try {
            Json.parseToJsonElement(message) as? JsonObject
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private inline fun <reified Failure : Throwable> Throwable.hasCause(): Boolean =
        generateSequence(this) { current -> current.cause }.any { current -> current is Failure }

    private fun canonicalUuid(raw: String?): Boolean =
        try {
            raw != null && UUID.fromString(raw).toString() == raw
        } catch (_: IllegalArgumentException) {
            false
        }

    private val READINESS_EXCHANGE_TIMEOUT_MILLIS = CoordinatorOperationalLimits.readinessExchange.value
}
