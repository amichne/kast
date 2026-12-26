@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Parser exceptions carry only finite authored evidence, never parser messages or request bytes. */
class SourceRequestSerializationException(val failure: SourceReadCause) :
    SerializationException("Source request rejected")

/** Physical ingress for SOURCE only. The returned request retains the generated DTO's refined values. */
object SourceRequestIngress {
    fun decode(element: JsonElement, json: Json): Refinement<SourceReadRequest, SourceReadCause> =
        decodeWithPolicy(element, json, SourceEntityLimitPolicy.CANONICAL)

    private fun decodeWithPolicy(
        element: JsonElement,
        json: Json,
        policy: SourceEntityLimitPolicy,
    ): Refinement<SourceReadRequest, SourceReadCause> =
        try {
            val root = sourceRoot(element)
            if ("symbol" in root) return Refinement.Refined(decodeSimpleSource(root, json))
            validateSourceAnchor(root)
            validateSourceRegion(root)
            validateSourceEntities(root)
            if (
                policy == SourceEntityLimitPolicy.PUBLIC &&
                    "entity_limit" in root &&
                    ((root["entities"] as? JsonObject)?.get("type") as? JsonPrimitive)?.content == "NONE"
            ) {
                rejectSourceField(SourceRequestPath.ENTITY_LIMIT, SourceRequestRule.ENTITY_LIMIT_NOT_APPLICABLE)
            }
            validateSourceText(root)
            validateSourceLimits(root)
            if ("page" in root) validateSourcePage(root)
            validateSourceExecutionBudget(root)
            if ("format" in root) {
                val _ =
                    sourceChoice(
                        root,
                        "format",
                        SourceRequestPath.FORMAT,
                        SourceRequestRule.FORMAT,
                        listOf("COMPACT", "EXPANDED"),
                    )
            }
            val result =
                try {
                    json.decodeFromJsonElement(SourceReadRequest.generatedSerializer(), element)
                } catch (_: SerializationException) {
                    throw SourceRequestSerializationException(
                        SourceReadFailureDetail.InternalContractFailure(SourceInternalObligation.REQUEST_REFINEMENT)
                    )
                }
            Refinement.Refined(result)
        } catch (failure: SourceRequestSerializationException) {
            Refinement.Rejected(failure.failure)
        }
}

private fun validateSourceLimits(root: JsonObject) {
    if ("entity_limit" in root)
        sourceNumber(
            root,
            "entity_limit",
            SourceRequestPath.ENTITY_LIMIT,
            1,
            MAX_SOURCE_READ_ENTITY_LIMIT.toLong(),
            SourceRequestRule.ENTITY_COUNT,
        )
    if ("text_byte_limit" in root)
        sourceNumber(
            root,
            "text_byte_limit",
            SourceRequestPath.TEXT_BYTE_LIMIT,
            1,
            Long.MAX_VALUE,
            SourceRequestRule.BYTE_COUNT,
        )
}

private enum class SourceEntityLimitPolicy {
    CANONICAL,
    PUBLIC,
}

private fun validateSourceAnchor(root: JsonObject) {
    val anchor = sourceObjectAt(sourceRequired(root, "anchor", SourceRequestPath.ANCHOR), SourceRequestPath.ANCHOR)
    sourceFields(anchor, SourceRequestPath.ANCHOR, setOf("type", "selector"))
    val role =
        sourceChoice(
            anchor,
            "type",
            SourceRequestPath.ANCHOR_TYPE,
            SourceRequestRule.ANCHOR_TYPE,
            listOf("CANDIDATE", "SYMBOL", "SYMBOL_SNAPSHOT", "SOURCE"),
        )
    val selector =
        sourceString(
            sourceRequired(anchor, "selector", SourceRequestPath.ANCHOR_SELECTOR),
            SourceRequestPath.ANCHOR_SELECTOR,
        )
    val text =
        when (val value = ProtocolText.parse(selector)) {
            is Refinement.Refined -> value.value
            is Refinement.Rejected ->
                throw SourceRequestSerializationException(
                    SourceReadFailureDetail.ReferenceRejected(role.role(), SourceReferenceFailure.MALFORMED)
                )
        }
    validateAnchorFamily(text, role)
}

