package io.github.amichne.kast.cli.mcp

import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.direct.selectDirectCatalog
import io.github.amichne.kast.cli.rpc.InvocationRecordKind
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.CanonicalAgentToolDefinitions
import java.io.BufferedInputStream
import java.nio.file.Path
import kotlinx.serialization.json.JsonPrimitive

/** The MCP client owns this stdio process. No app server or broker is started by this transport. */
object KastMcpMain {
    /** Exercise the registry and handshake codecs in memory, without an installed session, workspace or stdio. */
    internal fun trainArchive() {
        check(CanonicalAgentToolDefinitions.all.isNotEmpty())
        val request = McpRequest(id = JsonPrimitive(1), method = "initialize")
        val admitted = admitMcpRequest(mcpWire.encodeToString(McpRequest.serializer(), request))
        check(admitted is McpRequestAdmission.Call)
        val result = mcpWire.encodeToJsonElement(McpInitializeResult.serializer(), McpInitializeResult())
        encodeBoundedMcpResponse(McpResponse(admitted.id, result))
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val selected =
            when (val selection = selectDirectCatalog(args.toList())) {
                is Refinement.Refined -> selection.value
                is Refinement.Rejected -> return
            }
        if (selected.command.isNotEmpty()) return
        val directory = Path.of("").toAbsolutePath()
        val tools = KastDirectToolSession.installed(directory, System.getenv(), selected.catalog) ?: return
        val record = tools.beginInvocation(InvocationRecordKind.MCP_SESSION) ?: return
        record.use {
            KastMcpServer(
                    registration = tools.registration,
                    invoke = tools::invoke,
                    root = tools.root,
                    queryCatalog = tools.queryCatalog,
                )
                .run(BufferedInputStream(System.`in`), System.out)
        }
    }
}
