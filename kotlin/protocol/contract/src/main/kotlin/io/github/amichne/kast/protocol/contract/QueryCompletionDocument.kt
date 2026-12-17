@file:OptIn(ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import java.util.Collections
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonClassDiscriminator

/** Compiler-resolved source relationships; this model makes no runtime reachability claim. */
@Serializable
enum class QueryStaticModelDocument {
    COMPILER_RESOLVED_STATIC_V1,

    /** Compiler-resolved, with callback effects a workspace set declares where the compiler proves none. */
    COMPILER_RESOLVED_DECLARED_EFFECTS_V1,
}

/**
 * Completion proof retained with every admitted question. A declared-effects model always names its sets, and a static
 * model never does, so a set basis cannot be dropped from an answer that used one.
 */
@Serializable
data class QueryCompletionDocument(
    @kotlinx.serialization.Required
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionTypeDocument = QueryCompletionTypeDocument.COMPLETE_ONLY,
    @kotlinx.serialization.Required
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    val model: QueryStaticModelDocument = QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @ProtocolCollectionConstraint(maximumItems = MAX_DECLARED_EFFECT_SETS, uniqueItems = true)
    @SerialName("declared_effect_sets")
    val declaredEffectSets: BoundedProtocolList<QueryAppliedDeclaredEffectSetDocument> = NO_APPLIED_SETS,
) {
    init {
        val declaresEffects = model == QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1
        require(declaresEffects == declaredEffectSets.values.isNotEmpty()) {
            "A declared-effects completion names its sets, and a static completion names none"
        }
    }

    /** The union of two completion bases, as a stage that consumes both answers inherits it. */
    fun union(other: QueryCompletionDocument): QueryCompletionDocument =
        declaredEffects(declaredEffectSets.values + other.declaredEffectSets.values)

    /** The basis an answer reports: each applied set also names the rules its evidence used. */
    fun withRuleUses(uses: Collection<QueryCallbackEffectRuleUseDocument>): QueryCompletionDocument =
        declaredEffects(
            declaredEffectSets.values +
                uses.map { use ->
                    QueryAppliedDeclaredEffectSetDocument(
                        use.rule.set,
                        use.rule.version,
                        use.rule.sha256,
                        BoundedProtocolList.create(listOf(use.applied)).refinedOrDefect(),
                    )
                }
        )

    companion object {
        /** A completion basis for [sets]; with no sets this is the static model. */
        fun declaredEffects(sets: List<QueryAppliedDeclaredEffectSetDocument>): QueryCompletionDocument {
            val merged =
                sets
                    .groupBy { Triple(it.id, it.version, it.sha256) }
                    .map { (_, same) ->
                        same
                            .first()
                            .copy(
                                rules =
                                    BoundedProtocolList.create(
                                            same.flatMap { it.rules.values }.distinct().sortedWith(APPLIED_RULE_ORDER)
                                        )
                                        .refinedOrDefect()
                            )
                    }
                    .sortedWith(compareBy({ it.id.value }, { it.version.value }, { it.sha256.value }))
            if (merged.isEmpty()) return QueryCompletionDocument()
            return QueryCompletionDocument(
                model = QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1,
                declaredEffectSets = BoundedProtocolList.create(merged).refinedOrDefect(),
            )
        }
    }
}

/** One applied rule as evidence records it: the exact set rule, and the declaration it bound. */
data class QueryCallbackEffectRuleUseDocument(
    val rule: QueryCallbackEffectRuleReferenceDocument,
    val applied: QueryAppliedCallbackEffectRuleDocument,
)

private val NO_APPLIED_SETS: BoundedProtocolList<QueryAppliedDeclaredEffectSetDocument> =
    BoundedProtocolList.create(emptyList<QueryAppliedDeclaredEffectSetDocument>()).refinedOrDefect()

@Serializable
enum class QueryCompletionTypeDocument {
    COMPLETE_ONLY
}

@Serializable
enum class QueryCompletionUnsupportedReason {
    UNSUPPORTED_OUTPUT
}

@Serializable
enum class QueryCompletionUnprovenReason {
    INCOMPLETE_EXECUTION,
    ITEM_FAILURE,
    OMITTED_EVIDENCE,
    CALLBACK_GRAPH_UNPROVEN,
    INVESTIGATION_UNPROVEN,
    RETENTION_UNAVAILABLE,
}

@Serializable
enum class QueryCompletionRetentionFailure {
    UNAVAILABLE,
    CAPACITY_EXCEEDED,
}

/** Original coverage is independent of the policy rejection and cannot be relabeled as complete. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryCompletionCoverageDocument {
    @Serializable @SerialName("COMPLETE") data object Complete : QueryCompletionCoverageDocument

    @Serializable
    @SerialName("QUALIFIED")
    data class Qualified(
        val knownMinimum: ProtocolOffset,
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        val limitations: QueryCompletionLimitationsDocument,
        val progress: QueryQualifiedProgressDocument,
    ) : QueryCompletionCoverageDocument
}

sealed interface QueryCompletionEvidenceDocument {
    data class Retained(
        val result: QueryResultReference,
        val preview: BoundedProtocolList<QueryResultItemDocument>,
        val question: QueryQuestionDocument,
        val originalEvidenceSummary: QueryEvidenceSummaryState = QueryEvidenceSummaryState.Uncaptured,
    ) : QueryCompletionEvidenceDocument {
        /** Reading these rows preserves the original policy rejection and performs no semantic replay. */
        fun readRequest(): QueryRunRequest.ReadResult =
            when (val selected = question.output) {
                is QueryOutputDocument.Symbols -> QueryRunRequest.ReadResult.symbols(result, output = selected)
                QueryOutputDocument.Occurrences -> QueryRunRequest.ReadResult.occurrences(result)
                QueryOutputDocument.TraversalRecords -> QueryRunRequest.ReadResult.traversalRecords(result)
                QueryOutputDocument.BindingRows -> QueryRunRequest.ReadResult.bindingRows(result)
                QueryOutputDocument.ValuePaths -> QueryRunRequest.ReadResult.valuePaths(result)
                is QueryOutputDocument.ImpactWitness ->
                    QueryRunRequest.ReadResult.impactWitness(result, selected.section)
            }
    }

    data class Unavailable(
        val cause: QueryCompletionRetentionFailure,
        val originalEvidenceSummary: QueryEvidenceSummaryState = QueryEvidenceSummaryState.Uncaptured,
    ) : QueryCompletionEvidenceDocument
}

