package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.appserver.query.PublicToolExample
import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.cli.mcp.McpStructuredResults
import io.github.amichne.kast.cli.packs.CallbackEffectPackSchemas
import io.github.amichne.kast.cli.projection.CliBoundaryDocuments
import io.github.amichne.kast.cli.queryPlanOutputSchema
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.protocol.registry.PUBLIC_TOOL_CONTRACT_VERSION
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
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
    data class Inventory(val value: DescribeDocument<List<PublicCliCommandDescriptor>>) : PublicCliDescriptor

    data class Summary(val value: DescribeDocument<PublicCliCommandDescriptor>) : PublicCliDescriptor

    data class Schema(val value: DescribeDocument<JsonObject>) : PublicCliDescriptor

    data class SchemaPage(val value: DescribeDocument<PublicSchemaPageReply>) : PublicCliDescriptor

    data class Examples(val value: DescribeDocument<List<PublicToolExample>>) : PublicCliDescriptor
}

@Serializable
internal data class DescribeDocument<Content>(
    val catalog: PublicToolCatalog,
    val section: PublicCliDescribeSection,
    val content: Content,
    val command: PublicCliCommandId? = null,
    @Required val schema: String = "kast.cli.describe.v1",
    @Required @SerialName("public_contract_version") val publicContractVersion: Int = PUBLIC_TOOL_CONTRACT_VERSION,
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
    @SerialName("catalog_restriction") val catalogRestriction: String,
    val projection: PublicCliProjectionContract,
    val description: String,
)

@Serializable
internal enum class PublicCliEffect {
    NONE,
    READ,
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
                    command.catalog,
                    command.section,
                    PublicCliCommandId.entries.map { commandDescriptor(it, command.catalog) },
                )
            )
        PublicCliDescribeSection.SUMMARY ->
            PublicCliDescriptor.Summary(
                DescribeDocument(
                    command.catalog,
                    command.section,
                    commandDescriptor(requireNotNull(selected), command.catalog),
                    selected,
                )
            )
        PublicCliDescribeSection.INPUT ->
            PublicCliDescriptor.Schema(
                DescribeDocument(
                    command.catalog,
                    command.section,
                    inputSchema(requireNotNull(selected), command.catalog),
                    selected,
                )
            )
        PublicCliDescribeSection.OUTPUT ->
            PublicCliDescriptor.Schema(
                DescribeDocument(command.catalog, command.section, outputSchema(requireNotNull(selected)), selected)
            )
        PublicCliDescribeSection.EXAMPLES ->
            PublicCliDescriptor.Examples(
                DescribeDocument(
                    command.catalog,
                    command.section,
                    examples(requireNotNull(selected), command.catalog),
                    selected,
                )
            )
    }
}

