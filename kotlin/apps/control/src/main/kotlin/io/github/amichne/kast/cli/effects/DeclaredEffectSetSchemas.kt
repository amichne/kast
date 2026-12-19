package io.github.amichne.kast.cli.effects

import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetManifestDocument
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * Publishes the JSON Schemas of the declared effect set and its manifest, generated from the same serializers that
 * admit them. Authors validate against the published copy; Kast itself admits documents only through its ingress.
 */
object DeclaredEffectSetSchemas {
    enum class Published(val file: String, val title: String, val serializer: KSerializer<*>) {
        SET("declared-effect-set.schema.json", "Kast declared effect set", DeclaredEffectSetDocument.serializer()),
        MANIFEST(
            "declared-effect-manifest.schema.json",
            "Kast declared effect set manifest",
            DeclaredEffectSetManifestDocument.serializer(),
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

    /**
     * The checked-in copies on `main`; this URL stays stable across releases, and the document version is `format`. For
     * 1.x, the schemas on `main` must accept every `format` that a 1.x release accepts. `main` can also run ahead of an
     * installed 1.x, so a document that is valid on `main` can be refused by an earlier 1.0.x. Refusing a released
     * format is a breaking change that needs 2.0 and a new base. See `docs/release-checklist.md`.
     */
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
