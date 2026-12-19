package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.cli.generatedRequestSchema
import io.github.amichne.kast.cli.installedPublicToolSemanticResultSchema
import io.github.amichne.kast.protocol.contract.ChangeRunDocument
import io.github.amichne.kast.protocol.registry.PUBLIC_TOOL_CONTRACT_VERSION
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The packaged semantic result schema of each public tool. Build-time preparation uses the canonical owners; runtime
 * never regenerates a missing packaged contract.
 */
internal object ToolResultSchemas {
    private val names = PublicToolIdentity.entries.map { it.toolName }.toSet()

    private val packaged = Resources { path ->
        checkNotNull(ToolResultSchemas::class.java.getResourceAsStream(path)) {
                "Missing packaged tool result schema: $path"
            }
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
    }

    fun schemaFor(identity: PublicToolIdentity): JsonObject = packaged.schemaFor(identity.toolName)

    internal class Resources(private val read: (String) -> String) {
        private val schemas: Map<String, Lazy<JsonObject>> by lazy {
            val index = Json.decodeFromString(ToolResultSchemaIndex.serializer(), read("/tool-result-schemas.json"))
            check(index.contractVersion == PUBLIC_TOOL_CONTRACT_VERSION) { "Incompatible packaged tool result schemas" }
            check(index.names == names) { "Incomplete packaged tool result schemas" }
            index.names.associateWith { name ->
                lazy {
                    val document =
                        Json.decodeFromString(
                            ToolResultSchemaDocument.serializer(),
                            read("/tool-result-schemas/$name.json"),
                        )
                    check(document.contractVersion == index.contractVersion) {
                        "Incompatible packaged tool result schema: $name"
                    }
                    check(document.name == name) { "Mismatched packaged tool result schema: $name" }
                    checkedResultSchema(document.schema)
                }
            }
        }

        fun schemaFor(name: String): JsonObject = schemas[name]?.value ?: error("Unbound tool result contract: $name")
    }

    internal fun generate(identity: PublicToolIdentity): JsonObject =
        rootedResultSchema(
            when (identity) {
                PublicToolIdentity.QUERY_SYMBOLS,
                PublicToolIdentity.CHECK_DIAGNOSTICS -> installedPublicToolSemanticResultSchema(identity)
                PublicToolIdentity.ADD_DECLARATION,
                PublicToolIdentity.REPLACE_BODY -> generatedRequestSchema(ChangeRunDocument.serializer())
            }
        )

    @JvmStatic
    fun main(arguments: Array<String>) {
        check(arguments.isEmpty())
        ZipOutputStream(System.out).use { output ->
            for (identity in PublicToolIdentity.entries) {
                output.resource(
                    "tool-result-schemas/${identity.toolName}.json",
                    ToolResultSchemaDocument.serializer(),
                    ToolResultSchemaDocument(PUBLIC_TOOL_CONTRACT_VERSION, identity.toolName, generate(identity)),
                )
            }
            output.resource(
                "tool-result-schemas.json",
                ToolResultSchemaIndex.serializer(),
                ToolResultSchemaIndex(PUBLIC_TOOL_CONTRACT_VERSION, names),
            )
        }
    }

    private fun <T> ZipOutputStream.resource(name: String, serializer: KSerializer<T>, value: T) {
        putNextEntry(ZipEntry(name).apply { time = 0L })
        write(Json.encodeToString(serializer, value).toByteArray(Charsets.UTF_8))
        closeEntry()
    }
}

/** Schema bodies are dynamic JSON Schema; the resource envelope is a closed versioned contract. */
@Serializable
private data class ToolResultSchemaDocument(val contractVersion: Int, val name: String, val schema: JsonObject)

@Serializable private data class ToolResultSchemaIndex(val contractVersion: Int, val names: Set<String>)
