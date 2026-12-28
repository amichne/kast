package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.MAXIMUM_PROTOCOL_TEXT_LENGTH
import io.github.amichne.kast.cli.rpc.decodeToolRpcInput
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

internal sealed interface PublicCliInput {
    data class Lowered(val arguments: JsonObject) : PublicCliInput

    /** A request document that the caller names. */
    sealed interface Document : PublicCliInput

    data class File(val path: String) : Document

    data object Stdin : Document

    /** A query file and the values of its parameters. */
    data class Bound(val document: Document, val bindings: QueryParameterBindings) : PublicCliInput
}

/** The arguments of one request, before the public contract admits them. */
internal sealed interface PublicCliRequest {
    val arguments: JsonObject

    data class Single(override val arguments: JsonObject) : PublicCliRequest

    /** The arguments come from a query file, which must not hold a value that a Host issued. */
    data class QueryFile(override val arguments: JsonObject) : PublicCliRequest
}

internal sealed interface PublicCliInputFailure

internal enum class PublicInputReadFailure : PublicCliInputFailure {
    IO,
    INVALID,
    TOO_LARGE,
}

/** A relative request file resolves against the caller's [directory], never the reading process's own cwd. */
internal fun readPublicCliInput(
    input: PublicCliInput,
    stdin: InputStream,
    identity: PublicToolIdentity,
    directory: Path,
): Refinement<PublicCliRequest, PublicCliInputFailure> =
    when (input) {
        is PublicCliInput.Lowered -> Refinement.Refined(PublicCliRequest.Single(input.arguments))
        is PublicCliInput.Document ->
            requestOf(readDocument(input, stdin, directory), QueryParameterBindings.none, identity)
        is PublicCliInput.Bound -> requestOf(readDocument(input.document, stdin, directory), input.bindings, identity)
    }

internal fun readDocument(
    document: PublicCliInput.Document,
    stdin: InputStream,
    directory: Path,
): Refinement<JsonObject, PublicInputReadFailure> =
    try {
        when (document) {
            is PublicCliInput.File -> Files.newInputStream(directory.resolve(document.path)).use(::readObject)
            PublicCliInput.Stdin -> readObject(stdin)
        }
    } catch (_: IOException) {
        Refinement.Rejected(PublicInputReadFailure.IO)
    } catch (_: InvalidPathException) {
        Refinement.Rejected(PublicInputReadFailure.INVALID)
    }

// Keep the entire action opaque until the selected public schema admits it, including unknown fields.
@Serializable private data class ShellRunArguments(val request: JsonObject)

private fun requestOf(
    read: Refinement<JsonObject, PublicInputReadFailure>,
    bindings: QueryParameterBindings,
    identity: PublicToolIdentity,
): Refinement<PublicCliRequest, PublicCliInputFailure> =
    when (read) {
        is Refinement.Refined -> requestOf(read.value, bindings, identity)
        is Refinement.Rejected -> read
    }

private fun requestOf(
    raw: JsonObject,
    bindings: QueryParameterBindings,
    identity: PublicToolIdentity,
): Refinement<PublicCliRequest, PublicCliInputFailure> =
    when {
        identity == PublicToolIdentity.QUERY_SYMBOLS && isQueryFile(raw) ->
            when (val bound = bindQueryFile(raw, bindings)) {
                is Refinement.Refined -> Refinement.Refined(PublicCliRequest.QueryFile(bound.value))
                is Refinement.Rejected -> bound
            }
        bindings != QueryParameterBindings.none -> Refinement.Rejected(QueryFileFailure.BindingWithoutFile)
        identity == PublicToolIdentity.QUERY_SYMBOLS && raw["type"] == JsonPrimitive("RUN") -> {
            val arguments = Json.encodeToJsonElement(ShellRunArguments.serializer(), ShellRunArguments(raw)).jsonObject
            Refinement.Refined(PublicCliRequest.Single(arguments))
        }
        else -> Refinement.Refined(PublicCliRequest.Single(raw))
    }

private fun readObject(input: InputStream): Refinement<JsonObject, PublicInputReadFailure> {
    val bytes = input.readNBytes(MAXIMUM_PROTOCOL_TEXT_LENGTH + 1)
    if (bytes.size > MAXIMUM_PROTOCOL_TEXT_LENGTH) return Refinement.Rejected(PublicInputReadFailure.TOO_LARGE)
    val text =
        when (val decoded = decodeToolRpcInput(bytes)) {
            is Refinement.Refined -> decoded.value
            is Refinement.Rejected -> return Refinement.Rejected(PublicInputReadFailure.INVALID)
        }
    return try {
        Refinement.Refined(Json.decodeFromString<JsonObject>(text))
    } catch (_: SerializationException) {
        Refinement.Rejected(PublicInputReadFailure.INVALID)
    }
}
