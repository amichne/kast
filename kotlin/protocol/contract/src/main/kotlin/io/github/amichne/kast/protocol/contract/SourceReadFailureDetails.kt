@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

/** A source cause cannot contain an admission wrapper or erase its finite diagnostic evidence. */
@Serializable(with = SourceReadCauseSerializer::class) sealed interface SourceReadCause : SourceReadFailure

@Serializable
@kotlinx.serialization.json.JsonClassDiscriminator("type")
sealed interface SourceReadFailureDetail : SourceReadCause {
    @Serializable
    @SerialName("REQUEST_REJECTED")
    data class RequestRejected(val field: SourceRequestField, val reason: SourceRequestRule) : SourceReadFailureDetail {
        @kotlinx.serialization.Required
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
        val expected: SourceRequestExpectation = reason.expectation(field.path)
    }

    @Serializable
    @SerialName("REFERENCE_REJECTED")
    data class ReferenceRejected
    private constructor(
        val role: SourceReferenceRole,
        val reason: SourceReferenceFailure,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("authority_mismatch")
        val authorityMismatch: ReferenceAuthorityMismatch? = null,
    ) : SourceReadFailureDetail {
        constructor(role: SourceReferenceRole, reason: SourceReferenceFailure) : this(role, reason, null)

        companion object {
            fun staleAuthority(role: SourceReferenceRole, mismatch: ReferenceAuthorityMismatch): ReferenceRejected =
                ReferenceRejected(role, SourceReferenceFailure.STALE_AUTHORITY, mismatch)
        }
    }

    @Serializable
    @SerialName("INTERNAL_CONTRACT_FAILURE")
    data class InternalContractFailure(val obligation: SourceInternalObligation) : SourceReadFailureDetail
}

/** Field identity contains only authored paths and a bounded filter index, never caller text. */
@Serializable
data class SourceRequestField(
    val path: SourceRequestPath,
    val index: SourceFilterIndex? = null,
    @SerialName("element_index") val elementIndex: SourceValueIndex? = null,
)

@Serializable
enum class SourceRequestPath {
    @SerialName("$") DOCUMENT,
    SYMBOL,
    ANCHOR,
    @SerialName("anchor.type") ANCHOR_TYPE,
    @SerialName("anchor.selector") ANCHOR_SELECTOR,
    REGION,
    @SerialName("region.type") REGION_TYPE,
    @SerialName("region.kind") REGION_KIND,
    ENTITIES,
    @SerialName("entities.type") ENTITIES_TYPE,
    @SerialName("entities.containment") CONTAINMENT,
    @SerialName("entities.filters") FILTERS,
    @SerialName("entities.filters[].type") FILTER_TYPE,
    @SerialName("entities.filters[].kinds") DECLARATION_KINDS,
    @SerialName("entities.filters[].visibility") VISIBILITY,
    @SerialName("entities.filters[].visibility.type") VISIBILITY_TYPE,
    @SerialName("entities.filters[].visibility.values") VISIBILITY_VALUES,
    TEXT,
    @SerialName("text.type") TEXT_TYPE,
    @SerialName("text.before_lines") BEFORE_LINES,
    @SerialName("text.after_lines") AFTER_LINES,
    @SerialName("text.max_lines") MAX_LINES,
    ENTITY_LIMIT,
    TEXT_BYTE_LIMIT,
    PAGE,
    @SerialName("page.type") PAGE_TYPE,
    @SerialName("page.continuation") CONTINUATION,
    FORMAT,
    EXECUTION_BUDGET,
    @SerialName("execution_budget.max_elapsed_ms") BUDGET_ELAPSED,
    @SerialName("execution_budget.max_work_units") BUDGET_WORK,
    @SerialName("execution_budget.max_results") BUDGET_RESULTS,
    @SerialName("execution_budget.max_returned_bytes") BUDGET_BYTES,
}

@Serializable(with = SourceFilterIndexSerializer::class)
@JvmInline
value class SourceFilterIndex private constructor(val value: Int) {
    companion object {
        fun parse(value: Int): io.github.amichne.kast.kernel.Refinement<SourceFilterIndex, SourceRequestRule> =
            if (value in 0 until MAX_SOURCE_FILTERS)
                io.github.amichne.kast.kernel.Refinement.Refined(SourceFilterIndex(value))
            else io.github.amichne.kast.kernel.Refinement.Rejected(SourceRequestRule.FILTER_COUNT)
    }
}

internal object SourceFilterIndexSerializer :
    RefiningIntSerializer<SourceFilterIndex>(
        serialName = "io.github.amichne.kast.protocol.contract.SourceFilterIndex",
        minimum = 0,
        maximum = 3,
    ) {
    override fun raw(value: SourceFilterIndex): Int = value.value

    override fun refine(raw: Int): io.github.amichne.kast.kernel.Refinement<SourceFilterIndex, *> =
        SourceFilterIndex.parse(raw)
}