private fun describeSchemaPage(command: PublicCliCommand.Describe): PublicCliDescriptor.SchemaPage {
    val selected = requireNotNull(command.command)
    val schema =
        when (command.section) {
            PublicCliDescribeSection.INPUT -> inputSchema(selected, command.catalog)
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

private fun commandDescriptor(command: PublicCliCommandId, catalog: PublicToolCatalog): PublicCliCommandDescriptor {
    val input = PublicToolContract.parameters(command.toolIdentity(), catalog)
    return PublicCliCommandDescriptor(
        command,
        listOf("kast") + command.argv,
        if (command == PublicCliCommandId.QUERY_PLAN || command == PublicCliCommandId.DESCRIBE) PublicCliEffect.NONE
        else PublicCliEffect.READ,
        if (
            command in
                setOf(PublicCliCommandId.QUERY, PublicCliCommandId.QUERY_PLAN, PublicCliCommandId.DIAGNOSTIC_CHECK)
        )
            PublicCliInputMode.entries
        else listOf(PublicCliInputMode.FLAGS),
        flagsFor(command).map { flag -> flagDescriptor(flag, input, catalog, command) },
        "kast.cli.${command.id}.input.v1:${catalog.name}",
        when (command) {
            PublicCliCommandId.QUERY_PLAN -> "kast.query.plan.v1"
            PublicCliCommandId.DESCRIBE -> "kast.cli.describe.v1"
            else -> "kast.cli.query.reply.v1"
        },
        when (catalog) {
            PublicToolCatalog.COMMON ->
                "COMMON admits only the packaged common grammar. Unsupported options reject without catalog promotion."
            PublicToolCatalog.COMPLETE -> "COMPLETE admits the complete packaged query_symbols grammar."
        },
        PublicCliProjectionContract(generatedRequestSchema(PublicJqRejection.serializer())),
        publicCliDescription(command, catalog),
    )
}

private fun inputSchema(command: PublicCliCommandId, catalog: PublicToolCatalog): JsonObject =
    when (command) {
        PublicCliCommandId.DESCRIBE -> generatedRequestSchema(DescribeInput.serializer())
        PublicCliCommandId.QUERY -> PublicToolContract.parameters(PublicToolIdentity.QUERY_SYMBOLS, catalog)
        PublicCliCommandId.QUERY_PLAN,
        // The flags lower to one references RUN; later reads follow its retained result.
        PublicCliCommandId.QUERY_SITES,
        // Each listing, supers read and use list lowers to one RUN; later reads follow its retained result.
        PublicCliCommandId.QUERY_AFFECTED,
        // The callers query and the impact run each lower to one RUN; the findings follow the run's retained result.
        PublicCliCommandId.QUERY_IMPACT -> actionInputSchema("RUN", catalog)
        PublicCliCommandId.RESULT_READ -> actionInputSchema("READ_RESULT", catalog)
        PublicCliCommandId.RESULT_RESUME -> actionInputSchema("RESUME", catalog)
        PublicCliCommandId.SOURCE_READ -> actionInputSchema("READ_SOURCE", catalog)
        PublicCliCommandId.DIAGNOSTIC_CHECK ->
            PublicToolContract.parameters(PublicToolIdentity.CHECK_DIAGNOSTICS, catalog)
        PublicCliCommandId.PACKS_CHECK -> generatedRequestSchema(PacksCheckInput.serializer())
    }

private fun actionInputSchema(action: String, catalog: PublicToolCatalog): JsonObject {
    val input = PublicToolContract.parameters(PublicToolIdentity.QUERY_SYMBOLS, catalog)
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
                                DescribeDocument.serializer(ListSerializer(PublicCliCommandDescriptor.serializer()))
                            ),
                            generatedRequestSchema(DescribeDocument.serializer(JsonObject.serializer())),
                            generatedRequestSchema(DescribeDocument.serializer(PublicSchemaPageReply.serializer())),
                            generatedRequestSchema(
                                DescribeDocument.serializer(ListSerializer(PublicToolExample.serializer()))
                            ),
                        )
                    )
                )
                .jsonObject
        PublicCliCommandId.PACKS_CHECK ->
            semanticReplySchema(
                io.github.amichne.kast.cli.installedSemanticResultSchema(
                    io.github.amichne.kast.protocol.contract.CanonicalOperation.PACKS_CHECK
                )
            )
        else ->
            PublicCompositeCommand.of(command)?.outputSchema()
                ?: semanticReplySchema(McpStructuredResults.semanticSchemaFor(command.toolIdentity().toolName))
    }