private fun validateAnchorFamily(text: ProtocolText, role: String) {
    when (val family = SourceReadAnchorDocument.admit(text)) {
        is Refinement.Rejected ->
            throw SourceRequestSerializationException(
                SourceReadFailureDetail.ReferenceRejected(
                    role.role(),
                    when (family.failure) {
                        SourceReadAnchorDocumentFailure.UNKNOWN_TOKEN_FAMILY,
                        SourceReadAnchorDocumentFailure.INVALID_TOKEN_STRUCTURE -> SourceReferenceFailure.MALFORMED
                        SourceReadAnchorDocumentFailure.INVALID_PAYLOAD_ENCODING ->
                            SourceReferenceFailure.INVALID_PAYLOAD_ENCODING
                        SourceReadAnchorDocumentFailure.PAYLOAD_DIGEST_MISMATCH ->
                            SourceReferenceFailure.PAYLOAD_DIGEST_MISMATCH
                    },
                )
            )
        is Refinement.Refined -> {
            val actual =
                when (family.value) {
                    is SourceReadAnchorDocument.Candidate -> "CANDIDATE"
                    is SourceReadAnchorDocument.Symbol,
                    is SourceReadAnchorDocument.SnapshotSymbol -> "SYMBOL"
                    is SourceReadAnchorDocument.Source -> "SOURCE"
                }
            val requestedFamily = if (role == "SYMBOL_SNAPSHOT") "SYMBOL" else role
            if (requestedFamily != actual)
                throw SourceRequestSerializationException(
                    SourceReadFailureDetail.ReferenceRejected(role.role(), SourceReferenceFailure.WRONG_FAMILY)
                )
        }
    }
}

private fun validateSourceRegion(root: JsonObject) {
    val region = sourceObjectAt(sourceRequired(root, "region", SourceRequestPath.REGION), SourceRequestPath.REGION)
    when (
        sourceChoice(
            region,
            "type",
            SourceRequestPath.REGION_TYPE,
            SourceRequestRule.REGION_TYPE,
            listOf("ANCHOR", "BODY", "FILE", "ENCLOSING"),
        )
    ) {
        "BODY" -> {
            sourceFields(region, SourceRequestPath.REGION, setOf("type", "kind"))
            val _ =
                sourceChoice(
                    region,
                    "kind",
                    SourceRequestPath.REGION_KIND,
                    SourceRequestRule.BODY_KIND,
                    listOf("CALLABLE", "CLASS"),
                )
        }
        "ENCLOSING" -> {
            sourceFields(region, SourceRequestPath.REGION, setOf("type", "kind"))
            val _ =
                sourceChoice(
                    region,
                    "kind",
                    SourceRequestPath.REGION_KIND,
                    SourceRequestRule.ENCLOSING_KIND,
                    listOf("DECLARATION", "CALLABLE_BODY", "CLASS_BODY"),
                )
        }
        else -> sourceFields(region, SourceRequestPath.REGION, setOf("type"))
    }
}

private fun validateSourceEntities(root: JsonObject) {
    val entities =
        sourceObjectAt(sourceRequired(root, "entities", SourceRequestPath.ENTITIES), SourceRequestPath.ENTITIES)
    when (
        sourceChoice(
            entities,
            "type",
            SourceRequestPath.ENTITIES_TYPE,
            SourceRequestRule.ENTITY_SELECTION_TYPE,
            listOf("NONE", "MATCHING"),
        )
    ) {
        "NONE" -> sourceFields(entities, SourceRequestPath.ENTITIES, setOf("type"))
        else -> {
            sourceFields(entities, SourceRequestPath.ENTITIES, setOf("type", "containment", "filters"))
            val _ =
                sourceChoice(
                    entities,
                    "containment",
                    SourceRequestPath.CONTAINMENT,
                    SourceRequestRule.CONTAINMENT,
                    listOf("DIRECT", "DESCENDANTS"),
                )
            validateSourceFilters(entities)
        }
    }
}

private fun validateSourceFilters(entities: JsonObject) {
    val filters = sourceArray(sourceRequired(entities, "filters", SourceRequestPath.FILTERS), SourceRequestPath.FILTERS)
    if (filters.size !in 1..MAX_SOURCE_FILTERS)
        rejectSourceField(SourceRequestPath.FILTERS, SourceRequestRule.FILTER_COUNT)
    val families = mutableSetOf<String>()

    filters.forEachIndexed { index, value ->
        val filter = sourceObjectAt(value, SourceRequestPath.FILTERS, index)
        val family =
            sourceChoice(
                filter,
                "type",
                SourceRequestPath.FILTER_TYPE,
                SourceRequestRule.FILTER_TYPE,
                listOf("DECLARATION", "PARAMETERS", "CALLS", "REFERENCES"),
                index,
            )
        if (!families.add(family))
            rejectSourceField(SourceRequestPath.FILTER_TYPE, SourceRequestRule.UNIQUE_FILTER_FAMILIES, index)
        if (family == "DECLARATION") validateDeclarationFilter(filter, index)
        else sourceFields(filter, SourceRequestPath.FILTERS, setOf("type"), index)
    }
}

