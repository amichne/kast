package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.coordinator.query.AdmittedPublicTool
import io.github.amichne.kast.coordinator.query.PublicToolCanonical
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.setOperand
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** The kind of value that a query file leaves open, and the request fields that take it. */
@Serializable
internal enum class QueryParameterType(val fields: List<String>) {
    DECLARATION_KEY(listOf("declaration_key")),
    DIRECTORY(listOf("relative_directory_path", "directory")),
    PACKAGE(listOf("package_name")),
}

/** Why a query file and its bindings are not one request. A parameter is named, and its value never is. */
internal sealed interface QueryFileFailure : PublicCliInputFailure {
    data object Malformed : QueryFileFailure

    /** The caller binds a parameter of a document that is not a query file. */
    data object BindingWithoutFile : QueryFileFailure

    data object RunRequired : QueryFileFailure

    /** The request takes a ref or a retained result, which a Host issues and later forgets. */
    data object IssuedReference : QueryFileFailure

    /** The request takes the declaration at an offset, which an edit above it gives to another declaration. */
    data object FileOffset : QueryFileFailure

    data class Parameter(val name: QueryParameterName, val problem: QueryParameterProblem) : QueryFileFailure
}

internal enum class QueryParameterProblem {
    /** The request uses a parameter that the file does not declare. */
    UNDECLARED,
    /** The file declares a parameter that the request does not use. */
    UNUSED,
    /** The caller gives no value for a declared parameter. */
    UNBOUND,
    /** The caller gives a value for a parameter that the file does not declare. */
    UNKNOWN,
    /** The request uses the parameter in a field that does not take its type. */
    WRONG_FIELD,
}

@Serializable
private enum class QueryFileType {
    QUERY_FILE
}

@Serializable private data class QueryParameterDocument(val type: QueryParameterType)

/** The request stays opaque until its parameters have values and the public contract can admit it. */
@Serializable
private data class QueryFileDocument(
    val type: QueryFileType,
    val request: JsonObject,
    val parameters: Map<QueryParameterName, QueryParameterDocument> = emptyMap(),
)

@Serializable private data class QueryParameterUse(@SerialName(USE_FIELD) val name: QueryParameterName)

@Serializable private data class QueryFileArguments(val request: JsonObject)

private const val USE_FIELD = "parameter"

internal fun isQueryFile(document: JsonObject): Boolean =
    document["type"] == JsonPrimitive(QueryFileType.QUERY_FILE.name)

/** The arguments of the one run that [document] describes, with the value of [bindings] in place of each parameter. */
internal fun bindQueryFile(
    document: JsonObject,
    bindings: QueryParameterBindings,
): Refinement<JsonObject, QueryFileFailure> {
    val file =
        try {
            Json.decodeFromJsonElement(QueryFileDocument.serializer(), document)
        } catch (_: SerializationException) {
            return Refinement.Rejected(QueryFileFailure.Malformed)
        }
    val parameters =
        when (val bound = bindParameters(file.parameters, bindings)) {
            is Refinement.Refined -> bound.value
            is Refinement.Rejected -> return bound
        }
    val request =
        when (val filled = QueryFileValues(parameters).fillMembers(file.request)) {
            is Refinement.Refined -> filled.value
            is Refinement.Rejected -> return filled
        }
    val unused = parameters.keys - request.used
    if (unused.isNotEmpty()) return Refinement.Rejected(unused.first().problem(QueryParameterProblem.UNUSED))
    val arguments = QueryFileArguments(request.element.jsonObject)
    return Refinement.Refined(Json.encodeToJsonElement(QueryFileArguments.serializer(), arguments).jsonObject)
}

/**
 * A committed request must mean the same tomorrow, so it names a declaration by key and never by an issued value or an
 * offset.
 */
internal fun admitQueryFileRun(admitted: AdmittedPublicTool): Refinement<AdmittedPublicTool, QueryFileFailure> {
    val canonical = admitted.canonical
    val request = if (canonical is PublicToolCanonical.Query) canonical.request else null
    if (request !is QueryRunRequest.Run) return Refinement.Rejected(QueryFileFailure.RunRequired)
    val drifting = driftingInputs(request.from, request.steps.values)
    return if (drifting.isEmpty()) Refinement.Refined(admitted) else Refinement.Rejected(drifting.first())
}

private data class BoundParameter(val type: QueryParameterType, val value: String)

private fun bindParameters(
    declared: Map<QueryParameterName, QueryParameterDocument>,
    bindings: QueryParameterBindings,
): Refinement<Map<QueryParameterName, BoundParameter>, QueryFileFailure> {
    val unknown = bindings.values.keys - declared.keys
    if (unknown.isNotEmpty()) return Refinement.Rejected(unknown.first().problem(QueryParameterProblem.UNKNOWN))
    val bound = linkedMapOf<QueryParameterName, BoundParameter>()
    for ((name, parameter) in declared) {
        val value = bindings.values[name] ?: return Refinement.Rejected(name.problem(QueryParameterProblem.UNBOUND))
        bound[name] = BoundParameter(parameter.type, value)
    }
    return Refinement.Refined(bound)
}

