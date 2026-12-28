@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class QueryRunResultWireDocument(
    @SerialName("original_evidence_summary_state")
    val originalEvidenceSummary: io.github.amichne.kast.protocol.contract.QueryEvidenceSummaryState,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("deferred_evidence")
    val deferredEvidence: List<io.github.amichne.kast.protocol.contract.QueryDeferredDetailDocument> = emptyList(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val detail: io.github.amichne.kast.protocol.contract.QueryEntryDetailDocument? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("detail_selection")
    val detailSelection: io.github.amichne.kast.protocol.contract.QueryEntryDetailSelectorDocument? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val interpretation: io.github.amichne.kast.protocol.contract.QueryResultInterpretationDocument =
        io.github.amichne.kast.protocol.contract.QueryResultInterpretationDocument.QueryResult,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val invocation: io.github.amichne.kast.protocol.contract.QueryInvocationDocument? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("evidence_window")
    val evidenceWindow: io.github.amichne.kast.protocol.contract.QueryEvidenceWindowDocument? = null,
    val question: io.github.amichne.kast.protocol.contract.QueryQuestionDocument,
    @SerialName("impact_accounting")
    val impactAccounting: io.github.amichne.kast.protocol.contract.ImpactAccountingDocument,
    val items: List<QueryResultItemWireDocument>,
    val failures: List<QueryItemFailureWireDocument>,
    val omissions: List<QueryRelationOmissionWireDocument>,
    @SerialName("walk_observations") val walkObservations: List<QueryWalkObservationWireDocument>,
    @SerialName("reference_observations")
    val referenceObservations: List<RelationReferenceOccurrenceWireDocument> = emptyList(),
    @SerialName("discovery_observations")
    val discoveryObservations: List<io.github.amichne.kast.protocol.contract.QueryDiscoveryObservationDocument> =
        emptyList(),
    @SerialName("relation_observations")
    val relationObservations: List<QueryRelationObservationWireDocument> = emptyList(),
    val retention: io.github.amichne.kast.protocol.contract.QueryResultRetention,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("next_cursor")
    val nextCursor: io.github.amichne.kast.protocol.contract.QueryResultCursor? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("execution_budget")
    val executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetReport? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @kotlinx.serialization.SerialName("reference_acquisitions")
    val referenceAcquisitions: io.github.amichne.kast.protocol.contract.ReadReferenceAcquisitions? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("presentation_output")
    val presentationOutput: io.github.amichne.kast.protocol.contract.QueryOutputDocument? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("presentation_window")
    val presentationWindow: QueryRetainedPresentationWindowWireDocument? = null,
)

@Serializable
internal enum class QueryExecutionRejectionWireDocument {
    RESULT_UNAVAILABLE,
    RESULT_STALE_BASIS,
    RESULT_ROW_UNAVAILABLE,
    RESULT_CURSOR_OUT_OF_RANGE,
    EVIDENCE_CURSOR_OUT_OF_RANGE,
    RESULT_FIELD_UNAVAILABLE,
    TEXT_MATCH_LIMIT_EXCEEDED,
    RIGHT_INPUT_INCOMPLETE,
    UNKNOWN_BINDING_NAME,
    OUTPUT_KIND_MISMATCH,
    CONTINUATION_UNAVAILABLE,
    CONTINUATION_MISMATCH,
    CONTINUATION_STALE_BASIS,
    CONTINUATION_IN_USE,
    CONTINUATION_CAPACITY_EXCEEDED,
    CONTINUATION_OWNER_RETIRED,
    CONTINUATION_CLAIM_UNAVAILABLE,
    CONTINUATION_EXPIRED,
    CONTINUATION_EVICTED,
    CONTINUATION_DEPENDENCY_UNAVAILABLE,
    PUBLISHED_PAGE_MISMATCH,
    NON_ADVANCING_CONTINUATION,
    REQUEST_REJECTED,
    DISCOVERY_REJECTED,
    DISCOVERY_SOURCE_SET_NOT_IN_MODEL,
    DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
    DISCOVERY_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS,
    DISCOVERY_DIRECTORY_ABSENT,
    DISCOVERY_SOURCE_ROOT_NOT_IMPORTED,
    DISCOVERY_NAME_COMPILER_GENERATED,
    REFERENCE_STALE,
    INVOCATION_TIME_LIMIT,
    INVOCATION_WORK_LIMIT,
    INVOCATION_RETAINED_BYTES_LIMIT,
    INVOCATION_CANCELLED,
    BUDGET_REJECTED,
    PREDICATE_CLASS_ABSENT,
    PREDICATE_CLASS_NOT_CANONICAL,
    PREDICATE_CLASS_UNPROVEN,
    RELATION_SEED_EMPTY,
    INTERNAL_CONTRACT_VIOLATION,
}

@Serializable
internal data class QueryRunQualificationWireDocument(
    @SerialName("known_minimum") val knownMinimum: Int,
    val limitations: List<QueryLimitationWireDocument>,
    val progress: io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument,
)

@Serializable
internal enum class QueryLimitationWireDocument {
    RESULT_LIMIT_REACHED,
    BYTE_LIMIT_REACHED,
    WORK_LIMIT_REACHED,
    TIME_LIMIT_REACHED,
    DISCOVERY_INCOMPLETE,
    REFINEMENT_INCOMPLETE,
    VISIBILITY_INCOMPLETE,
    SOURCE_INCOMPLETE,
    FACTS_INCOMPLETE,
    RELATION_INCOMPLETE,
    TRAVERSAL_INCOMPLETE,
    ROW_SELECTION_INCOMPLETE,
    IMPACT_COVERAGE_UNPROVEN,
    RETENTION_LIMIT_REACHED,
    EXECUTION_INCOMPLETE,
    STATIC_MODEL_UNPROVEN,
}
