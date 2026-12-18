@file:OptIn(ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable
enum class SymbolDiscoveryMatchDocument {
    @SerialName("fuzzy") FUZZY,
    @SerialName("exact-name") EXACT_NAME,
}

/** Whether a name search read local declarations; the question states it on every answer. */
@Serializable
enum class QueryLocalDeclarationsDocument {
    @SerialName("include") INCLUDE,
    @SerialName("exclude") EXCLUDE,
}

@Serializable
enum class QueryDeclarationKindDocument {
    @SerialName("class") CLASS,
    @SerialName("constructor") CONSTRUCTOR,
    @SerialName("enum-entry") ENUM_ENTRY,
    @SerialName("function") FUNCTION,
    @SerialName("property") PROPERTY,
    @SerialName("type-alias") TYPE_ALIAS,
}

@Serializable
enum class QueryContainmentDocument {
    @SerialName("direct") DIRECT,
    @SerialName("descendants") DESCENDANTS,
}

@Serializable
sealed interface QueryMatchDocument {
    @Serializable @SerialName("all") data object All : QueryMatchDocument

    @Serializable
    @SerialName("name")
    data class Name(
        @ProtocolStringConstraint(maximumLength = 256) val text: ProtocolText,
        val matching: SymbolDiscoveryMatchDocument,
        val locals: QueryLocalDeclarationsDocument,
    ) : QueryMatchDocument

    @Serializable
    @SerialName("TEXT_WORD")
    data class TextWord(
        @ProtocolStringConstraint(pattern = "^[A-Za-z_][A-Za-z0-9_]*$", maximumLength = 256) val word: ProtocolText
    ) : QueryMatchDocument
}

@Serializable
data class QueryDirectoryScopeDocument(
    @ProtocolStringConstraint(pattern = "^(?:\\.|(?!/)(?!.*(?:^|/)(?:\\.|\\.\\.)(?:/|$))(?!.*//)[^\\x00-\\x1F\\x7F]+)$")
    val path: ProtocolText,
    val containment: QueryContainmentDocument,
)

@Serializable
data class QueryPackageScopeDocument(
    @ProtocolStringConstraint(pattern = "^(?!.*\\.(?:[0-9.]|$))[A-Za-z_][A-Za-z0-9_.]*$") val name: ProtocolText,
    val containment: QueryContainmentDocument,
)

/** Intersected source-set, directory, and semantic-package discovery domain. */
@Serializable
data class QueryScopeDocument(
    @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
    val sourceSets: BoundedProtocolList<ProtocolText>? = null,
    val directory: QueryDirectoryScopeDocument?,
    val packageName: QueryPackageScopeDocument?,
)

@Serializable
data class QueryDiscoveryDocument(
    val match: QueryMatchDocument,
    val scope: QueryScopeDocument,
    @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
    @ProtocolAllowedValues("class", "constructor", "enum-entry", "function", "property", "type-alias")
    val declarationKinds: BoundedProtocolList<QueryDeclarationKindDocument>,
)

@Serializable
@JsonClassDiscriminator("kind")
sealed interface QueryReferenceDocument {
    val token: ProtocolText

    @Serializable
    @SerialName("exact-symbol")
    data class ExactSymbol(override val token: ProtocolText) : QueryReferenceDocument
}

/** Inputs that can be composed after a query has started. Discovery is a source only. */
@Serializable sealed interface QueryCompositionInputDocument

@Serializable
sealed interface QueryFromDocument {
    @Serializable
    @SerialName("IMPACT")
    data class Impact(val investigation: QueryImpactSourceDocument) : QueryFromDocument

    /** Case-sensitive indexed whole-word discovery projected to exact containing declarations. */
    @Serializable
    @SerialName("TEXT_WORD")
    data class TextWord(
        @ProtocolStringConstraint(pattern = "^[A-Za-z_][A-Za-z0-9_]*$", maximumLength = 256) val word: ProtocolText,
        val scope: QueryScopeDocument,
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        @ProtocolAllowedValues("class", "enum-entry", "function", "property", "type-alias")
        val declarationKinds: BoundedProtocolList<QueryDeclarationKindDocument>,
    ) : QueryFromDocument

    /**
     * Compiled declarations with one exact name in one dependency package. Request decoding enforces both grammars; the
     * repeated question schema states only the shape.
     */
    @Serializable
    @SerialName("library")
    data class Library(val name: ProtocolText, @SerialName("package") val packageName: ProtocolText) : QueryFromDocument

    /** The nearest named declaration containing a UTF-16 offset in a workspace-relative file. */
    @Serializable
    @SerialName("location")
    data class Location(
        val file: ProtocolText,
        val offset: ProtocolOffset,
    ) : QueryFromDocument

    @Serializable
    @SerialName("symbols")
    data class Symbols(
        val match: QueryMatchDocument,
        val scope: QueryScopeDocument,
        @ProtocolCollectionConstraint(minimumItems = 1, uniqueItems = true)
        @ProtocolAllowedValues("class", "constructor", "enum-entry", "function", "property", "type-alias")
        val declarationKinds: BoundedProtocolList<QueryDeclarationKindDocument>,
    ) : QueryFromDocument {
        constructor(
            discovery: QueryDiscoveryDocument
        ) : this(
            discovery.match,
            discovery.scope,
            discovery.declarationKinds,
        )

        val discovery: QueryDiscoveryDocument
            get() = QueryDiscoveryDocument(match, scope, declarationKinds)
    }

    @Serializable
    @SerialName("references")
    data class References(
        @ProtocolCollectionConstraint(minimumItems = 1)
        val values: BoundedProtocolList<QueryReferenceDocument.ExactSymbol>
    ) : QueryFromDocument, QueryCompositionInputDocument

    @Serializable
    @SerialName("result")
    data class Result(
        val reference: QueryResultReference,
        @ProtocolCollectionConstraint(uniqueItems = true)
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("row_ids")
        val rowIds: BoundedProtocolList<QueryResultRowReference>? = null,
    ) : QueryFromDocument, QueryCompositionInputDocument
}

@Serializable
enum class QueryExecutionKindDocument {
    @SerialName("exhaustive") EXHAUSTIVE
}

@Serializable
enum class QueryExecutionBudgetDocument {
    @SerialName("interactive") INTERACTIVE
}

@Serializable
data class QueryExecutionDocument(
    val kind: QueryExecutionKindDocument,
    val budget: QueryExecutionBudgetDocument,
)

@Serializable
enum class QueryRetentionModeDocument {
    @SerialName("discard") DISCARD,
    @SerialName("retain") RETAIN,
}

@Serializable
enum class QueryExecutionModeDocument {
    BOUNDED,
    RUNNER_CONTROLLED,
}

/** The completeness that the reader of a run accepts. */
@Serializable
enum class QueryAcceptedCompletenessDocument {
    /** Only a complete answer. A run that is known to be partial before its read refuses at once and reads nothing. */
    @SerialName("complete") COMPLETE,
    /** A partial answer too. The read runs, and its confirmed rows never prove that a use is absent. */
    @SerialName("partial") PARTIAL,
}

/** Each action carries exactly the input needed for that transition. */
@Serializable
@JsonClassDiscriminator("action")
sealed interface QueryRunRequest : OperationRequest {
    val executionBudget: ExecutionBudgetDocument?

    /** Semantic transition compatibility is established by plan admission. */
    @Serializable(with = QueryRunActionSerializer::class)
    @KeepGeneratedSerializer
    @SerialName("run")
    data class Run(
        val from: QueryFromDocument,
        val steps: BoundedProtocolList<QueryStepDocument>,
        val output: QueryOutputDocument,
        val execution: QueryExecutionDocument,
        val retention: QueryRetentionModeDocument = QueryRetentionModeDocument.DISCARD,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("execution_budget")
        override val executionBudget: ExecutionBudgetDocument? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("execution_mode")
        val executionMode: QueryExecutionModeDocument = QueryExecutionModeDocument.BOUNDED,
        /** Absent applies no declared effect set and leaves the answer unchanged. */
        @EncodeDefault(EncodeDefault.Mode.NEVER) val declaredEffects: QueryDeclaredEffectSetsDocument? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("accepted_completeness")
        val acceptedCompleteness: QueryAcceptedCompletenessDocument = QueryAcceptedCompletenessDocument.COMPLETE,
        /**
         * The completion basis the Host admitted for this run: the selected sets and the bases of every retained result
         * it reads. It never crosses the wire, so a decoded request is always static until Host admission.
         */
        @kotlinx.serialization.Transient val completionBasis: QueryProofModelDocument = QueryProofModelDocument(),
    ) : QueryRunRequest

    @Serializable
    @SerialName("resume")
    data class Resume(
        val continuation: QueryExecutionContinuation,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("execution_budget")
        override val executionBudget: ExecutionBudgetDocument? = null,
    ) : QueryRunRequest

    @Serializable
    @SerialName("read-result")
    @ConsistentCopyVisibility
    data class ReadResult
    private constructor(
        val result: QueryResultReference,
        val cursor: QueryResultCursor = QueryResultCursor.Start,
        val output: QueryOutputDocument,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("execution_budget")
        override val executionBudget: ExecutionBudgetDocument? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("evidence_cursor")
        @ProtocolIntegerConstraint(minimum = 0, maximum = 1_000_000)
        val evidenceCursor: QueryEvidenceCursor? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val detail: QueryEntryDetailSelectorDocument? = null,
    ) : QueryRunRequest {
        fun detailPresentation(rowCount: QueryResultCursor): ReadResult =
            when (detail?.target) {
                QueryEntryDetailTarget.ROW -> copy(cursor = detail.ordinal, evidenceCursor = QueryEvidenceCursor.Start)
                QueryEntryDetailTarget.EVIDENCE ->
                    copy(
                        cursor = rowCount,
                        evidenceCursor =
                            (QueryEvidenceCursor.parse(detail.ordinal.value)
                                    as io.github.amichne.kast.kernel.Refinement.Refined)
                                .value,
                    )
                null -> this
            }

        companion object {
            fun detail(
                result: QueryResultReference,
                selector: QueryEntryDetailSelectorDocument,
                output: QueryOutputDocument,
                executionBudget: ExecutionBudgetDocument? = null,
            ): ReadResult = ReadResult(result, selector.ordinal, output, executionBudget, detail = selector)

            fun symbols(
                result: QueryResultReference,
                cursor: QueryResultCursor = QueryResultCursor.Start,
                output: QueryOutputDocument.Symbols,
                executionBudget: ExecutionBudgetDocument? = null,
                evidenceCursor: QueryEvidenceCursor? = null,
            ): ReadResult = ReadResult(result, cursor, output, executionBudget, evidenceCursor)

            fun occurrences(
                result: QueryResultReference,
                cursor: QueryResultCursor = QueryResultCursor.Start,
                executionBudget: ExecutionBudgetDocument? = null,
                evidenceCursor: QueryEvidenceCursor? = null,
            ): ReadResult = ReadResult(result, cursor, QueryOutputDocument.Occurrences, executionBudget, evidenceCursor)

            fun traversalRecords(
                result: QueryResultReference,
                cursor: QueryResultCursor = QueryResultCursor.Start,
                executionBudget: ExecutionBudgetDocument? = null,
                evidenceCursor: QueryEvidenceCursor? = null,
            ): ReadResult =
                ReadResult(result, cursor, QueryOutputDocument.TraversalRecords, executionBudget, evidenceCursor)

            fun bindingRows(
                result: QueryResultReference,
                cursor: QueryResultCursor = QueryResultCursor.Start,
                executionBudget: ExecutionBudgetDocument? = null,
                evidenceCursor: QueryEvidenceCursor? = null,
            ): ReadResult = ReadResult(result, cursor, QueryOutputDocument.BindingRows, executionBudget, evidenceCursor)

            fun impactWitness(
                result: QueryResultReference,
                section: ImpactWitnessSectionDocument,
                cursor: QueryResultCursor = QueryResultCursor.Start,
                executionBudget: ExecutionBudgetDocument? = null,
                evidenceCursor: QueryEvidenceCursor? = null,
            ): ReadResult =
                ReadResult(result, cursor, QueryOutputDocument.ImpactWitness(section), executionBudget, evidenceCursor)

            fun valuePaths(
                result: QueryResultReference,
                cursor: QueryResultCursor = QueryResultCursor.Start,
                executionBudget: ExecutionBudgetDocument? = null,
                evidenceCursor: QueryEvidenceCursor? = null,
            ): ReadResult = ReadResult(result, cursor, QueryOutputDocument.ValuePaths, executionBudget, evidenceCursor)
        }
    }
}

@Serializable
enum class QueryExactFailureDocument {
    WORKSPACE_NOT_READY,
    WORKSPACE_ROOT_MISMATCH,
    STALE_GENERATION,
    SCOPE_REJECTED,
    WORKSPACE_INDEX_UNAVAILABLE,
    STALE_LOCATION,
    OUTSIDE_SCOPE,
    AMBIGUOUS_DECLARATION,
    UNSUPPORTED_DECLARATION,
    COMPILER_IDENTITY_UNAVAILABLE,
    DECLARATION_MOVED_OR_CHANGED,
    COMPILER_CONTRACT_VIOLATION,
}

@Serializable
enum class QueryPredicateFailureDocument {
    PREDICATE_UNPROVEN,
    WORKSPACE_NOT_READY,
    WORKSPACE_ROOT_MISMATCH,
    STALE_GENERATION,
    SOURCE_STATE_MISMATCH,
    CANDIDATE_STALE,
    SOURCE_SELECTOR_STALE,
    SOURCE_SNAPSHOT_MISMATCH,
    SOURCE_UNAVAILABLE,
    DOCUMENT_DIRTY,
    PSI_DOCUMENT_UNCOMMITTED,
    OUTSIDE_SOURCE_SCOPE,
    ANCHOR_NOT_FOUND,
    AMBIGUOUS_ANCHOR,
    REGION_NOT_APPLICABLE,
    REGION_ABSENT,
    COMPILER_ANALYSIS_UNAVAILABLE,
    CONTRACT_VIOLATION,
}

@Serializable
enum class QueryRelationFailureDocument {
    WORKSPACE_NOT_READY,
    WORKSPACE_ROOT_MISMATCH,
    STALE_GENERATION,
    SCOPE_REJECTED,
    SCOPE_SOURCE_SET_NOT_IN_MODEL,
    SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
    SCOPE_DIRECTORY_ABSENT,
    WORKSPACE_INDEX_UNAVAILABLE,
    STALE_SELECTOR,
    OUTSIDE_SCOPE,
    AMBIGUOUS_SUBJECT,
    UNSUPPORTED_SUBJECT,
    COMPILER_IDENTITY_UNAVAILABLE,
    CONTINUATION_CURSOR_MOVED,
    COMPILER_CONTRACT_VIOLATION,
    COMPILER_RUNTIME_FAILURE,
    COMPILER_LINKAGE_FAILURE,
}

data class QueryRunResult(
    val question: QueryQuestionDocument,
    val items: BoundedProtocolList<QueryResultItemDocument>,
    val failures: BoundedProtocolList<QueryItemFailureDocument>,
    val omissions: BoundedProtocolList<QueryRelationOmissionDocument> = QueryRelationOmissionDocument.Empty,
    val walkObservations: BoundedProtocolList<QueryWalkObservationDocument> = QueryWalkObservationDocument.Empty,
    val referenceObservations: BoundedProtocolList<RelationReferenceOccurrenceDocument> = EmptyReferenceObservations,
    val discoveryObservations: BoundedProtocolList<QueryDiscoveryObservationDocument> =
        QueryDiscoveryObservationDocument.Empty,
    val relationObservations: BoundedProtocolList<QueryRelationObservationDocument> =
        QueryRelationObservationDocument.Empty,
    val retention: QueryResultRetention = QueryResultRetention.NotRequested,
    val nextCursor: QueryResultCursor? = null,
    val executionBudget: ExecutionBudgetReport? = null,
    val referenceAcquisitions: ReadReferenceAcquisitions? = null,
    /** Detached presentation metadata; not a wire field or a new semantic result count. */
    val presentationOrigin: QueryKnownMinimum? = null,
    /** Offset proof for a retained presentation; never serialized or inferred from a successor cursor. */
    val presentationWindow: QueryRetainedPresentationWindow? = null,
    val impactAccounting: ImpactAccountingDocument = ImpactAccountingDocument.NotApplicable,
    val invocation: QueryInvocationDocument? = null,
    val evidenceWindow: QueryEvidenceWindowDocument? = null,
    val interpretation: QueryResultInterpretationDocument = QueryResultInterpretationDocument.QueryResult,
    /** Current retained selection. Legacy SYMBOLS documents without this fact keep full presentation. */
    val presentationOutput: QueryOutputDocument? = null,
    val deferredEvidence: BoundedProtocolList<QueryDeferredDetailDocument> =
        (BoundedProtocolList.create(emptyList<QueryDeferredDetailDocument>())
                as io.github.amichne.kast.kernel.Refinement.Refined)
            .value,
    val detail: QueryEntryDetailDocument? = null,
    /** Request-only selection, consumed by the hosted serializer after retained authority admission. */
    val detailSelection: QueryEntryDetailSelectorDocument? = null,
    val originalEvidenceSummary: QueryEvidenceSummaryState = QueryEvidenceSummaryState.Uncaptured,
) : OperationResult

@Serializable
enum class QuerySourceRejectionReason {
    UNSUPPORTED_DECLARATION_KIND
}

@Serializable
enum class QueryReferenceRejectionReason {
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
    WRONG_KIND,
    MALFORMED,
    INCOMPATIBLE_WORKSPACE,
    STALE_GENERATION,
    STALE_AUTHORITY,
    INCOMPATIBLE_AUTHORITY,
    INCOMPATIBLE_REFERENCE_VERSION,
}
