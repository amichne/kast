package io.github.amichne.kast.appserver

import io.github.amichne.kast.distribution.managed.ManagedInstallationOwnedTree
import io.github.amichne.kast.distribution.managed.ManagedInstallationOwnedTreeAdmission
import io.github.amichne.kast.distribution.managed.ManagedInstallationOwnedTreeDeletion
import io.github.amichne.kast.distribution.managed.ManagedInstallationTreeKind
import io.github.amichne.kast.kernel.Refinement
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
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun interface BrokerSocketProbe {
    fun probe(path: Path): BrokerSocketReachability

    fun probeGeneration(path: Path, generation: UUID): BrokerSocketReachability = probe(path)
}

internal enum class BrokerSocketReachability {
    REACHABLE,
    UNREACHABLE,
    REJECTED,
}

internal fun interface BrokerSocketPathObserver {
    fun observe(path: Path): BrokerSocketPathObservation
}

/** Finite Unix socket-path evidence established without following symbolic links. */
internal sealed interface BrokerSocketPathObservation {
    /** The leaf or a parent is absent beneath an admitted canonical directory. */
    data object Absent : BrokerSocketPathObservation

    data object Socket : BrokerSocketPathObservation

    data object WrongType : BrokerSocketPathObservation

    data object Rejected : BrokerSocketPathObservation
}

internal object JdkBrokerSocketPathObserver : BrokerSocketPathObserver {
    override fun observe(path: Path): BrokerSocketPathObservation {
        if (!path.isAbsolute || path.normalize() != path) {
            return BrokerSocketPathObservation.Rejected
        }
        if (BrokerEndpointAliases.isReservedSocket(path)) {
            if (Files.notExists(path.parent, LinkOption.NOFOLLOW_LINKS)) return BrokerSocketPathObservation.Absent
            return when (val route = BrokerEndpointAliases.observe(path)) {
                is io.github.amichne.kast.kernel.Validation.Rejected -> BrokerSocketPathObservation.Rejected
                is io.github.amichne.kast.kernel.Validation.Validated ->
                    observe(route.value.physicalDirectory.resolve(path.fileName))
            }
        }
        val parent = path.parent ?: return BrokerSocketPathObservation.Rejected
        when (admitParent(parent)) {
            BrokerSocketParentAdmission.Absent -> return BrokerSocketPathObservation.Absent
            BrokerSocketParentAdmission.Rejected -> return BrokerSocketPathObservation.Rejected
            BrokerSocketParentAdmission.Admitted -> Unit
        }
        val mode =
            try {
                Files.getAttribute(path, UNIX_MODE_ATTRIBUTE, LinkOption.NOFOLLOW_LINKS) as? Int
                    ?: return BrokerSocketPathObservation.Rejected
            } catch (_: NoSuchFileException) {
                return BrokerSocketPathObservation.Absent
            } catch (_: IOException) {
                return BrokerSocketPathObservation.Rejected
            } catch (_: UnsupportedOperationException) {
                return BrokerSocketPathObservation.Rejected
            } catch (_: SecurityException) {
                return BrokerSocketPathObservation.Rejected
            }
        return if (mode and UNIX_FILE_TYPE_MASK == UNIX_SOCKET_FILE_TYPE) {
            BrokerSocketPathObservation.Socket
        } else {
            BrokerSocketPathObservation.WrongType
        }
    }

    private fun admitParent(parent: Path): BrokerSocketParentAdmission {
        var candidate = parent
        var observation = BrokerSocketParentAdmission.Admitted
        while (true) {
            try {
                return if (
                    candidate.toRealPath() == candidate && Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)
                )
                    observation
                else BrokerSocketParentAdmission.Rejected
            } catch (_: NoSuchFileException) {
                if (Files.isSymbolicLink(candidate)) return BrokerSocketParentAdmission.Rejected
                candidate = candidate.parent ?: return BrokerSocketParentAdmission.Rejected
                observation = BrokerSocketParentAdmission.Absent
            } catch (_: IOException) {
                return BrokerSocketParentAdmission.Rejected
            } catch (_: SecurityException) {
                return BrokerSocketParentAdmission.Rejected
            }
        }
    }

    private const val UNIX_MODE_ATTRIBUTE = "unix:mode"
    private const val UNIX_FILE_TYPE_MASK = 0xF000
    private const val UNIX_SOCKET_FILE_TYPE = 0xC000
}

private enum class BrokerSocketParentAdmission {
    Admitted,
    Absent,
    Rejected,
}

internal object JdkBrokerSocketProbe : BrokerSocketProbe {
    private val pathObserver: BrokerSocketPathObserver = JdkBrokerSocketPathObserver

    override fun probe(path: Path): BrokerSocketReachability = observe(path, null)

    override fun probeGeneration(path: Path, generation: UUID): BrokerSocketReachability = observe(path, generation)

    private fun observe(path: Path, expectedGeneration: UUID?): BrokerSocketReachability {
        when (pathObserver.observe(path)) {
            BrokerSocketPathObservation.Absent -> return BrokerSocketReachability.UNREACHABLE
            BrokerSocketPathObservation.WrongType,
            BrokerSocketPathObservation.Rejected -> return BrokerSocketReachability.REJECTED
            BrokerSocketPathObservation.Socket -> Unit
        }
        val route =
            when (val admitted = io.github.amichne.kast.appserver.runtime.BrokerSocketPath.observe(path)) {
                is io.github.amichne.kast.kernel.Validation.Rejected -> return BrokerSocketReachability.REJECTED
                is io.github.amichne.kast.kernel.Validation.Validated -> admitted.value
            }
        if (route.revalidate() is io.github.amichne.kast.kernel.Validation.Rejected)
            return BrokerSocketReachability.REJECTED
        return try {
            val result = runBlocking(Dispatchers.IO) { exchangeStatus(route.path, expectedGeneration) }
            if (route.revalidate() is io.github.amichne.kast.kernel.Validation.Rejected)
                BrokerSocketReachability.REJECTED
            else result
        } catch (failure: Exception) {
            if (failure.hasCause<ConnectException>()) {
                BrokerSocketReachability.UNREACHABLE
            } else {
                when (pathObserver.observe(path)) {
                    BrokerSocketPathObservation.Absent -> BrokerSocketReachability.UNREACHABLE
                    BrokerSocketPathObservation.Socket,
                    BrokerSocketPathObservation.WrongType,
                    BrokerSocketPathObservation.Rejected -> BrokerSocketReachability.REJECTED
                }
            }
        }
    }

    private suspend fun exchangeStatus(path: Path, expectedGeneration: UUID?): BrokerSocketReachability {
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
                        (frame as? Frame.Text)?.readText() ?: return@withTimeoutOrNull BrokerSocketReachability.REJECTED
                    val document = parseObject(message) ?: return@withTimeoutOrNull BrokerSocketReachability.REJECTED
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
                    if (admitted) BrokerSocketReachability.REACHABLE else BrokerSocketReachability.REJECTED
                } finally {
                    session.close()
                }
            } ?: BrokerSocketReachability.REJECTED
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

    private val READINESS_EXCHANGE_TIMEOUT_MILLIS = BrokerOperationalLimits.readinessExchange.value
}
