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
 * The proof model retained with every admitted question: the model its answer is complete under, the declared effect
 * sets it applied, and the weakest callback evidence it used. A declared-effects model always names its sets, and a
 * static model never does, so a set basis cannot be dropped from an answer that used one. For the same reason, a model
 * that names an applied rule always states [CallbackEvidenceClassDocument.DECLARED_RULE], and no other model does.
 */
@Serializable
data class QueryProofModelDocument(
    @kotlinx.serialization.Required
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    val id: QueryStaticModelDocument = QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @ProtocolCollectionConstraint(maximumItems = MAX_DECLARED_EFFECT_SETS, uniqueItems = true)
    @SerialName("declared_effect_sets")
    val declaredEffectSets: BoundedProtocolList<QueryAppliedDeclaredEffectSetDocument> = NO_APPLIED_SETS,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("weakest_callback_evidence")
    val weakestCallbackEvidence: WeakestCallbackEvidenceDocument = WeakestCallbackEvidenceDocument.Unused,
) {
    init {
        val declaresEffects = id == QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1
        require(declaresEffects == declaredEffectSets.values.isNotEmpty()) {
            "A declared-effects proof model names its sets, and a static proof model names none"
        }
        require(
            (weakestCallbackEvidence == DECLARED_RULE_EVIDENCE) ==
                declaredEffectSets.values.any { it.rules.values.isNotEmpty() }
        ) {
            "A proof model states declared-rule evidence exactly when it names an applied rule"
        }
    }

    /** The union of two proof models, as a stage that consumes both answers inherits it. */
    fun union(other: QueryProofModelDocument): QueryProofModelDocument =
        declaredEffects(
            declaredEffectSets.values + other.declaredEffectSets.values,
            weakestCallbackEvidence.and(other.weakestCallbackEvidence),
        )

    /** The basis an answer reports: its weakest callback evidence, and the rules that evidence used in each set. */
    fun withCallbackEvidence(evidence: QueryCallbackEvidenceDocument): QueryProofModelDocument =
        declaredEffects(
            declaredEffectSets.values +
                evidence.ruleUses.map { use ->
                    QueryAppliedDeclaredEffectSetDocument(
                        use.rule.set,
                        use.rule.version,
                        use.rule.sha256,
                        BoundedProtocolList.create(listOf(use.applied)).refinedOrDefect(),
                    )
                },
            weakestCallbackEvidence.and(evidence.weakest),
        )

    companion object {
        /** The proof model for [sets]; with no sets this is the static model. An applied rule is itself evidence. */
        fun declaredEffects(
            sets: List<QueryAppliedDeclaredEffectSetDocument>,
            evidence: WeakestCallbackEvidenceDocument = WeakestCallbackEvidenceDocument.Unused,
        ): QueryProofModelDocument {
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
            if (merged.isEmpty()) return QueryProofModelDocument(weakestCallbackEvidence = evidence)
            return QueryProofModelDocument(
                id = QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1,
                declaredEffectSets = BoundedProtocolList.create(merged).refinedOrDefect(),
                weakestCallbackEvidence =
                    if (merged.any { it.rules.values.isNotEmpty() }) DECLARED_RULE_EVIDENCE else evidence,
            )
        }
    }
}

/** One applied rule as evidence records it: the exact set rule, and the declaration it bound. */
data class QueryCallbackEffectRuleUseDocument(
    val rule: QueryCallbackEffectRuleReferenceDocument,
    val applied: QueryAppliedCallbackEffectRuleDocument,
)

/** What the evidence of one answer adds to its proof model: the weakest class, and each rule use. */
data class QueryCallbackEvidenceDocument(
    val weakest: WeakestCallbackEvidenceDocument,
    val ruleUses: List<QueryCallbackEffectRuleUseDocument>,
)

private val DECLARED_RULE_EVIDENCE =
    WeakestCallbackEvidenceDocument.Weakest(CallbackEvidenceClassDocument.DECLARED_RULE)

private val NO_APPLIED_SETS: BoundedProtocolList<QueryAppliedDeclaredEffectSetDocument> =
    BoundedProtocolList.create(emptyList<QueryAppliedDeclaredEffectSetDocument>()).refinedOrDefect()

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
    @SerialName("PARTIAL")
    data class Qualified(
        @SerialName("known_minimum") val knownMinimum: ProtocolOffset,
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        val limitations: QueryCompletionLimitationsDocument,
        val progress: QueryQualifiedProgressDocument,
    ) : QueryCompletionCoverageDocument
}

sealed interface QueryCompletionEvidenceDocument {
    /** [confirmedRows] counts every retained row; [preview] shows the first of them. */
    data class Retained(
        val result: QueryResultReference,
        val preview: BoundedProtocolList<QueryResultItemDocument>,
        val confirmedRows: ProtocolOffset,
        val question: QueryQuestionDocument,
        val originalEvidenceSummary: QueryEvidenceSummaryState = QueryEvidenceSummaryState.Uncaptured,
    ) : QueryCompletionEvidenceDocument {
        init {
            require(preview.values.size <= confirmedRows.value) {
                "A retained preview shows more rows than it retained"
            }
        }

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

    /**
     * The run accepts only a complete answer, and a hop knew before its read that its answer could not be complete. So
     * the run read nothing more and retained no row. [omissions] name each gap with its cause. The same request that
     * accepts a partial answer runs the read.
     */
    data class Refused(
        val omissions: BoundedProtocolList<QueryRelationOmissionDocument>,
        val originalEvidenceSummary: QueryEvidenceSummaryState = QueryEvidenceSummaryState.Uncaptured,
    ) : QueryCompletionEvidenceDocument {
        init {
            require(omissions.values.isNotEmpty()) { "A refusal names the gap that caused it" }
        }

        /** The next step: the same request, which now accepts a partial answer. */
        fun rerunRequest(refused: QueryRunRequest.Run): QueryRunRequest.Run =
            refused.copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
    }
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
        @SerialName("callback_effects")
        val callbackEffects: QueryCallbackEffectInterpretationDocument =
            QueryCallbackEffectInterpretationDocument.EVIDENCE_ONLY
    ) : QueryResultInterpretationDocument

    @Serializable
    @SerialName("POLICY_REJECTED_EVIDENCE")
    data class EvidenceOnly(
        val model: QueryStaticModelDocument,
        val cause: QueryCompletionCauseDocument,
        @SerialName("original_coverage") val originalCoverage: QueryCompletionCoverageDocument,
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
