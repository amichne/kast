package io.github.amichne.kast.coordinator.runtime

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.unixSocket
import io.ktor.client.request.url
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun connectCodexUnixWebSocket(
    socket: Path,
    maximumMessageBytes: Int,
    timeoutMillis: Long,
    route: CoordinatorControlRoute = CoordinatorControlRoute.CODEX,
): CoordinatorUpstreamConnectionAdmission {
    val client =
        HttpClient(CIO) {
            install(WebSockets) { maxFrameSize = maximumMessageBytes.toLong() }
        }
    return try {
        val session =
            withTimeoutOrNull(timeoutMillis) {
                client.webSocketSession {
                    url("ws://localhost${route.path}")
                    unixSocket(socket.toString())
                }
            } ?: return CoordinatorUpstreamConnectionAdmission.Rejected.also { client.close() }
        CoordinatorUpstreamConnectionAdmission.Connected(
            KtorCodexUpstreamConnection(client, session, maximumMessageBytes)
        )
    } catch (cancelled: CancellationException) {
        client.close()
        throw cancelled
    } catch (_: Exception) {
        client.close()
        CoordinatorUpstreamConnectionAdmission.Rejected
    }
}

private class KtorCodexUpstreamConnection(
    private val client: HttpClient,
    private val session: DefaultClientWebSocketSession,
    private val maximumMessageBytes: Int,
) : CoordinatorUpstreamConnection {
    private val closed = AtomicBoolean(false)

    override suspend fun send(message: String): CoordinatorUpstreamSend =
        try {
            if (message.toByteArray(Charsets.UTF_8).size > maximumMessageBytes) {
                CoordinatorUpstreamSend.REJECTED
            } else {
                session.send(message)
                CoordinatorUpstreamSend.SENT
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            CoordinatorUpstreamSend.REJECTED
        }

    override suspend fun receive(): CoordinatorUpstreamFrame =
        try {
            when (val frame = session.incoming.receiveCatching().getOrNull()) {
                is Frame.Text -> {
                    val message = frame.readText()
                    if (message.toByteArray(Charsets.UTF_8).size <= maximumMessageBytes) {
                        CoordinatorUpstreamFrame.Text(message)
                    } else {
                        CoordinatorUpstreamFrame.Rejected
                    }
                }
                null,
                is Frame.Close -> CoordinatorUpstreamFrame.Closed
                is Frame.Binary,
                is Frame.Ping,
                is Frame.Pong -> CoordinatorUpstreamFrame.Rejected
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            CoordinatorUpstreamFrame.Rejected
        }

    override suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            session.close()
        } finally {
            client.close()
        }
    }
}
