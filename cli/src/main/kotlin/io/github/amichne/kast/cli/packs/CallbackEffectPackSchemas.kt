package io.github.amichne.kast.cli.packs

import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackManifestDocument
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * Publishes the JSON Schemas of the callback effect pack and its manifest, generated from the same serializers that
 * admit them. Authors validate against the published copy; Kast itself admits documents only through its ingress.
 */
object CallbackEffectPackSchemas {
    enum class Published(val file: String, val title: String, val serializer: KSerializer<*>) {
        PACK("callback-effect-pack.schema.json", "Kast callback effect pack", CallbackEffectPackDocument.serializer()),
        MANIFEST(
            "callback-effect-manifest.schema.json",
            "Kast callback effect pack manifest",
            CallbackEffectPackManifestDocument.serializer(),
        ),
    }

    private fun document(published: Published) =
        PublishedSchemaDocument(
            dialect = DIALECT,
            id = "$PUBLISHED_BASE/${published.file}",
            title = published.title,
            allOf = listOf(generatedRequestSchema(published.serializer)),
        )

    internal fun schema(published: Published): JsonObject = json.encodeToJsonElement(document(published)).jsonObject

    fun render(published: Published): String =
        json.encodeToString(PublishedSchemaDocument.serializer(), document(published)) + "\n"

    @JvmStatic
    fun main(arguments: Array<String>) {
        val selected =
            Published.entries.singleOrNull { it.name == arguments.singleOrNull() }
                ?: error("Name one schema: ${Published.entries.joinToString { it.name }}")
        print(render(selected))
    }

    /** The checked-in copies on `main`; this URL stays stable across releases. */
    const val PUBLISHED_BASE = "https://raw.githubusercontent.com/amichne/kast/main/docs/public/schemas"

    private const val DIALECT = "https://json-schema.org/draft/2020-12/schema"

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private val json = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }
}

/** A published schema: its identity, and the generated document schema as its only opaque member. */
@Serializable
private data class PublishedSchemaDocument(
    @SerialName("\$schema") val dialect: String,
    @SerialName("\$id") val id: String,
    val title: String,
    val allOf: List<JsonObject>,
)
