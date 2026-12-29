package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Capture happens before presentation selection. Later copies preserve this original fact. */
@Serializable
sealed interface QueryEvidenceSummaryState {
    @Serializable @SerialName("UNCAPTURED") data object Uncaptured : QueryEvidenceSummaryState

    @Serializable
    @SerialName("CAPTURED")
    data class Captured(val summary: QueryOriginalEvidenceSummaryDocument) : QueryEvidenceSummaryState
}

@Serializable
enum class QueryEvidenceFailureKind {
    REFINEMENT,
    EXACT_REFERENCE,
    PREDICATE,
    SOURCE,
    SOURCE_ENUMERATION_INCOMPLETE,
    RELATION,
    WALK,
    FACTS,
}

@Serializable
enum class QueryEvidenceWalkFailureKind {
    ONE_HOP,
    REQUIRED_EVIDENCE_UNAVAILABLE,
    REQUIRED_EVIDENCE_STALE,
    READER_CONTRACT_VIOLATION,
    TRAVERSAL_CONTRACT_VIOLATION,
}

/** Finite reason sets summarize original evidence. Counts do not certify delivery of its full detail. */
@Serializable
data class QueryOriginalEvidenceSummaryDocument(
    @SerialName("failure_count") val failureCount: ProtocolOffset,
    @SerialName("omission_count") val omissionCount: ProtocolOffset,
    @SerialName("evidence_count") val evidenceCount: ProtocolOffset,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("failure_kinds")
    val failureKinds: BoundedProtocolList<QueryEvidenceFailureKind> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("omission_reasons")
    val omissionReasons: BoundedProtocolList<RelationLimitationDocument> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("refinement_reasons")
    val refinementReasons: BoundedProtocolList<QueryExactFailureDocument> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("exact_reasons")
    val exactReasons: BoundedProtocolList<QueryExactFailureDocument> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("predicate_reasons")
    val predicateReasons: BoundedProtocolList<QueryPredicateFailureDocument> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("source_reasons")
    val sourceReasons: BoundedProtocolList<QuerySourceFailureDocument> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("source_limitations")
    val sourceLimitations: BoundedProtocolList<SourceReadLimitationDocument> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("relation_reasons")
    val relationReasons: BoundedProtocolList<QueryRelationFailureDocument> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("walk_one_hop_reasons")
    val walkOneHopReasons: BoundedProtocolList<QueryRelationFailureDocument> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("walk_reasons")
    val walkReasons: BoundedProtocolList<QueryEvidenceWalkFailureKind> = finite(emptyList()),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("first_unproven_callback")
    val firstUnprovenCallback: QueryCallbackGraphCauseDocument? = null,
    /**
     * Distinct call occurrences that the named-caller policy excluded because they run inside a stored lambda. Each
     * remains in `callback_observations`; it is not a caller row, so a caller list is not a call-site list.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("excluded_callback_calls")
    val excludedCallbackCalls: ProtocolOffset = offset(0),
    /**
     * The callable references to a callers subject that no caller row credits, each with its reason. A reference that
     * an inline call runs in place is a caller row, so it is not here.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("callable_references")
    val callableReferences: QueryCallableReferences = QueryCallableReferences.None,
    /** Where the omissions are, so that a reader can inspect them without another read. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("omission_samples")
    val omissionSamples: QueryOmissionSamplesDocument = QueryOmissionSamplesDocument.None,
    /** The libraries that left an omission without a location. The first one of each omission is here. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("unreadable_libraries")
    val unreadableLibraries: BoundedProtocolList<QueryUnreadableLibraryDocument> = unreadable(emptyList()),
    /** The library declarations that the source answer leaves out. They are resolved, so they are not omissions. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("library_declarations")
    val libraryDeclarations: QueryLibraryDeclarations = QueryLibraryDeclarations.None,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("facts_reasons")
    val factsReasons: BoundedProtocolList<QueryFactsFailureDocument> = finite(emptyList()),
) {
    companion object {
        /**
         * The summary of a result's documents. A callable reference's reason needs the completion proof that only the
         * engine runs, so this summary lists no callable references.
         */
        fun from(result: QueryRunResult): QueryOriginalEvidenceSummaryDocument {
            val failures = result.failures.values
            val walks = failures.filterIsInstance<QueryItemFailureDocument.Walk>().map { it.reason }
            val callbacks =
                result.relationObservations.values.flatMap { it.callbackObservations.values } +
                    result.walkObservations.values.flatMap { it.callbackObservations.values }.map { it.observation }
            return QueryOriginalEvidenceSummaryDocument(
                failureCount = offset(failures.size),
                omissionCount = offset(result.omissions.values.size),
                evidenceCount = offset(result.presentationUnitCount - result.items.values.size),
                failureKinds = finite(failures.map { it.summaryKind() }),
                omissionReasons = finite(result.omissions.values.map { it.evidence.reason }),
                refinementReasons =
                    finite(failures.filterIsInstance<QueryItemFailureDocument.Refinement>().map { it.reason }),
                exactReasons =
                    finite(failures.filterIsInstance<QueryItemFailureDocument.ExactReference>().map { it.reason }),
                predicateReasons =
                    finite(failures.filterIsInstance<QueryItemFailureDocument.Predicate>().map { it.reason }),
                sourceReasons = finite(failures.filterIsInstance<QueryItemFailureDocument.Source>().map { it.reason }),
                sourceLimitations =
                    finite(
                        failures.filterIsInstance<QueryItemFailureDocument.SourceEnumerationIncomplete>().flatMap {
                            it.qualification.limitations
                        }
                    ),
                relationReasons =
                    finite(failures.filterIsInstance<QueryItemFailureDocument.Relation>().map { it.reason }),
                walkOneHopReasons = finite(walks.filterIsInstance<QueryWalkFailureDocument.OneHop>().map { it.reason }),
                walkReasons = finite(walks.map { it.summaryKind() }),
                firstUnprovenCallback =
                    callbacks
                        .map { it.navigation }
                        .filterIsInstance<QueryCallbackNavigationDocument.Unproven>()
                        .firstOrNull()
                        ?.cause,
                excludedCallbackCalls =
                    offset(
                        callbacks
                            .filter { it.namedPolicy is QueryCallbackNamedPolicyDocument.Excluded }
                            .map { it.occurrence }
                            .distinct()
                            .size
                    ),
                omissionSamples = omissionSamples(result.omissions.values),
                unreadableLibraries =
                    unreadable(result.omissions.values.mapNotNull { it.evidence.unreadableLibrary() }),
                factsReasons = finite(failures.filterIsInstance<QueryItemFailureDocument.Facts>().map { it.reason }),
            )
        }

        /** The distinct [libraries], in the order of their modules. */
        fun unreadable(
            libraries: List<QueryUnreadableLibraryDocument>
        ): BoundedProtocolList<QueryUnreadableLibraryDocument> {
            val ordered = libraries.distinct().sortedWith(compareBy({ it.module.value }, { it.library.value }))
            return when (val bounded = BoundedProtocolList.create(ordered)) {
                is Refinement.Refined -> bounded.value
                is Refinement.Rejected -> error("The libraries of bounded omissions exceeded the protocol limit")
            }
        }

        /** One sample for each located omission; the samples document keeps its own bound. */
        private fun omissionSamples(omissions: List<QueryRelationOmissionDocument>): QueryOmissionSamplesDocument =
            QueryOmissionSamplesDocument.of(
                unsampled = omissions.sumOf { it.evidence.unsampled },
                samples =
                    omissions.flatMap { omission ->
                        omission.evidence.samples.locations.values.map { location ->
                            QueryOmissionSampleDocument(
                                location.file,
                                location.range.startInclusive,
                                location.range.endExclusive,
                                omission.evidence.reason,
                            )
                        }
                    },
            )
    }
}