@Serializable(with = SourceValueIndexSerializer::class)
@JvmInline
value class SourceValueIndex private constructor(val value: Int) {
    companion object {
        fun parse(value: Int): io.github.amichne.kast.kernel.Refinement<SourceValueIndex, SourceRequestRule> =
            if (value in SourceDeclarationKindDocument.entries.indices)
                io.github.amichne.kast.kernel.Refinement.Refined(SourceValueIndex(value))
            else io.github.amichne.kast.kernel.Refinement.Rejected(SourceRequestRule.NONEMPTY_UNIQUE_VALUES)
    }
}

internal object SourceValueIndexSerializer :
    RefiningIntSerializer<SourceValueIndex>(
        serialName = "io.github.amichne.kast.protocol.contract.SourceValueIndex",
        minimum = 0,
        maximum = 4,
    ) {
    override fun raw(value: SourceValueIndex): Int = value.value

    override fun refine(raw: Int): io.github.amichne.kast.kernel.Refinement<SourceValueIndex, *> =
        SourceValueIndex.parse(raw)
}

@Serializable
enum class SourceRequestRule {
    REQUIRED,
    OBJECT_REQUIRED,
    STRING_REQUIRED,
    INTEGER_REQUIRED,
    ARRAY_REQUIRED,
    UNKNOWN_FIELD,
    INVALID_JSON,
    ANCHOR_TYPE,
    REGION_TYPE,
    BODY_KIND,
    ENCLOSING_KIND,
    ENTITY_SELECTION_TYPE,
    CONTAINMENT,
    FILTER_TYPE,
    DECLARATION_KIND,
    VISIBILITY_TYPE,
    VISIBILITY,
    TEXT_TYPE,
    PAGE_TYPE,
    FORMAT,
    @SerialName("LINE_COUNT_0_TO_1000") LINE_COUNT,
    @SerialName("LINE_COUNT_1_TO_1000") POSITIVE_LINE_COUNT,
    @SerialName("ENTITY_COUNT_1_TO_1000") ENTITY_COUNT,
    ENTITY_LIMIT_NOT_APPLICABLE,
    @SerialName("POSITIVE_BYTE_COUNT") BYTE_COUNT,
    @SerialName("FILTER_COUNT_1_TO_4") FILTER_COUNT,
    NONEMPTY_UNIQUE_VALUES,
    UNIQUE_FILTER_FAMILIES,
    CONTINUATION_FORMAT,
    EXECUTION_BUDGET,
}

@Serializable
enum class SourceReferenceRole {
    CANDIDATE,
    SYMBOL,
    SOURCE,
    CONTINUATION,
}

@Serializable
enum class SourceReferenceFailure {
    REVALIDATION_WRONG_KIND,
    REVALIDATION_UNRETAINED,
    REVALIDATION_EXPIRED,
    REVALIDATION_CAPACITY,
    REVALIDATION_WORK_LIMIT_REACHED,
    REVALIDATION_TIME_LIMIT_REACHED,
    REVALIDATION_RETIRED,
    REVALIDATION_CAPTURE_UNAVAILABLE,
    REVALIDATION_WORKSPACE_MISMATCH,
    REVALIDATION_OWNER_MISMATCH,
    REVALIDATION_WORKSPACE_NOT_READY,
    REVALIDATION_BASIS_MOVED,
    REVALIDATION_CONTENT_CHANGED,
    REVALIDATION_CONTENT_UNCOMMITTED,
    REVALIDATION_SCOPE_REJECTED,
    REVALIDATION_DECLARATION_MISSING,
    REVALIDATION_UNSUPPORTED_DECLARATION,
    REVALIDATION_AMBIGUOUS,
    REVALIDATION_COMPILER_IDENTITY_CHANGED,
    REVALIDATION_COMPILER_UNAVAILABLE,
    WRONG_FAMILY,
    MALFORMED,
    INVALID_PAYLOAD_ENCODING,
    PAYLOAD_DIGEST_MISMATCH,
    INVALID_DOCUMENT,
    FOREIGN_WORKSPACE,
    INCOMPATIBLE_AUTHORITY,
    STALE_AUTHORITY,
    UNSUPPORTED_VERSION,
    LIVE_AUTHORITY_REQUIRED,
    UNAVAILABLE,
    TOKEN_TOO_LONG,
    SNAPSHOT_REJECTED,
    SELECTOR_REJECTED,
    SELECTOR_TOO_DEEP,
}

