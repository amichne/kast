package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.cli.InstalledHostedToolDocument
import io.github.amichne.kast.cli.mcp.healthInputSchema
import io.github.amichne.kast.protocol.registry.OperationEffect
import io.github.amichne.kast.protocol.registry.SupportToolHost
import io.github.amichne.kast.protocol.registry.SupportToolIdentity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Discovery metadata only. Each invocation uses its own packaged result contract. */
internal data class DirectToolDocument(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val effect: OperationEffect,
) {
    /** Semantic effect, independent of MCP preparation's editor-save and model-refresh effects. */
    val readOnly: Boolean
        get() =
            when (effect) {
                OperationEffect.NONE,
                OperationEffect.INTELLIJ_READ -> true
                OperationEffect.INTELLIJ_READ_AND_PERSISTENCE_WRITE,
                OperationEffect.INTELLIJ_WRITE,
                OperationEffect.FILESYSTEM_WRITE,
                OperationEffect.PERSISTENCE_WRITE,
                OperationEffect.WORKSPACE_MODEL_WRITE,
                OperationEffect.PROCESS_CONTROL -> false
            }
}

internal fun InstalledHostedToolDocument.directToolDocument(): DirectToolDocument {
    val effect = OperationEffect.entries.single { it.name.lowercase() == this.effect }
    val input = inputSchema as? JsonObject ?: error("Direct tool input schema must be an object")
    require(input["type"] == JsonPrimitive("object"))
    return DirectToolDocument(
        name,
        description,
        input,
        effect,
    )
}

internal fun directSupportTools(): List<DirectToolDocument> =
    SupportToolIdentity.entries
        .filter { SupportToolHost.MCP in it.hosts }
        .map { identity ->
            val input =
                when (identity) {
                    SupportToolIdentity.HEALTH_CHECK -> healthInputSchema()
                    SupportToolIdentity.WORKSPACE_LIFECYCLE -> error("Workspace lifecycle has no direct binding")
                }
            val objectInput = input as? JsonObject ?: error("Support tool input schema must be an object")
            require(objectInput["type"] == JsonPrimitive("object"))
            DirectToolDocument(
                identity.toolName,
                identity.description,
                objectInput,
                effect = OperationEffect.NONE,
            )
        }