val QueryRunResult.originalEvidenceSummaryDocument: QueryOriginalEvidenceSummaryDocument?
    get() =
        when (val state = originalEvidenceSummary) {
            QueryEvidenceSummaryState.Uncaptured -> null
            is QueryEvidenceSummaryState.Captured -> state.summary
        }

private fun RelationOmissionDocument.unreadableLibrary(): QueryUnreadableLibraryDocument? =
    when (val named = cause) {
        is RelationOmissionCauseDocument.UnreadableLibrary ->
            QueryUnreadableLibraryDocument(named.module, named.library)
        is RelationOmissionCauseDocument.ConventionSearch,
        RelationOmissionCauseDocument.Unattributed -> null
    }

private fun QueryItemFailureDocument.summaryKind(): QueryEvidenceFailureKind =
    when (this) {
        is QueryItemFailureDocument.Refinement -> QueryEvidenceFailureKind.REFINEMENT
        is QueryItemFailureDocument.ExactReference -> QueryEvidenceFailureKind.EXACT_REFERENCE
        is QueryItemFailureDocument.Predicate -> QueryEvidenceFailureKind.PREDICATE
        is QueryItemFailureDocument.Source -> QueryEvidenceFailureKind.SOURCE
        is QueryItemFailureDocument.SourceEnumerationIncomplete ->
            QueryEvidenceFailureKind.SOURCE_ENUMERATION_INCOMPLETE
        is QueryItemFailureDocument.Relation -> QueryEvidenceFailureKind.RELATION
        is QueryItemFailureDocument.Walk -> QueryEvidenceFailureKind.WALK
        is QueryItemFailureDocument.Facts -> QueryEvidenceFailureKind.FACTS
    }

private fun QueryWalkFailureDocument.summaryKind(): QueryEvidenceWalkFailureKind =
    when (this) {
        is QueryWalkFailureDocument.OneHop -> QueryEvidenceWalkFailureKind.ONE_HOP
        QueryWalkFailureDocument.RequiredEvidenceUnavailable ->
            QueryEvidenceWalkFailureKind.REQUIRED_EVIDENCE_UNAVAILABLE
        QueryWalkFailureDocument.RequiredEvidenceStale -> QueryEvidenceWalkFailureKind.REQUIRED_EVIDENCE_STALE
        QueryWalkFailureDocument.ReaderContractViolation -> QueryEvidenceWalkFailureKind.READER_CONTRACT_VIOLATION
        QueryWalkFailureDocument.TraversalContractViolation -> QueryEvidenceWalkFailureKind.TRAVERSAL_CONTRACT_VIOLATION
    }

private fun offset(value: Int): ProtocolOffset =
    when (val parsed = ProtocolOffset.parse(value)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("A bounded evidence count lost its offset proof")
    }

private fun <T : Enum<T>> finite(values: List<T>): BoundedProtocolList<T> =
    when (val parsed = BoundedProtocolList.create(values.distinct().sortedBy { it.ordinal })) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("A closed enum set exceeded the protocol collection limit")
    }
