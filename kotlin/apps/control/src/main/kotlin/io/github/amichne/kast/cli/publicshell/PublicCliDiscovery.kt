package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.managedRejectionSerializers
import io.github.amichne.kast.cli.effects.DeclaredEffectSetSchemas
import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.cli.installedSemanticResultSchema
import io.github.amichne.kast.cli.projection.CliBoundaryDocuments
import io.github.amichne.kast.cli.queryPlanOutputSchema
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.coordinator.query.PublicToolExample
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.registry.PUBLIC_TOOL_CONTRACT_VERSION
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Each content branch has one serializer. No execution session participates in discovery. */
internal sealed interface PublicCliDescriptor {
    data class Inventory(val value: DescribeDocument<List<PublicCliInventoryEntry>>) : PublicCliDescriptor

    data class Summary(val value: DescribeDocument<PublicCliCommandDescriptor>) : PublicCliDescriptor

    data class Schema(val value: DescribeDocument<JsonObject>) : PublicCliDescriptor

    data class SchemaPage(val value: DescribeDocument<PublicSchemaPageReply>) : PublicCliDescriptor

    data class Examples(val value: DescribeDocument<List<PublicToolExample>>) : PublicCliDescriptor
}

@Serializable
internal data class DescribeDocument<Content>(
    val section: PublicCliDescribeSection,
    val content: Content,
    val command: PublicCliCommandId? = null,
    @Required val schema: String = "kast.cli.describe.v1",
    @Required @SerialName("public_contract_version") val publicContractVersion: Int = PUBLIC_TOOL_CONTRACT_VERSION,
)

/** One command of `kast describe` without a command: what it is for. [details] lists its flags and schemas. */
@Serializable
internal data class PublicCliInventoryEntry(
    val command: PublicCliCommandId,
    val argv: List<String>,
    val effect: PublicCliEffect,
    @SerialName("input_modes") val inputModes: List<PublicCliInputMode>,
    val description: String,
    /** The command that prints the flags, schemas and projection of this one. */
    val details: List<String>,
)

@Serializable
internal data class PublicCliCommandDescriptor(
    val command: PublicCliCommandId,
    val argv: List<String>,
    val effect: PublicCliEffect,
    @SerialName("input_modes") val inputModes: List<PublicCliInputMode>,
    val flags: List<PublicCliFlagDescriptor>,
    @SerialName("input_schema") val inputSchema: String,
    @SerialName("output_schema") val outputSchema: String,
    val projection: PublicCliProjectionContract,
    val description: String,
)

@Serializable
internal enum class PublicCliEffect {
    NONE,
    READ,
    /** The command changes workspace source: a controlled edit. */
    WRITE,
}

@Serializable
internal enum class PublicCliInputMode {
    FLAGS,
    FILE,
    STDIN,
}

internal fun describePublicCli(command: PublicCliCommand.Describe): PublicCliDescriptor {
    val selected = command.command
    if (command.selection != null) return describeSchemaPage(command)
    return when (command.section) {
        PublicCliDescribeSection.INVENTORY ->
            PublicCliDescriptor.Inventory(
                DescribeDocument(
                    command.section,
                    PublicCliCommandId.entries.map(::inventoryEntry),
                )
            )
        PublicCliDescribeSection.SUMMARY ->
            PublicCliDescriptor.Summary(
                DescribeDocument(
                    command.section,
                    commandDescriptor(requireNotNull(selected)),
                    selected,
                )
            )
        PublicCliDescribeSection.INPUT ->
            PublicCliDescriptor.Schema(
                DescribeDocument(
                    command.section,
                    inputSchema(requireNotNull(selected)),
                    selected,
                )
            )
        PublicCliDescribeSection.OUTPUT ->
            PublicCliDescriptor.Schema(
                DescribeDocument(command.section, outputSchema(requireNotNull(selected)), selected)
            )
        PublicCliDescribeSection.EXAMPLES ->
            PublicCliDescriptor.Examples(
                DescribeDocument(
                    command.section,
                    examples(requireNotNull(selected)),
                    selected,
                )
            )
    }
}