enum class QueryCompletionLimitationsFailure {
    EMPTY,
    NON_CANONICAL,
}

@Serializable(with = QueryCompletionLimitationsSerializer::class)
class QueryCompletionLimitationsDocument private constructor(val values: List<QueryLimitationDocument>) {
    companion object {
        fun from(
            raw: List<QueryLimitationDocument>
        ): Refinement<
            QueryCompletionLimitationsDocument,
            QueryCompletionLimitationsFailure,
        > =
            when {
                raw.isEmpty() -> Refinement.Rejected(QueryCompletionLimitationsFailure.EMPTY)
                raw != raw.distinct().sortedBy { it.ordinal } ->
                    Refinement.Rejected(QueryCompletionLimitationsFailure.NON_CANONICAL)
                else ->
                    Refinement.Refined(QueryCompletionLimitationsDocument(Collections.unmodifiableList(raw.toList())))
            }
    }

    override fun equals(other: Any?): Boolean = other is QueryCompletionLimitationsDocument && values == other.values

    override fun hashCode(): Int = values.hashCode()
}

internal object QueryCompletionLimitationsSerializer : KSerializer<QueryCompletionLimitationsDocument> {
    private val delegate = ListSerializer(QueryLimitationDocument.serializer())
    override val descriptor =
        annotatedDescriptor(
            delegate.descriptor,
            ProtocolCollectionConstraint(
                minimumItems = 1,
                maximumItems = QueryLimitationDocument.entries.size,
                uniqueItems = true,
            ),
        )

    override fun serialize(encoder: Encoder, value: QueryCompletionLimitationsDocument) =
        delegate.serialize(encoder, value.values)

    override fun deserialize(decoder: Decoder): QueryCompletionLimitationsDocument =
        when (val parsed = QueryCompletionLimitationsDocument.from(delegate.deserialize(decoder))) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> throw SerializationException("Completion limitations rejected ${parsed.failure}")
        }
}

/** Historical producer progress is retained independently; the rejected policy issues no resume transition. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryCompletionPolicyProgressDocument {
    @Serializable @SerialName("EVIDENCE_ONLY") data object EvidenceOnly : QueryCompletionPolicyProgressDocument
}

@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryResultInterpretationDocument {
    @Serializable @SerialName("QUERY_RESULT") data object QueryResult : QueryResultInterpretationDocument

    /** Complete source relationships preserve callback effects as evidence with explicit unresolved causes. */
    @Serializable
    @SerialName("SOURCE_RELATIONSHIPS")
    data class SourceRelationships(
        @kotlinx.serialization.Required
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
        val callbackEffects: QueryCallbackEffectInterpretationDocument =
            QueryCallbackEffectInterpretationDocument.EVIDENCE_ONLY
    ) : QueryResultInterpretationDocument

    @Serializable
    @SerialName("POLICY_REJECTED_EVIDENCE")
    data class EvidenceOnly(
        val model: QueryStaticModelDocument,
        val cause: QueryCompletionCauseDocument,
        val originalCoverage: QueryCompletionCoverageDocument,
    ) : QueryResultInterpretationDocument {
        val reason
            get() = cause.reason

        val callbackGraphFailure
            get() = (cause as? QueryCompletionCauseDocument.CallbackGraphUnproven)?.graphFailure
    }
}

@Serializable
enum class QueryCallbackEffectInterpretationDocument {
    EVIDENCE_ONLY
}

@Serializable
enum class QueryCallbackObservationOrigin {
    RELATION,
    WALK,
}

/** Exact position in retained result observation groups and their callback or callable list. */
@Serializable
data class QueryCallbackGraphFailureDocument(
    val cause: QueryCallbackGraphCauseDocument,
    val origin: QueryCallbackObservationOrigin,
    val group: ProtocolOffset,
    val observation: ProtocolOffset,
    val subject: QueryCallbackGraphSubjectDocument,
)

/** The list kind and exact source occurrence identify the first failed graph proof. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryCallbackGraphSubjectDocument {
    val occurrence: QueryCallbackGraphBoundaryDocument

    @Serializable
    @SerialName("CALLBACK")
    data class Callback(
        override val occurrence: QueryCallbackGraphBoundaryDocument,
        val body: QueryCallbackGraphBoundaryDocument,
    ) : QueryCallbackGraphSubjectDocument

    @Serializable
    @SerialName("CALLABLE")
    data class Callable(override val occurrence: QueryCallbackGraphBoundaryDocument) : QueryCallbackGraphSubjectDocument
}
