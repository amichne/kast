package io.github.amichne.kast.cli.mcp

import io.github.amichne.kast.appserver.query.PublicToolInputFailure
import io.github.amichne.kast.appserver.query.PublicToolParameter
import io.github.amichne.kast.appserver.query.PublicToolRule
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

internal val mcpWire = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}
internal val emptyMcpArguments = mcpWire.encodeToJsonElement(McpEmptyObject()).jsonObject

internal inline fun <reified T> success(id: JsonElement, result: T): McpResponse =
    McpResponse(id, mcpWire.encodeToJsonElement(result))

@Serializable
internal data class McpRequest(
    @Required val jsonrpc: String = "2.0",
    val id: JsonElement? = null,
    val method: String,
    val params: JsonElement? = null,
)

internal const val MODERN_PROTOCOL_VERSION = "2026-07-28"

internal enum class McpProtocolEra {
    LEGACY,
    MODERN,
}

@Serializable internal data class McpModernParams(@SerialName("_meta") val meta: McpRequestMeta)

@Serializable
internal data class McpRequestMeta(
    @SerialName("io.modelcontextprotocol/protocolVersion") val protocolVersion: String,
    @SerialName("io.modelcontextprotocol/clientCapabilities") val clientCapabilities: JsonObject,
)

@Serializable
internal data class McpResponse(
    val id: JsonElement,
    val result: JsonElement? = null,
    val error: McpError? = null,
    val jsonrpc: String = "2.0",
)

@Serializable
internal data class McpInitializeResult(
    val protocolVersion: String = "2025-06-18",
    val capabilities: McpCapabilities = McpCapabilities(),
    val serverInfo: McpServerInfo = McpServerInfo(),
    val instructions: String = KAST_MCP_INSTRUCTIONS,
)

private const val KAST_MCP_INSTRUCTIONS =
    "Kast reads the saved, indexed Kotlin/Gradle project in IntelliJ IDEA. " +
        "Call tools from the repository root. Each semantic call waits for bounded IDE preparation and indexing " +
        "before the read; a missing cached Gradle model triggers one linked-project reload. Wait for the response " +
        "and follow its finite recovery instruction if preparation rejects. Kast saves project editor buffers " +
        "and refreshes the VFS or Gradle model when needed; callers do not need to request a manual sync. " +
        "Search classes or functions by name first, preserve returned symbol references verbatim, then use " +
        "query_symbols with a related step and occurrences output for exact relation facts. " +
        "Relation destinations may be in other packages. " +
        "Read both the outer invocation status and inner semantic status: qualified results are a known minimum, " +
        "never proof of absence. Inspect limitations and omission reasons such as UNSUPPORTED_ITEM; resume only when " +
        "a continuation is returned. " +
        "For BUDGET_EXCEEDED inspect the reported stage and execution_budget. A MODEL_CAPTURE timeout " +
        "precedes semantic search; a SEMANTIC_READ timeout may benefit from a narrower scope. " +
        "MODEL_CAPTURE_REJECTED happens before semantic search; " +
        "inspect the finite capture reason and the IDE's kast_semantic_read receipt."

@Serializable internal data class McpCapabilities(val tools: McpEmptyObject = McpEmptyObject())

@Serializable internal data class McpServerInfo(val name: String = "kast", val version: String = "1")

@Serializable
internal data class McpDiscoverResult(
    val resultType: String = "complete",
    val supportedVersions: List<String> = listOf(MODERN_PROTOCOL_VERSION),
    val capabilities: McpCapabilities = McpCapabilities(),
    @SerialName("_meta") val meta: McpServerMeta = McpServerMeta(),
    val ttlMs: Int = 0,
    val cacheScope: String = "private",
)

@Serializable
internal data class McpServerMeta(
    @SerialName("io.modelcontextprotocol/serverInfo") val serverInfo: McpServerInfo = McpServerInfo()
)

@Serializable internal class McpEmptyObject

@Serializable
internal data class McpEmptyResult(
    val resultType: String? = null,
    @SerialName("_meta") val meta: McpServerMeta = McpServerMeta(),
)

@Serializable
internal data class McpToolList(
    val tools: List<McpTool>,
    val resultType: String? = null,
    val ttlMs: Int? = null,
    val cacheScope: String? = null,
    @SerialName("_meta") val meta: McpServerMeta = McpServerMeta(),
)

@Serializable
internal data class McpTool(
    val name: String,
    val description: String,
    val inputSchema: JsonElement,
    val outputSchema: JsonObject,
    val annotations: ToolAnnotations,
)

@Serializable internal data class McpToolCall(val name: String, val arguments: JsonObject? = null)

@Serializable
internal data class McpCallResult(
    val content: List<McpTextContent>,
    val isError: Boolean,
    /** Full machine envelope; semantic calls also retain canonical JSON in their text content. */
    val structuredContent: JsonObject? = null,
    val resultType: String? = null,
    @SerialName("_meta") val meta: McpServerMeta = McpServerMeta(),
)

@Serializable internal data class McpTextContent(val text: String, val type: String = "text")

