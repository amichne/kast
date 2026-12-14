package io.github.amichne.kast.cli.mcp

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.boundaryExit
import io.github.amichne.kast.cli.direct.DirectToolDocument
import io.github.amichne.kast.cli.direct.directSupportTools
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import io.github.amichne.kast.protocol.registry.OperationEffect
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.registry.SupportToolIdentity
import java.io.BufferedInputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class McpPendingReadTest {
    @Test
    fun `diagnostic preparation leaves ping and listing available`(@TempDir root: Path) =
        assertResponsive(root, PublicToolIdentity.CHECK_DIAGNOSTICS, "workspace")

    @Test
    fun `a bounded query leaves ping and listing available`(@TempDir root: Path) =
        assertResponsive(root, PublicToolIdentity.QUERY_SYMBOLS, "readRetained")

    @Test
    fun `health check preparation leaves ping and listing available`(@TempDir root: Path) {
        val health = directSupportTools().single { it.name == SupportToolIdentity.HEALTH_CHECK.toolName }
        assertResponsive(root, health, emptyMcpArguments)
    }

    @Test
    fun `pipelined bounded reads execute in order and both settle at EOF`(@TempDir root: Path) {
        val identity = PublicToolIdentity.CHECK_DIAGNOSTICS
        val arguments = PublicToolContract.examples(identity).examples.getValue("workspace").value.jsonObject
        val params = mcpWire.encodeToJsonElement(McpToolCall(identity.toolName, arguments))
        val requests =
            listOf(
                    McpRequest(id = JsonPrimitive(0), method = "initialize"),
                    McpRequest(id = JsonPrimitive(1), method = "tools/call", params = params),
                    McpRequest(id = JsonPrimitive(2), method = "tools/call", params = params),
                )
                .joinToString("\n", postfix = "\n") { mcpWire.encodeToString(McpRequest.serializer(), it) }
        val replies = Replies()
        val publishedBeforeCall = mutableListOf<Int>()
        val server =
            readServer(root, readTool(identity)) {
                publishedBeforeCall.add(replies.size)
                boundaryExit(CliBoundaryExitStatus.RUNTIME, "fixture-unavailable")
            }
        server.run(BufferedInputStream(requests.byteInputStream()), replies)
        assertEquals(listOf(1, 2), publishedBeforeCall)
        replies.next(0)
        replies.next(1)
        replies.next(2)
        assertEquals(0, replies.size)
    }

    private fun readTool(identity: PublicToolIdentity) =
        DirectToolDocument(
            identity.toolName,
            identity.description,
            PublicToolContract.parameters(identity),
            OperationEffect.INTELLIJ_READ,
        )

    private fun readServer(root: Path, tool: DirectToolDocument, read: (String) -> CliExit): KastMcpServer {
        Files.writeString(root.resolve("settings.gradle.kts"), "")
        return KastMcpServer(
            catalog = listOf(tool),
            queryCatalog = PublicToolCatalog.COMPLETE,
            invoke = { name, _ -> read(name) },
            root = { FilesystemCanonicalRootDiscovery.discover(root) },
            diagnostic = PrintStream(OutputStream.nullOutputStream()),
        )
    }

    private fun assertResponsive(root: Path, identity: PublicToolIdentity, example: String) {
        val arguments = PublicToolContract.examples(identity).examples.getValue(example).value.jsonObject
        assertResponsive(root, readTool(identity), arguments)
    }

    private fun assertResponsive(root: Path, tool: DirectToolDocument, arguments: JsonObject) {
        val input = PipedInputStream()
        val writer = PipedOutputStream(input)
        val replies = Replies()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = mutableListOf<String>()
        val server =
            readServer(root, tool) { name ->
                calls.add(name)
                entered.countDown()
                check(release.await(20, TimeUnit.SECONDS))
                boundaryExit(CliBoundaryExitStatus.RUNTIME, "fixture-unavailable")
            }
        Executors.newSingleThreadExecutor().use { executor ->
            val running = executor.submit { server.run(BufferedInputStream(input), replies) }
            try {
                writer.send(McpRequest(id = JsonPrimitive(0), method = "initialize"))
                replies.next(0)
                val params = mcpWire.encodeToJsonElement(McpToolCall(tool.name, arguments))
                writer.send(McpRequest(id = JsonPrimitive(1), method = "tools/call", params = params))
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                // A bounded call keeps its response even on a cancellation notification or input EOF.
                writer.send(
                    McpRequest(method = "notifications/cancelled", params = mcpWire.encodeToJsonElement(Cancel(1)))
                )
                writer.send(McpRequest(id = JsonPrimitive(2), method = "ping"))
                writer.send(McpRequest(id = JsonPrimitive(3), method = "tools/list"))
                replies.next(2)
                val listed = mcpWire.decodeFromJsonElement(McpToolList.serializer(), replies.next(3))
                assertTrue(listed.tools.any { it.name == tool.name })
                writer.close()
                release.countDown()
                running.get(5, TimeUnit.SECONDS)
                assertEquals(JsonPrimitive(true), replies.next(1).getValue("isError"))
                assertEquals(listOf(tool.name), calls)
                assertEquals(0, replies.size)
            } finally {
                release.countDown()
                writer.close()
                input.close()
            }
        }
    }

    @Serializable private data class Cancel(val requestId: Int)

    private fun PipedOutputStream.send(request: McpRequest) {
        write((mcpWire.encodeToString(McpRequest.serializer(), request) + "\n").toByteArray())
        flush()
    }

    private class Replies : PrintStream(OutputStream.nullOutputStream()) {
        private val queue = LinkedBlockingQueue<McpResponse>()
        val size
            get() = queue.size

        override fun println(line: String?) {
            queue.add(mcpWire.decodeFromString(McpResponse.serializer(), checkNotNull(line)))
        }

        fun next(id: Int): kotlinx.serialization.json.JsonObject {
            val reply = checkNotNull(queue.poll(5, TimeUnit.SECONDS)) { "No response for request $id" }
            assertEquals(JsonPrimitive(id), reply.id)
            return checkNotNull(reply.result).jsonObject
        }
    }
}