private fun describeSchemaPage(command: PublicCliCommand.Describe): PublicCliDescriptor.SchemaPage {
    val selected = requireNotNull(command.command)
    val schema =
        when (command.section) {
            PublicCliDescribeSection.INPUT -> inputSchema(selected)
            PublicCliDescribeSection.OUTPUT -> outputSchema(selected)
            else -> error("Schema selection requires input or output")
        }
    return PublicCliDescriptor.SchemaPage(browsePublicSchema(schema, command))
}

internal fun encodePublicCliDescriptor(descriptor: PublicCliDescriptor): String =
    when (descriptor) {
        is PublicCliDescriptor.Inventory -> discoveryJson.encodeToString(descriptor.value)
        is PublicCliDescriptor.Summary -> discoveryJson.encodeToString(descriptor.value)
        is PublicCliDescriptor.Schema -> schemaDisplayJson.encodeToString(descriptor.value)
        is PublicCliDescriptor.SchemaPage -> schemaDisplayJson.encodeToString(descriptor.value)
        is PublicCliDescriptor.Examples -> discoveryJson.encodeToString(descriptor.value)
    }

private fun inventoryEntry(command: PublicCliCommandId) =
    PublicCliInventoryEntry(
        command,
        listOf("kast") + command.argv,
        effect(command),
        inputModes(command),
        publicCliDescription(command),
        listOf("kast", "describe", command.id),
    )

private fun effect(command: PublicCliCommandId): PublicCliEffect =
    when (command) {
        PublicCliCommandId.QUERY_PLAN,
        PublicCliCommandId.DESCRIBE -> PublicCliEffect.NONE
        PublicCliCommandId.EDIT_ADD_DECLARATION,
        PublicCliCommandId.EDIT_REPLACE_BODY -> PublicCliEffect.WRITE
        PublicCliCommandId.QUERY,
        PublicCliCommandId.RESULT_READ,
        PublicCliCommandId.RESULT_RESUME,
        PublicCliCommandId.SOURCE_READ,
        PublicCliCommandId.DIAGNOSTIC_CHECK,
        PublicCliCommandId.DECLARED_EFFECTS_CHECK,
        PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT -> PublicCliEffect.READ
    }

private fun inputModes(command: PublicCliCommandId): List<PublicCliInputMode> =
    when (command) {
        PublicCliCommandId.QUERY,
        PublicCliCommandId.QUERY_PLAN,
        PublicCliCommandId.DIAGNOSTIC_CHECK -> PublicCliInputMode.entries
        PublicCliCommandId.EDIT_ADD_DECLARATION,
        PublicCliCommandId.EDIT_REPLACE_BODY,
        PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT -> listOf(PublicCliInputMode.FILE, PublicCliInputMode.STDIN)
        PublicCliCommandId.RESULT_READ,
        PublicCliCommandId.RESULT_RESUME,
        PublicCliCommandId.SOURCE_READ,
        PublicCliCommandId.DECLARED_EFFECTS_CHECK,
        PublicCliCommandId.DESCRIBE -> listOf(PublicCliInputMode.FLAGS)
    }

private fun commandDescriptor(command: PublicCliCommandId): PublicCliCommandDescriptor {
    val input = PublicToolContract.parameters(command.toolIdentity())
    return PublicCliCommandDescriptor(
        command,
        listOf("kast") + command.argv,
        effect(command),
        inputModes(command),
        flagsFor(command).map { flag -> flagDescriptor(flag, input, command) },
        "kast.cli.${command.id}.input.v1",
        when (command) {
            PublicCliCommandId.QUERY_PLAN -> "kast.query.plan.v2"
            PublicCliCommandId.DESCRIBE -> "kast.cli.describe.v1"
            else -> "kast.cli.query.reply.v1"
        },
        PublicCliProjectionContract(generatedRequestSchema(PublicJqRejection.serializer())),
        publicCliDescription(command),
    )
}