@Serializable
enum class SourceInternalObligation {
    CONTEXT_LEASE,
    SNAPSHOT_CONTEXT,
    SNAPSHOT_SCOPE,
    ANCHOR_SNAPSHOT,
    DECLARATION_VISIBILITY,
    REQUEST_REFINEMENT,
    RESULT_PROJECTION,
    QUALIFICATION_PROJECTION,
    PROVIDER_CONTRACT,
}

/** Legacy finite conditions retain their encoding; new causes are disjoint typed objects. */
object SourceReadCauseSerializer : KSerializer<SourceReadCause> {
    override val descriptor = buildClassSerialDescriptor("SourceReadCause")

    override fun serialize(encoder: Encoder, value: SourceReadCause) {
        when (value) {
            is SourceReadRejection -> encoder.encodeSerializableValue(SourceReadRejection.serializer(), value)
            is SourceReadFailureDetail -> encoder.encodeSerializableValue(SourceReadFailureDetail.serializer(), value)
        }
    }

    override fun deserialize(decoder: Decoder): SourceReadCause {
        val json = decoder as? JsonDecoder ?: throw SerializationException("Source causes require JSON")
        val element = json.decodeJsonElement()
        val cause =
            if (element is JsonPrimitive) json.json.decodeFromJsonElement(SourceReadRejection.serializer(), element)
            else json.json.decodeFromJsonElement(SourceReadFailureDetail.serializer(), element)
        if (
            cause is SourceReadFailureDetail.RequestRejected &&
                cause.expected != cause.reason.expectation(cause.field.path)
        )
            throw SerializationException("Contradictory source request expectation")
        return cause.requireConsistentAuthority()
    }
}

private fun SourceReadCause.requireConsistentAuthority(): SourceReadCause {
    if (
        this is SourceReadFailureDetail.ReferenceRejected &&
            authorityMismatch != null &&
            reason != SourceReferenceFailure.STALE_AUTHORITY
    )
        throw SerializationException("Authority mismatch needs a stale authority rejection")
    return this
}

/** Static alternatives and bounds are safe to publish even for malicious inputs. */
@Serializable
@kotlinx.serialization.json.JsonClassDiscriminator("type")
sealed interface SourceRequestExpectation {
    @Serializable @SerialName("RULE") data object Rule : SourceRequestExpectation

    @Serializable
    @SerialName("ALTERNATIVES")
    data class Alternatives(
        @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = 6, uniqueItems = true) val values: List<String>
    ) : SourceRequestExpectation

    @Serializable
    @SerialName("BOUNDS")
    data class Bounds(val minimum: Long, val maximum: Long) : SourceRequestExpectation
}

private fun SourceRequestRule.expectation(): SourceRequestExpectation =
    when (this) {
        SourceRequestRule.ANCHOR_TYPE ->
            SourceRequestExpectation.Alternatives(listOf("CANDIDATE", "SYMBOL", "SYMBOL_SNAPSHOT", "SOURCE"))
        SourceRequestRule.REGION_TYPE ->
            SourceRequestExpectation.Alternatives(listOf("ANCHOR", "BODY", "FILE", "ENCLOSING"))
        SourceRequestRule.BODY_KIND -> SourceRequestExpectation.Alternatives(listOf("CALLABLE", "CLASS"))
        SourceRequestRule.ENCLOSING_KIND ->
            SourceRequestExpectation.Alternatives(listOf("DECLARATION", "CALLABLE_BODY", "CLASS_BODY"))
        SourceRequestRule.ENTITY_SELECTION_TYPE -> SourceRequestExpectation.Alternatives(listOf("NONE", "MATCHING"))
        SourceRequestRule.CONTAINMENT -> SourceRequestExpectation.Alternatives(listOf("DIRECT", "DESCENDANTS"))
        SourceRequestRule.FILTER_TYPE ->
            SourceRequestExpectation.Alternatives(listOf("DECLARATION", "PARAMETERS", "CALLS", "REFERENCES"))
        SourceRequestRule.DECLARATION_KIND ->
            SourceRequestExpectation.Alternatives(
                listOf("CLASSLIKE", "CONSTRUCTOR", "ENUM_ENTRY", "FUNCTION", "PROPERTY", "TYPE_ALIAS")
            )
        SourceRequestRule.VISIBILITY_TYPE -> SourceRequestExpectation.Alternatives(listOf("ANY", "EXACT"))
        SourceRequestRule.VISIBILITY ->
            SourceRequestExpectation.Alternatives(listOf("PUBLIC", "PROTECTED", "INTERNAL", "PRIVATE", "LOCAL"))
        SourceRequestRule.TEXT_TYPE ->
            SourceRequestExpectation.Alternatives(listOf("COMPLETE", "NONE", "WINDOW", "EXCERPT"))
        SourceRequestRule.PAGE_TYPE -> SourceRequestExpectation.Alternatives(listOf("FIRST", "CONTINUE"))
        SourceRequestRule.FORMAT -> SourceRequestExpectation.Alternatives(listOf("EXPANDED", "COMPACT"))
        SourceRequestRule.LINE_COUNT -> SourceRequestExpectation.Bounds(0, MAX_SOURCE_READ_LINE_COUNT.toLong())
        SourceRequestRule.POSITIVE_LINE_COUNT -> SourceRequestExpectation.Bounds(1, MAX_SOURCE_READ_LINE_COUNT.toLong())
        SourceRequestRule.ENTITY_COUNT -> SourceRequestExpectation.Bounds(1, MAX_SOURCE_READ_ENTITY_LIMIT.toLong())
        SourceRequestRule.ENTITY_LIMIT_NOT_APPLICABLE -> SourceRequestExpectation.Rule
        SourceRequestRule.BYTE_COUNT -> SourceRequestExpectation.Bounds(1, Long.MAX_VALUE)
        SourceRequestRule.FILTER_COUNT -> SourceRequestExpectation.Bounds(1, MAX_SOURCE_FILTERS.toLong())
        SourceRequestRule.REQUIRED,
        SourceRequestRule.OBJECT_REQUIRED,
        SourceRequestRule.STRING_REQUIRED,
        SourceRequestRule.INTEGER_REQUIRED,
        SourceRequestRule.ARRAY_REQUIRED,
        SourceRequestRule.UNKNOWN_FIELD,
        SourceRequestRule.INVALID_JSON,
        SourceRequestRule.NONEMPTY_UNIQUE_VALUES,
        SourceRequestRule.UNIQUE_FILTER_FAMILIES,
        SourceRequestRule.CONTINUATION_FORMAT,
        SourceRequestRule.EXECUTION_BUDGET -> SourceRequestExpectation.Rule
    }