private fun QueryParameterName.problem(problem: QueryParameterProblem): QueryFileFailure =
    QueryFileFailure.Parameter(this, problem)

/** A part of the request that has no open parameter, and the parameters that gave it a value. */
private data class FilledElement(val element: JsonElement, val used: Set<QueryParameterName>)

private class QueryFileValues(private val parameters: Map<QueryParameterName, BoundParameter>) {
    fun fillMembers(members: JsonObject): Refinement<FilledElement, QueryFileFailure> {
        val filled = linkedMapOf<String, JsonElement>()
        val used = mutableSetOf<QueryParameterName>()
        for ((field, element) in members) {
            when (val value = fill(element) { it.fields.contains(field) }) {
                is Refinement.Refined -> {
                    filled[field] = value.value.element
                    used += value.value.used
                }
                is Refinement.Rejected -> return value
            }
        }
        val serializer = MapSerializer(String.serializer(), JsonElement.serializer())
        return Refinement.Refined(FilledElement(Json.encodeToJsonElement(serializer, filled), used))
    }

    private fun fill(
        element: JsonElement,
        accepts: (QueryParameterType) -> Boolean,
    ): Refinement<FilledElement, QueryFileFailure> =
        when (element) {
            is JsonObject -> if (USE_FIELD in element) fillUse(element, accepts) else fillMembers(element)
            is JsonArray -> fillItems(element)
            is JsonPrimitive -> Refinement.Refined(FilledElement(element, emptySet()))
        }

    private fun fillItems(items: JsonArray): Refinement<FilledElement, QueryFileFailure> {
        val filled = mutableListOf<JsonElement>()
        val used = mutableSetOf<QueryParameterName>()
        for (item in items) {
            // Each parameter type gives one value, so no list takes one as an item.
            when (val value = fill(item) { false }) {
                is Refinement.Refined -> {
                    filled += value.value.element
                    used += value.value.used
                }
                is Refinement.Rejected -> return value
            }
        }
        val serializer = ListSerializer(JsonElement.serializer())
        return Refinement.Refined(FilledElement(Json.encodeToJsonElement(serializer, filled), used))
    }

    private fun fillUse(
        use: JsonObject,
        accepts: (QueryParameterType) -> Boolean,
    ): Refinement<FilledElement, QueryFileFailure> {
        val name =
            try {
                Json.decodeFromJsonElement(QueryParameterUse.serializer(), use).name
            } catch (_: SerializationException) {
                return Refinement.Rejected(QueryFileFailure.Malformed)
            }
        val bound = parameters[name] ?: return Refinement.Rejected(name.problem(QueryParameterProblem.UNDECLARED))
        return if (accepts(bound.type)) Refinement.Refined(FilledElement(JsonPrimitive(bound.value), setOf(name)))
        else Refinement.Rejected(name.problem(QueryParameterProblem.WRONG_FIELD))
    }
}

private fun QueryStepDocument.driftingInputs(): List<QueryFileFailure> =
    when (this) {
        is QueryStepDocument.Concat -> listOf(QueryFileFailure.IssuedReference)
        is QueryStepDocument.Join,
        is QueryStepDocument.Intersect,
        is QueryStepDocument.Union,
        is QueryStepDocument.Difference,
        is QueryStepDocument.Trace,
        is QueryStepDocument.Where,
        is QueryStepDocument.Related,
        is QueryStepDocument.Walk,
        QueryStepDocument.Distinct,
        is QueryStepDocument.ProjectBinding ->
            when (val right = setOperand()) {
                is QuerySetOperandDocument.Query -> driftingInputs(right.query.from, right.query.steps.values)
                is QueryFromDocument.Result -> listOf(QueryFileFailure.IssuedReference)
                null -> emptyList()
            }
    }

private fun driftingInputs(from: QueryFromDocument, steps: List<QueryStepDocument>): List<QueryFileFailure> =
    from.driftingInputs() + steps.flatMap(QueryStepDocument::driftingInputs)

/** An impact run starts at a producer seed, which one retained row issues. */
private fun QueryFromDocument.driftingInputs(): List<QueryFileFailure> =
    when (this) {
        is QueryFromDocument.References,
        is QueryFromDocument.Result,
        is QueryFromDocument.Impact -> listOf(QueryFileFailure.IssuedReference)
        is QueryFromDocument.Location -> listOf(QueryFileFailure.FileOffset)
        is QueryFromDocument.TextWord,
        is QueryFromDocument.Library,
        is QueryFromDocument.DeclarationKey,
        is QueryFromDocument.Symbols -> emptyList()
    }
