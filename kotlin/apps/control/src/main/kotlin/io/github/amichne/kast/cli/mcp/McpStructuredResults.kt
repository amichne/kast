package io.github.amichne.kast.cli.mcp

import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Semantic validation remains separate from MCP's finite transport rejection contract. */
internal object McpStructuredResults {
    private val registry by lazy { SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12) }
    private val validators = SemanticResultValidators { name -> registry.getSchema(semanticSchemaFor(name).toString()) }

    fun prepare(identity: PublicToolIdentity) = validators.prepare(identity)

    fun semanticSchemaFor(name: String): JsonObject = McpResultSchemas.schemaFor(name)

    fun schemaFor(name: String): JsonObject {
        val semantic =
            resultSchemaJson.decodeFromJsonElement(McpObjectUnionSchema.serializer(), semanticSchemaFor(name))
        return resultSchemaJson
            .encodeToJsonElement(
                McpObjectUnionSchema(
                    type = "object",
                    anyOf = semantic.anyOf + generatedRequestSchema(McpTransportRejection.serializer()),
                    definitions = semantic.definitions,
                )
            )
            .jsonObject
    }

    /** A canonical read with no public tool is admitted against its operation's own semantic schema. */
    fun validatesOperation(
        operation: io.github.amichne.kast.protocol.contract.CanonicalOperation,
        content: JsonObject,
    ): Boolean =
        registry
            .getSchema(io.github.amichne.kast.cli.installedSemanticResultSchema(operation).toString())
            .validate(content.toString(), InputFormat.JSON)
            .isEmpty()

    fun validatesSemantic(name: String, content: JsonObject): Boolean =
        validators[name].validate(content.toString(), InputFormat.JSON).isEmpty()

    /** Schema admission precedes this check; an emitted exit must preserve its semantic success or failure. */
    fun matchesExit(exit: CliExit, document: JsonObject): Boolean =
        when (exit) {
            is CliExit.Complete -> variant(document) == McpResultVariant.COMPLETE
            is CliExit.Qualified -> variant(document) == McpResultVariant.QUALIFIED
            is CliExit.OperationRejected ->
                variant(document) in setOf(McpResultVariant.REJECTED, McpResultVariant.HOST_REJECTED) ||
                    document["outcome"] == JsonPrimitive("rejected")
            is CliExit.BoundaryRejected,
            is CliExit.PublicInputRejected,
            is CliExit.Delegated -> false
        }

    fun validates(name: String, content: JsonObject): Boolean =
        registry.getSchema(schemaFor(name).toString()).validate(content.toString(), InputFormat.JSON).isEmpty()

    fun validatesAdvertised(content: JsonObject): Boolean =
        registry
            .getSchema(McpResultSchemas.advertisedSchema().toString())
            .validate(content.toString(), InputFormat.JSON)
            .isEmpty()

    fun failure(name: String, content: JsonObject?): McpResultSchemaEvidence? {
        if (content == null)
            return McpResultSchemaEvidence(McpResultSchemaFailure.UNPARSEABLE_DOCUMENT, McpResultSchemaField.UNKNOWN)
        val violation = validators[name].validate(content.toString(), InputFormat.JSON).firstOrNull() ?: return null
        val field =
            when (violation.property ?: violation.instanceLocation.getName(-1)) {
                "status" -> McpResultSchemaField.STATUS
                "data" -> McpResultSchemaField.DATA
                "coverage" -> McpResultSchemaField.COVERAGE
                "basis" -> McpResultSchemaField.BASIS
                "stopReason" -> McpResultSchemaField.STOP_REASON
                "error" -> McpResultSchemaField.ERROR
                else -> McpResultSchemaField.UNKNOWN
            }
        return McpResultSchemaEvidence(McpResultSchemaFailure.SCHEMA_VIOLATION, field)
    }

    fun variant(content: JsonObject?): McpResultVariant =
        when ((content?.get("status") as? JsonPrimitive)?.content) {
            "complete" -> McpResultVariant.COMPLETE
            "qualified" -> McpResultVariant.QUALIFIED
            "rejected" -> McpResultVariant.REJECTED
            else ->
                if (content?.get("type") == JsonPrimitive("HOST_REJECTED")) McpResultVariant.HOST_REJECTED
                else McpResultVariant.UNKNOWN
        }

    fun healthSummary(content: JsonObject?): String {
        val data = content?.get("data") as? JsonObject
        if (data == null) return "Workspace readiness rejected: ${errorCode(content)}"
        val root = data["workspaceBinding"]?.jsonPrimitive?.content ?: "unknown workspace"
        val readiness = data["readiness"]?.jsonPrimitive?.content ?: "unavailable"
        return "$root: $readiness"
    }

    private fun errorCode(content: JsonObject?): String =
        ((content?.get("error") as? JsonObject)?.get("code"))?.jsonPrimitive?.content ?: "unknown"
}

