package io.github.amichne.kast.cli.rpc

import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.protocol.contract.CanonicalOperation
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

/** Admits each semantic document against the packaged result schema of its public tool or canonical operation. */
internal object ToolResults {
    private val registry by lazy { SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12) }
    private val validators = SemanticResultValidators { identity ->
        registry.getSchema(ToolResultSchemas.schemaFor(identity).toString())
    }

    fun prepare(identity: PublicToolIdentity) = validators.prepare(identity)

    fun semanticSchemaFor(identity: PublicToolIdentity): JsonObject = ToolResultSchemas.schemaFor(identity)

    /** A canonical read with no public tool is admitted against its operation's own semantic schema. */
    fun validatesOperation(operation: CanonicalOperation, content: JsonObject): Boolean =
        registry
            .getSchema(io.github.amichne.kast.cli.installedSemanticResultSchema(operation).toString())
            .validate(content.toString(), InputFormat.JSON)
            .isEmpty()

    fun validatesSemantic(identity: PublicToolIdentity, content: JsonObject): Boolean =
        validators[identity].validate(content.toString(), InputFormat.JSON).isEmpty()

    /** Schema admission precedes this check; an emitted exit must preserve its semantic success or failure. */
    fun matchesExit(exit: CliExit, document: JsonObject): Boolean =
        when (exit) {
            is CliExit.Complete -> variant(document) == ToolResultVariant.COMPLETE
            is CliExit.Qualified -> variant(document) == ToolResultVariant.PARTIAL
            is CliExit.OperationRejected ->
                variant(document) in setOf(ToolResultVariant.REJECTED, ToolResultVariant.HOST_REJECTED) ||
                    document["outcome"] == JsonPrimitive("rejected")
            is CliExit.BoundaryRejected,
            is CliExit.PublicInputRejected,
            is CliExit.Delegated -> false
        }

    private fun variant(content: JsonObject): ToolResultVariant =
        when ((content["status"] as? JsonPrimitive)?.content) {
            "complete" -> ToolResultVariant.COMPLETE
            "partial" -> ToolResultVariant.PARTIAL
            "rejected" -> ToolResultVariant.REJECTED
            else ->
                if (content["type"] == JsonPrimitive("HOST_REJECTED")) ToolResultVariant.HOST_REJECTED
                else ToolResultVariant.UNKNOWN
        }
}

private enum class ToolResultVariant {
    COMPLETE,
    PARTIAL,
    REJECTED,
    HOST_REJECTED,
    UNKNOWN,
}

/**
 * Each public tool resolves its packaged schema once. A read may start that immutable work while it waits for the Host.
 * The compiler never captures a request, and each reply still waits for its own validator.
 */
internal class SemanticResultValidators(
    private val executor: Executor = Executor { work ->
        Thread.ofVirtual().inheritInheritableThreadLocals(false).name("kast-result-schema").start(work)
    },
    private val compile: (PublicToolIdentity) -> Schema,
) {
    private val validators = ConcurrentHashMap<PublicToolIdentity, CompletableFuture<Schema>>()

    fun prepare(identity: PublicToolIdentity) {
        validators.computeIfAbsent(identity) { selected ->
            CompletableFuture.supplyAsync({ compile(selected) }, executor)
        }
    }

    operator fun get(identity: PublicToolIdentity): Schema {
        val result = validators.computeIfAbsent(identity) { CompletableFuture.completedFuture(compile(it)) }
        return try {
            result.join()
        } catch (failure: CompletionException) {
            throw failure.cause ?: failure
        }
    }
}

@Serializable
private data class ToolResultUnionSchema(
    val type: String,
    val anyOf: List<kotlinx.serialization.json.JsonElement>,
    val discriminator: ToolResultSchemaDiscriminator? = null,
    @SerialName("\$defs") val definitions: JsonObject? = null,
)

@Serializable private data class ToolResultSchemaDiscriminator(val propertyName: String)

private val resultSchemaJson = Json { explicitNulls = false }

/** Preserve the result envelope check that precedes a tool's first effect, independently of discovery. */
internal fun checkedResultSchema(schema: JsonObject): JsonObject {
    val root = resultSchemaJson.decodeFromJsonElement(ToolResultUnionSchema.serializer(), schema)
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
            ToolResultUnionSchema(
                type = "object",
                anyOf = variants,
                discriminator =
                    schema["discriminator"]?.let {
                        resultSchemaJson.decodeFromJsonElement(ToolResultSchemaDiscriminator.serializer(), it)
                    },
                definitions = schema["\$defs"] as? JsonObject,
            )
        )
        .jsonObject
}