@Serializable internal data class McpError(val code: Int, val message: String, val data: McpVersionErrorData? = null)

@Serializable internal data class McpVersionErrorData(val supported: List<String>, val requested: String)

@Serializable
internal data class McpCallError(
    val code: McpCallFailure,
    val message: String,
    /** Schema-admitted finite argument evidence, retained without reinterpreting its closed cause. */
    val evidence: McpArgumentEvidence? = null,
)

@Serializable
internal data class McpArgumentEvidence(
    val pointer: String,
    val constraint: String,
    val acceptedValues: List<String> = emptyList(),
    val example: McpArgumentExample,
) {
    companion object {
        fun from(tool: String, failure: PublicToolInputFailure): McpArgumentEvidence {
            val parameter =
                when (failure) {
                    is PublicToolInputFailure.Parameter -> failure.parameter
                    is PublicToolInputFailure.Constraint -> failure.firstParameter
                    is PublicToolInputFailure.SourceAnchor -> PublicToolParameter.SOURCE_DECLARATION_NAME
                    PublicToolInputFailure.SchemaMismatch,
                    PublicToolInputFailure.SchemaRejected,
                    PublicToolInputFailure.SyntaxRejected -> null
                }
            val rule =
                when (failure) {
                    is PublicToolInputFailure.Parameter -> failure.rule
                    is PublicToolInputFailure.Constraint -> failure.rule
                    is PublicToolInputFailure.SourceAnchor -> null
                    PublicToolInputFailure.SchemaMismatch,
                    PublicToolInputFailure.SchemaRejected,
                    PublicToolInputFailure.SyntaxRejected -> null
                }
            val pointer = parameter?.path?.split('.')?.joinToString("/", prefix = "/") ?: "/"
            val accepted =
                when (rule) {
                    PublicToolRule.RUNNER_CONTROLLED_WORK_LIMIT -> listOf("BOUNDED", "RUNNER_CONTROLLED")
                    else -> emptyList()
                }
            val example =
                McpArgumentExample(
                    if (tool == "query_symbols")
                        McpQueryExampleRequest(
                            source = McpQueryExampleSource(),
                            terminalStep = McpQueryExampleTerminalStep(),
                        )
                    else null
                )
            return McpArgumentEvidence(pointer, rule?.name ?: failure.javaClass.simpleName, accepted, example)
        }
    }
}

@Serializable internal data class McpArgumentExample(val request: McpQueryExampleRequest? = null)

@Serializable
internal data class McpQueryExampleRequest(
    val type: String = "RUN",
    val source: McpQueryExampleSource,
    val terminalStep: McpQueryExampleTerminalStep,
)

@Serializable
internal data class McpQueryExampleSource(
    val type: String = "SEARCH_DECLARATIONS",
    val declarationName: String = "Name",
)

@Serializable internal data class McpQueryExampleTerminalStep(val type: String = "EMIT")

@Serializable
internal enum class McpCallFailure {
    INVALID_ARGUMENTS,
    UNKNOWN_TOOL,
    NOT_GRADLE_WORKSPACE,
    INVOCATION_FAILED,
    INVOCATION_IN_PROGRESS,
    INVALID_RESULT_SCHEMA;

    val nextAction: String
        get() =
            when (this) {
                INVALID_ARGUMENTS -> "Check this tool's inputSchema in tools/list and retry with valid arguments."
                UNKNOWN_TOOL -> "Call tools/list and choose a listed tool name."
                NOT_GRADLE_WORKSPACE -> "Start Kast MCP inside the intended Gradle workspace."
                INVOCATION_FAILED -> "Call health_check to inspect workspace readiness before retrying."
                INVOCATION_IN_PROGRESS -> "Cancel the current query or wait for its response before another tool call."
                INVALID_RESULT_SCHEMA -> "Report the Kast result schema failure with the tool name."
            }
}

@Serializable
internal data class McpCallEvent(
    val component: String = "kast-mcp",
    val tool: String,
    val stage: McpCallStage,
    val outcome: McpCallOutcome,
    val resultVariant: McpResultVariant? = null,
    val schemaFailure: McpResultSchemaFailure? = null,
    val schemaField: McpResultSchemaField? = null,
)

@Serializable
internal enum class McpResultVariant {
    COMPLETE,
    QUALIFIED,
    REJECTED,
    HOST_REJECTED,
    UNKNOWN,
}

@Serializable
internal enum class McpResultSchemaFailure {
    UNPARSEABLE_DOCUMENT,
    SCHEMA_VIOLATION,
    OUTCOME_MISMATCH,
}

@Serializable
internal enum class McpResultSchemaField {
    STATUS,
    DATA,
    COVERAGE,
    BASIS,
    STOP_REASON,
    ERROR,
    UNKNOWN,
}

@Serializable
internal enum class McpCallStage {
    ADMISSION,
    PREPARATION,
    EXECUTION,
}

@Serializable
internal enum class McpCallOutcome {
    STARTED,
    COMPLETED,
    REJECTED,
    CANCELLED,
}