/**
 * Only installed tool names can resolve a packaged schema. A read may start that immutable work while it waits for the
 * Host. The compiler never captures a request, and each reply still waits for its own validator.
 */
internal class SemanticResultValidators(
    private val executor: Executor = Executor { work ->
        Thread.ofVirtual().inheritInheritableThreadLocals(false).name("kast-result-schema").start(work)
    },
    private val compile: (String) -> Schema,
) {
    private val validators = ConcurrentHashMap<String, CompletableFuture<Schema>>()

    fun prepare(identity: PublicToolIdentity) {
        validators.computeIfAbsent(identity.toolName) { name ->
            CompletableFuture.supplyAsync({ compile(name) }, executor)
        }
    }

    operator fun get(name: String): Schema {
        val result = validators.computeIfAbsent(name) { CompletableFuture.completedFuture(compile(it)) }
        return try {
            result.join()
        } catch (failure: CompletionException) {
            throw failure.cause ?: failure
        }
    }
}

@Serializable
private data class McpObjectUnionSchema(
    val type: String,
    val anyOf: List<kotlinx.serialization.json.JsonElement>,
    val discriminator: McpSchemaDiscriminator? = null,
    @SerialName("\$defs") val definitions: JsonObject? = null,
)

@Serializable private data class McpSchemaDiscriminator(val propertyName: String)

private val resultSchemaJson = Json { explicitNulls = false }

/** Preserve the result envelope check that precedes a tool's first effect, independently of discovery. */
internal fun checkedResultSchema(schema: JsonObject): JsonObject {
    val root = resultSchemaJson.decodeFromJsonElement(McpObjectUnionSchema.serializer(), schema)
    check(root.type == "object" && root.anyOf.isNotEmpty())
    return schema
}

/** Branch schemas and definitions remain dynamic JSON Schema; discriminator metadata has one closed typed shape. */
internal fun rootedResultSchema(schema: JsonObject): JsonObject {
    require(schema.keys.all { it == "anyOf" || it == "\$defs" || it == "type" || it == "discriminator" }) {
        "Unsupported semantic result schema root"
    }
    require(schema["type"] == null || schema["type"] == JsonPrimitive("object")) {
        "Semantic result schema root must be an object"
    }
    val variants = schema["anyOf"] as? JsonArray ?: error("Semantic result must be a closed union")
    return resultSchemaJson
        .encodeToJsonElement(
            McpObjectUnionSchema(
                type = "object",
                anyOf = variants,
                discriminator =
                    schema["discriminator"]?.let {
                        resultSchemaJson.decodeFromJsonElement(McpSchemaDiscriminator.serializer(), it)
                    },
                definitions = schema["\$defs"] as? JsonObject,
            )
        )
        .jsonObject
}

internal data class McpResultSchemaEvidence(
    val failure: McpResultSchemaFailure,
    val field: McpResultSchemaField,
)