internal fun semanticReplySchema(semantic: JsonObject): JsonObject {
    val variants =
        listOf("complete", "qualified", "rejected_document").map { outcome ->
            val payload =
                if (outcome == "rejected_document")
                    discoveryJson
                        .encodeToJsonElement(
                            SchemaUnion(
                                listOf(semantic, generatedRequestSchema(CliBoundaryDocuments.boundarySerializer))
                            )
                        )
                        .jsonObject
                else semantic
            discoveryJson
                .encodeToJsonElement(ReplyDocumentSchema(ReplyDocumentProperties(SchemaTag(listOf(outcome)), payload)))
                .jsonObject
        } +
            discoveryJson
                .encodeToJsonElement(ReplyTypeSchema(ReplyTypeProperty(SchemaTag(listOf("rejected")))))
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

private fun examples(command: PublicCliCommandId, catalog: PublicToolCatalog): List<PublicToolExample> {
    val action =
        when (command) {
            PublicCliCommandId.QUERY -> null
            PublicCliCommandId.QUERY_PLAN -> "RUN"
            PublicCliCommandId.RESULT_READ -> "READ_RESULT"
            PublicCliCommandId.RESULT_RESUME -> "RESUME"
            PublicCliCommandId.SOURCE_READ -> "READ_SOURCE"
            PublicCliCommandId.DIAGNOSTIC_CHECK ->
                return PublicToolContract.examples(PublicToolIdentity.CHECK_DIAGNOSTICS, catalog)
                    .examples
                    .values
                    .toList()
            PublicCliCommandId.DESCRIBE,
            PublicCliCommandId.QUERY_SITES,
            PublicCliCommandId.QUERY_AFFECTED,
            PublicCliCommandId.QUERY_IMPACT -> return emptyList()
            PublicCliCommandId.PACKS_CHECK ->
                // This command has no request body. Its inputs are workspace files.
                return CallbackEffectPackSchemas.Published.entries.map { file ->
                    val role =
                        when (file) {
                            CallbackEffectPackSchemas.Published.MANIFEST -> "kast-packs.json at the workspace root"
                            CallbackEffectPackSchemas.Published.PACK -> "each callback pack listed by kast-packs.json"
                        }
                    PublicToolExample("Workspace file schema for $role", CallbackEffectPackSchemas.schema(file))
                }
        }
    return PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS, catalog).examples.values.filter { example ->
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
@Serializable private data object PacksCheckInput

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

/** Purpose is available in inventory and help without schema navigation or a semantic session. */
internal fun publicCliDescription(command: PublicCliCommandId, catalog: PublicToolCatalog): String =
    when (command) {
        PublicCliCommandId.QUERY -> PublicToolIdentity.QUERY_SYMBOLS.descriptionFor(catalog)
        PublicCliCommandId.QUERY_PLAN ->
            "Inspect request shape without workspace preparation or semantic execution. " +
                PublicToolIdentity.QUERY_SYMBOLS.descriptionFor(catalog)
        PublicCliCommandId.RESULT_READ ->
            "Present one page of retained evidence without semantic replay. Preserve the original output kind, " +
                "result reference, row and evidence cursors, completion verdict and qualifications. " +
                "Canonical detail reads also require the original output kind."
        PublicCliCommandId.RESULT_RESUME ->
            "Deliver produced output using an issued query-output continuation; no new semantic execution. " +
                "A retained-result cursor belongs to result read, not result resume."
        PublicCliCommandId.SOURCE_READ ->
            "Read a source region under an issued exact or occurrence selector. This does not expand " +
                "relationships or investigate value flow. Stale selectors reject."
        PublicCliCommandId.DIAGNOSTIC_CHECK ->
            "Read compiler diagnostics for one workspace-relative file or directory; preserve coverage and " +
                "incomplete verdicts. This does not perform a declaration traversal, trace or impact investigation."
        PublicCliCommandId.PACKS_CHECK ->
            "List each callback effect pack the workspace manifest declares, with each rule's binding on the " +
                "current read. Runs no query and applies no rule; a pack or rule that a --packs run would reject " +
                "qualifies the answer. The examples section contains the two workspace file schemas."
        PublicCliCommandId.QUERY_SITES ->
            "List the reference sites of one declaration: every page of one retained references query, each " +
                "occurrence on its source line, and a verdict settled on all of its evidence. Imports, labels and " +
                "callable references only count; a comment line counts as a documentation link."
        PublicCliCommandId.QUERY_AFFECTED ->
            "List, for each declaration that the diff against a git base revision changes, the code that uses it " +
                "and that the diff does not edit, split into production and test files. A member that a changed " +
                "override overrides is listed too. Each list keeps its verdict; the report names every reason the " +
                "answer is not proven complete."
        PublicCliCommandId.QUERY_IMPACT ->
            "Trace the value of one Kotlin call of a declaration: select a seeded callers row, run one retained " +
                "impact investigation from its producer seed, and count where each path of an unproven run stops. " +
                "A declaration without a seeded call is refused with the reason Kast issued no seed for each call."
        PublicCliCommandId.DESCRIBE ->
            "Read the installed command purposes, schemas and examples offline. No workspace preparation " +
                "or semantic execution. Choose the operation from its purpose before inspecting its syntax."
    }