private fun inputSchema(command: PublicCliCommandId): JsonObject =
    when (command) {
        PublicCliCommandId.DESCRIBE -> generatedRequestSchema(DescribeInput.serializer())
        PublicCliCommandId.QUERY -> PublicToolContract.parameters(PublicToolIdentity.QUERY_SYMBOLS)
        PublicCliCommandId.QUERY_PLAN -> actionInputSchema("RUN")
        PublicCliCommandId.RESULT_READ -> actionInputSchema("READ_RESULT")
        PublicCliCommandId.RESULT_RESUME -> actionInputSchema("RESUME")
        PublicCliCommandId.SOURCE_READ -> actionInputSchema("READ_SOURCE")
        PublicCliCommandId.DIAGNOSTIC_CHECK -> PublicToolContract.parameters(PublicToolIdentity.CHECK_DIAGNOSTICS)
        PublicCliCommandId.DECLARED_EFFECTS_CHECK -> generatedRequestSchema(DeclaredEffectsCheckInput.serializer())
        PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT -> generatedRequestSchema(CallReplacementPlanRequest.serializer())
        PublicCliCommandId.EDIT_ADD_DECLARATION,
        PublicCliCommandId.EDIT_REPLACE_BODY -> PublicToolContract.parameters(command.toolIdentity())
    }

private fun actionInputSchema(action: String): JsonObject {
    val input = PublicToolContract.parameters(PublicToolIdentity.QUERY_SYMBOLS)
    val tag = ReplyTypeSchema(ReplyTypeProperty(SchemaTag(listOf(action))))
    val constraint = discoveryJson.encodeToJsonElement(ActionInputConstraint(ActionInputProperties(tag))).jsonObject
    return discoveryJson
        .encodeToJsonElement(PublicCliReplySchema(listOf(input, constraint), input["\$defs"] as? JsonObject))
        .jsonObject
}

private fun outputSchema(command: PublicCliCommandId): JsonObject =
    when (command) {
        PublicCliCommandId.QUERY_PLAN -> queryPlanOutputSchema()
        PublicCliCommandId.DESCRIBE ->
            discoveryJson
                .encodeToJsonElement(
                    SchemaUnion(
                        listOf(
                            generatedRequestSchema(
                                DescribeDocument.serializer(PublicCliCommandDescriptor.serializer())
                            ),
                            generatedRequestSchema(
                                DescribeDocument.serializer(ListSerializer(PublicCliInventoryEntry.serializer()))
                            ),
                            generatedRequestSchema(DescribeDocument.serializer(JsonObject.serializer())),
                            generatedRequestSchema(DescribeDocument.serializer(PublicSchemaPageReply.serializer())),
                            generatedRequestSchema(
                                DescribeDocument.serializer(ListSerializer(PublicToolExample.serializer()))
                            ),
                            generatedRequestSchema(AgentDescribeDocument.serializer()),
                        )
                    )
                )
                .jsonObject
        PublicCliCommandId.DECLARED_EFFECTS_CHECK ->
            semanticReplySchema(installedSemanticResultSchema(CanonicalOperation.DECLARED_EFFECTS_CHECK))
        PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT ->
            semanticReplySchema(installedSemanticResultSchema(CanonicalOperation.CALL_REPLACEMENT_PLAN))
        PublicCliCommandId.QUERY,
        PublicCliCommandId.RESULT_READ,
        PublicCliCommandId.RESULT_RESUME,
        PublicCliCommandId.SOURCE_READ,
        PublicCliCommandId.DIAGNOSTIC_CHECK,
        PublicCliCommandId.EDIT_ADD_DECLARATION,
        PublicCliCommandId.EDIT_REPLACE_BODY ->
            semanticReplySchema(ToolResults.semanticSchemaFor(command.toolIdentity()))
    }

internal fun semanticReplySchema(semantic: JsonObject): JsonObject {
    val variants =
        listOf("COMPLETE", "PARTIAL", "REJECTED_DOCUMENT").map { outcome ->
            val payload =
                if (outcome == "REJECTED_DOCUMENT")
                    discoveryJson
                        .encodeToJsonElement(
                            SchemaUnion(
                                listOf(semantic, generatedRequestSchema(CliBoundaryDocuments.boundarySerializer)) +
                                    managedRejectionSerializers.map(::generatedRequestSchema)
                            )
                        )
                        .jsonObject
                else semantic
            discoveryJson
                .encodeToJsonElement(ReplyDocumentSchema(ReplyDocumentProperties(SchemaTag(listOf(outcome)), payload)))
                .jsonObject
        } +
            discoveryJson
                .encodeToJsonElement(ReplyTypeSchema(ReplyTypeProperty(SchemaTag(listOf("REJECTED")))))
                .jsonObject
    return discoveryJson
        .encodeToJsonElement(
            PublicCliReplySchema(
                listOf(
                    generatedRequestSchema(ToolRpcReply.serializer()),
                    discoveryJson.encodeToJsonElement(SchemaUnion(variants)).jsonObject,
                ),
                semantic["\$defs"] as? JsonObject,
            )
        )
        .jsonObject
}

