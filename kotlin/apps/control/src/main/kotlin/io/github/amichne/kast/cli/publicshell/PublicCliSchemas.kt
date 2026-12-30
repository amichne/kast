package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.managedRejectionSerializers
import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.cli.installedSemanticResultSchema
import io.github.amichne.kast.cli.projection.CliBoundaryDocuments
import io.github.amichne.kast.cli.queryPlanOutputSchema
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.coordinator.query.PublicToolExample
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

internal fun inputSchema(command: PublicCliCommandId): JsonObject =
    when (command) {
        PublicCliCommandId.DESCRIBE -> generatedRequestSchema(DescribeInput.serializer())
        PublicCliCommandId.QUERY -> PublicToolContract.parameters(PublicToolIdentity.QUERY_SYMBOLS)
        PublicCliCommandId.QUERY_PLAN -> actionInputSchema("RUN")
        PublicCliCommandId.RESULT_READ -> actionInputSchema("READ_RESULT")
        PublicCliCommandId.SOURCE_READ -> actionInputSchema("READ_SOURCE")
        PublicCliCommandId.DIAGNOSTIC_CHECK -> PublicToolContract.parameters(PublicToolIdentity.CHECK_DIAGNOSTICS)
        PublicCliCommandId.DECLARED_EFFECTS_CHECK -> generatedRequestSchema(DeclaredEffectsCheckInput.serializer())
        PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT ->
            generatedRequestSchema(CallReplacementRecipeDocument.serializer())
        PublicCliCommandId.EDIT_RESTORE -> generatedRequestSchema(EditRestoreInput.serializer())
        PublicCliCommandId.INSPECTION_RUN,
        PublicCliCommandId.EDIT_CLEANUP -> generatedRequestSchema(InspectionInput.serializer())
        PublicCliCommandId.RULE_CHECK,
        PublicCliCommandId.RULE_BASELINE -> generatedRequestSchema(RuleFileDocument.serializer())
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

private fun describeOutputSchema(): JsonObject =
    discoveryJson
        .encodeToJsonElement(
            SchemaUnion(
                listOf(
                    generatedRequestSchema(DescribeDocument.serializer(PublicCliCommandDescriptor.serializer())),
                    generatedRequestSchema(
                        DescribeDocument.serializer(ListSerializer(PublicCliInventoryEntry.serializer()))
                    ),
                    generatedRequestSchema(DescribeDocument.serializer(JsonObject.serializer())),
                    generatedRequestSchema(DescribeDocument.serializer(PublicSchemaPageReply.serializer())),
                    generatedRequestSchema(DescribeDocument.serializer(ListSerializer(PublicToolExample.serializer()))),
                    generatedRequestSchema(AgentDescribeDocument.serializer()),
                )
            )
        )
        .jsonObject

internal fun outputSchema(command: PublicCliCommandId): JsonObject =
    when (command) {
        PublicCliCommandId.QUERY_PLAN -> queryPlanOutputSchema()
        PublicCliCommandId.DESCRIBE -> describeOutputSchema()
        PublicCliCommandId.DECLARED_EFFECTS_CHECK ->
            semanticReplySchema(installedSemanticResultSchema(CanonicalOperation.DECLARED_EFFECTS_CHECK))
        PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT ->
            ruleOutputSchema(
                semanticReplySchema(installedSemanticResultSchema(CanonicalOperation.CALL_REPLACEMENT_PLAN)),
                generatedRequestSchema(RuleWaiverRefusal.serializer()),
            )
        PublicCliCommandId.EDIT_RESTORE ->
            semanticReplySchema(installedSemanticResultSchema(CanonicalOperation.CHANGE_RESTORE))
        PublicCliCommandId.INSPECTION_RUN ->
            semanticReplySchema(installedSemanticResultSchema(CanonicalOperation.INSPECTION_RUN))
        PublicCliCommandId.EDIT_CLEANUP ->
            semanticReplySchema(installedSemanticResultSchema(CanonicalOperation.CHANGE_CLEANUP))
        PublicCliCommandId.RULE_CHECK ->
            ruleOutputSchema(
                generatedRequestSchema(RuleCheckReport.serializer()),
                generatedRequestSchema(SarifLog.serializer()),
            )
        PublicCliCommandId.RULE_BASELINE ->
            ruleOutputSchema(
                generatedRequestSchema(RuleBaselineDocument.serializer()),
                generatedRequestSchema(RuleBaselineRefusal.serializer()),
            )
        PublicCliCommandId.QUERY,
        PublicCliCommandId.RESULT_READ,
        PublicCliCommandId.SOURCE_READ,
        PublicCliCommandId.DIAGNOSTIC_CHECK,
        PublicCliCommandId.EDIT_ADD_DECLARATION,
        PublicCliCommandId.EDIT_REPLACE_BODY ->
            semanticReplySchema(ToolResults.semanticSchemaFor(command.toolIdentity()))
    }

/** One of [answers], a refusal of the collector, or the reply of the query that Kast rejected. */
private fun ruleOutputSchema(vararg answers: JsonObject): JsonObject {
    val reply = semanticReplySchema(ToolResults.semanticSchemaFor(PublicToolIdentity.QUERY_SYMBOLS))
    val definitions = (answers.toList() + reply).mapNotNull { it["\$defs"] as? JsonObject }
    return discoveryJson
        .encodeToJsonElement(
            RuleOutputSchema(
                answers.toList() + generatedRequestSchema(SitesRefusal.serializer()) + reply,
                definitions.fold(emptyMap<String, JsonElement>()) { all, some -> all + some },
            )
        )
        .jsonObject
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

@Serializable
private data class PublicCliReplySchema(
    val allOf: List<JsonObject>,
    @SerialName("\$defs") val definitions: JsonObject?,
    @Required val type: String = "object",
)

@Serializable
private data class RuleOutputSchema(
    val anyOf: List<JsonObject>,
    @SerialName("\$defs") val definitions: Map<String, JsonElement>,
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