private fun validateDeclarationFilter(filter: JsonObject, index: Int) {
    sourceFields(filter, SourceRequestPath.FILTERS, setOf("type", "kinds", "visibility"), index)
    sourceChoices(
        filter,
        "kinds",
        SourceRequestPath.DECLARATION_KINDS,
        SourceRequestRule.DECLARATION_KIND,
        listOf("CLASSLIKE", "CONSTRUCTOR", "ENUM_ENTRY", "FUNCTION", "PROPERTY", "TYPE_ALIAS"),
        index,
    )
    validateSourceVisibility(filter, index)
}

private fun validateSourceVisibility(filter: JsonObject, index: Int) {
    val visibility =
        sourceObjectAt(
            sourceRequired(filter, "visibility", SourceRequestPath.VISIBILITY, index),
            SourceRequestPath.VISIBILITY,
            index,
        )
    when (
        sourceChoice(
            visibility,
            "type",
            SourceRequestPath.VISIBILITY_TYPE,
            SourceRequestRule.VISIBILITY_TYPE,
            listOf("ANY", "EXACT"),
            index,
        )
    ) {
        "ANY" -> sourceFields(visibility, SourceRequestPath.VISIBILITY, setOf("type"), index)
        else -> {
            sourceFields(visibility, SourceRequestPath.VISIBILITY, setOf("type", "values"), index)
            sourceChoices(
                visibility,
                "values",
                SourceRequestPath.VISIBILITY_VALUES,
                SourceRequestRule.VISIBILITY,
                listOf("PUBLIC", "PROTECTED", "INTERNAL", "PRIVATE", "LOCAL"),
                index,
            )
        }
    }
}

private fun validateSourceText(root: JsonObject) {
    val projection = sourceObjectAt(sourceRequired(root, "text", SourceRequestPath.TEXT), SourceRequestPath.TEXT)
    when (
        sourceChoice(
            projection,
            "type",
            SourceRequestPath.TEXT_TYPE,
            SourceRequestRule.TEXT_TYPE,
            listOf("COMPLETE", "NONE", "WINDOW", "EXCERPT"),
        )
    ) {
        "WINDOW" -> {
            sourceFields(projection, SourceRequestPath.TEXT, setOf("type", "before_lines", "after_lines"))
            sourceNumber(
                projection,
                "before_lines",
                SourceRequestPath.BEFORE_LINES,
                0,
                MAX_SOURCE_READ_LINE_COUNT.toLong(),
                SourceRequestRule.LINE_COUNT,
            )
            sourceNumber(
                projection,
                "after_lines",
                SourceRequestPath.AFTER_LINES,
                0,
                MAX_SOURCE_READ_LINE_COUNT.toLong(),
                SourceRequestRule.LINE_COUNT,
            )
        }
        "EXCERPT" -> {
            sourceFields(projection, SourceRequestPath.TEXT, setOf("type", "max_lines"))
            sourceNumber(
                projection,
                "max_lines",
                SourceRequestPath.MAX_LINES,
                1,
                MAX_SOURCE_READ_LINE_COUNT.toLong(),
                SourceRequestRule.POSITIVE_LINE_COUNT,
            )
        }
        else -> sourceFields(projection, SourceRequestPath.TEXT, setOf("type"))
    }
}

private fun validateSourcePage(root: JsonObject) {
    val page = sourceObjectAt(sourceRequired(root, "page", SourceRequestPath.PAGE), SourceRequestPath.PAGE)
    when (
        sourceChoice(
            page,
            "type",
            SourceRequestPath.PAGE_TYPE,
            SourceRequestRule.PAGE_TYPE,
            listOf("FIRST", "CONTINUE"),
        )
    ) {
        "FIRST" -> sourceFields(page, SourceRequestPath.PAGE, setOf("type"))
        else -> {
            sourceFields(page, SourceRequestPath.PAGE, setOf("type", "continuation"))
            val token =
                sourceString(
                    sourceRequired(page, "continuation", SourceRequestPath.CONTINUATION),
                    SourceRequestPath.CONTINUATION,
                )
            if (!isSourceContinuationSyntax(token))
                rejectSourceField(SourceRequestPath.CONTINUATION, SourceRequestRule.CONTINUATION_FORMAT)
        }
    }
}

private fun String.role(): SourceReferenceRole =
    when (this) {
        "CANDIDATE" -> SourceReferenceRole.CANDIDATE
        "SYMBOL",
        "SYMBOL_SNAPSHOT" -> SourceReferenceRole.SYMBOL
        else -> SourceReferenceRole.SOURCE
    }