private fun examples(command: PublicCliCommandId): List<PublicToolExample> {
    val action =
        when (command) {
            PublicCliCommandId.QUERY -> null
            PublicCliCommandId.QUERY_PLAN -> "RUN"
            PublicCliCommandId.RESULT_READ -> "READ_RESULT"
            PublicCliCommandId.RESULT_RESUME -> "RESUME"
            PublicCliCommandId.SOURCE_READ -> "READ_SOURCE"
            PublicCliCommandId.DIAGNOSTIC_CHECK,
            PublicCliCommandId.EDIT_ADD_DECLARATION,
            PublicCliCommandId.EDIT_REPLACE_BODY ->
                return PublicToolContract.examples(command.toolIdentity()).examples.values.toList()
            PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT -> return listOf(callReplacementExample)
            PublicCliCommandId.DESCRIBE -> return emptyList()
            PublicCliCommandId.DECLARED_EFFECTS_CHECK ->
                // This command has no request body. Its inputs are workspace files.
                return DeclaredEffectSetSchemas.Published.entries.map { file ->
                    val role =
                        when (file) {
                            DeclaredEffectSetSchemas.Published.MANIFEST ->
                                "kast-declared-effects.json at the workspace root"
                            DeclaredEffectSetSchemas.Published.SET ->
                                "each declared effect set listed by kast-declared-effects.json"
                        }
                    PublicToolExample("Workspace file schema for $role", DeclaredEffectSetSchemas.schema(file))
                }
        }
    return PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS).examples.values.filter { example ->
        action == null ||
            (example.value.jsonObject["request"] as? JsonObject)?.get("type")?.jsonPrimitive?.content == action
    }
}

@Serializable
private data class PublicCliReplySchema(
    val allOf: List<JsonObject>,
    @SerialName("\$defs") val definitions: JsonObject?,
    @Required val type: String = "object",
)

@Serializable internal data class SchemaUnion(val anyOf: List<JsonObject>)

@Serializable
private data class ReplyDocumentSchema(
    val properties: ReplyDocumentProperties,
    @Required val type: String = "object",
    @Required val required: List<String> = listOf("type", "document"),
    @Required val additionalProperties: Boolean = false,
)

@Serializable private data class ReplyDocumentProperties(val type: SchemaTag, val document: JsonObject)

@Serializable private data class ReplyTypeSchema(val properties: ReplyTypeProperty)

@Serializable private data class ReplyTypeProperty(val type: SchemaTag)

@Serializable private data class SchemaTag(val enum: List<String>, @Required val type: String = "string")

@Serializable private data class ActionInputConstraint(val properties: ActionInputProperties)

@Serializable private data class ActionInputProperties(val request: ReplyTypeSchema)

/** The check reads only the workspace; it has no request document of its own. */
@Serializable private data object DeclaredEffectsCheckInput

@Serializable
private data class DescribeInput(
    val command: PublicCliCommandId? = null,
    val section: DescribeInputSection? = null,
    val pointer: String? = null,
    val cursor: Int? = null,
    @SerialName("max_results") val maxResults: Int? = null,
    @SerialName("max_returned_bytes") val maxReturnedBytes: Int? = null,
)

@Serializable
private enum class DescribeInputSection {
    @SerialName("input") INPUT,
    @SerialName("output") OUTPUT,
    @SerialName("examples") EXAMPLES,
}

internal val discoveryJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
internal val schemaDisplayJson =
    Json(discoveryJson) {
        prettyPrint = true
        prettyPrintIndent = "  "
    }