private fun SourceRequestRule.expectation(path: SourceRequestPath): SourceRequestExpectation {
    if (this == SourceRequestRule.ENTITY_LIMIT_NOT_APPLICABLE) return SourceRequestExpectation.Rule
    val own = expectation()
    if (own != SourceRequestExpectation.Rule) return own
    return when (path) {
        SourceRequestPath.ANCHOR_TYPE -> SourceRequestRule.ANCHOR_TYPE.expectation()
        SourceRequestPath.REGION_TYPE -> SourceRequestRule.REGION_TYPE.expectation()
        SourceRequestPath.ENTITIES_TYPE -> SourceRequestRule.ENTITY_SELECTION_TYPE.expectation()
        SourceRequestPath.CONTAINMENT -> SourceRequestRule.CONTAINMENT.expectation()
        SourceRequestPath.FILTER_TYPE -> SourceRequestRule.FILTER_TYPE.expectation()
        SourceRequestPath.DECLARATION_KINDS -> SourceRequestRule.DECLARATION_KIND.expectation()
        SourceRequestPath.VISIBILITY_TYPE -> SourceRequestRule.VISIBILITY_TYPE.expectation()
        SourceRequestPath.VISIBILITY_VALUES -> SourceRequestRule.VISIBILITY.expectation()
        SourceRequestPath.TEXT_TYPE -> SourceRequestRule.TEXT_TYPE.expectation()
        SourceRequestPath.BEFORE_LINES,
        SourceRequestPath.AFTER_LINES -> SourceRequestRule.LINE_COUNT.expectation()
        SourceRequestPath.MAX_LINES -> SourceRequestRule.POSITIVE_LINE_COUNT.expectation()
        SourceRequestPath.BUDGET_ELAPSED,
        SourceRequestPath.BUDGET_WORK,
        SourceRequestPath.BUDGET_BYTES -> SourceRequestExpectation.Bounds(1, Long.MAX_VALUE)
        SourceRequestPath.BUDGET_RESULTS -> SourceRequestExpectation.Bounds(1, Int.MAX_VALUE.toLong())
        SourceRequestPath.ENTITY_LIMIT -> SourceRequestRule.ENTITY_COUNT.expectation()
        SourceRequestPath.TEXT_BYTE_LIMIT -> SourceRequestRule.BYTE_COUNT.expectation()
        SourceRequestPath.PAGE_TYPE -> SourceRequestRule.PAGE_TYPE.expectation()
        SourceRequestPath.FORMAT -> SourceRequestRule.FORMAT.expectation()
        SourceRequestPath.FILTERS -> SourceRequestRule.FILTER_COUNT.expectation()
        else -> SourceRequestExpectation.Rule
    }
}

internal const val MAX_SOURCE_FILTERS = 4
