package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.registry.PUBLIC_TOOL_CONTRACT_VERSION
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * An agent command that the shipped recipe answers. Its JSON is part of the public contract, and the schema resource
 * `agent-commands.schema.json` states it: each report carries one completeness object and no reply type.
 */
@Serializable
internal enum class PublicAgentCommand(val id: String) {
    @SerialName("find") FIND("find"),
    @SerialName("callers") CALLERS("callers"),
    @SerialName("callees") CALLEES("callees"),
    @SerialName("uses") USES("uses"),
    @SerialName("implementations") IMPLEMENTATIONS("implementations"),
    @SerialName("walk") WALK("walk"),
    @SerialName("affected") AFFECTED("affected"),
    @SerialName("impact") IMPACT("impact"),
    @SerialName("check") CHECK("check");

    /** The definition of this command's JSON in the schema resource. */
    val definition: String
        get() = "${id}Output"

    companion object {
        fun parse(word: String): PublicAgentCommand? = entries.singleOrNull { it.id == word }
    }
}

/** `kast describe COMMAND --section output` for an agent command: the schema of the JSON that it prints. */
@Serializable
internal data class AgentDescribeDocument(
    val command: PublicAgentCommand,
    val content: JsonObject,
    @Required val section: PublicCliDescribeSection = PublicCliDescribeSection.OUTPUT,
    @Required val schema: String = "kast.cli.describe.v1",
    @Required @SerialName("public_contract_version") val publicContractVersion: Int = PUBLIC_TOOL_CONTRACT_VERSION,
)

/** The shipped schema of every agent command's JSON, read once from its resource. */
internal val agentCommandsSchema: JsonObject by lazy {
    val text =
        checkNotNull(PublicAgentCommand::class.java.getResource("/agent-commands.schema.json")) {
                "The control module ships agent-commands.schema.json"
            }
            .readText()
    Json.parseToJsonElement(text).jsonObject
}

/** The schema of [command]'s JSON: the shipped schema whose root refers to that command's definition. */
internal fun agentCommandSchema(command: PublicAgentCommand): JsonObject =
    JsonObject(agentCommandsSchema + ("\$ref" to JsonPrimitive("#/\$defs/${command.definition}")))

internal fun describeAgentCommand(command: PublicCliCommand.DescribeAgent): PublicPreparedOutput =
    PublicPreparedOutput(
        schemaDisplayJson.encodeToString(
            AgentDescribeDocument.serializer(),
            AgentDescribeDocument(command.command, agentCommandSchema(command.command)),
        ),
        PublicShellExit.COMPLETE,
    )
