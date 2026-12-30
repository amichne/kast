package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferences
import io.github.amichne.kast.protocol.contract.QueryEvidenceFailureKind
import io.github.amichne.kast.protocol.contract.QueryEvidenceWalkFailureKind
import io.github.amichne.kast.protocol.contract.QueryExactFailureDocument
import io.github.amichne.kast.protocol.contract.QueryLibraryDeclarations
import io.github.amichne.kast.protocol.contract.QueryOmissionSampleDocument
import io.github.amichne.kast.protocol.contract.QueryOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.QueryOriginalEvidenceSummaryDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateFailureDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QuerySourceFailureDocument
import io.github.amichne.kast.protocol.contract.QueryUnreadableLibraryDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.SourceReadLimitationDocument
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryRelationObservation
import io.github.amichne.kast.query.contract.QueryRelationOmission
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QuerySourceFailure
import io.github.amichne.kast.relation.contract.CallbackNamedCallPolicy
import io.github.amichne.kast.relation.contract.CallbackRow
import io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow
import io.github.amichne.kast.relation.contract.RelationCallableTarget
import io.github.amichne.kast.relation.contract.RelationCallbackObservation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOmissionCause
import io.github.amichne.kast.relation.contract.RelationScopeExclusionReason
import io.github.amichne.kast.relation.contract.callbackRow
import io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.traversal.contract.TraversalRejection

/** Pure metadata over original facts, before presentation selection or issued-reference effects. */
internal fun QueryResult.originalEvidenceSummary(request: QueryRunRequest.Run): QueryOriginalEvidenceSummaryDocument {
    val sourceFailures = failures.filterIsInstance<QueryItemFailure.Source>().map { it.reason }
    val walks = failures.filterIsInstance<QueryItemFailure.Walk>().map { it.reason }
    val callbacks = callbackObservations()
    val completion = QueryCallbackCompletion.from(QueryQuestionDocument.from(request))
    return QueryOriginalEvidenceSummaryDocument(
        failureCount = summaryOffset(failures.size),
        omissionCount = summaryOffset(omissions.size),
        evidenceCount = summaryOffset(evidenceCount()),
        failureKinds = finite(failures.map { it.summaryKind() }),
        omissionReasons = finite(omissions.map { RelationLimitationDocument.valueOf(it.evidence.reason.name) }),
        refinementReasons = finite(failures.refinementReasons()),
        exactReasons = finite(failures.exactReasons()),
        predicateReasons = finite(failures.predicateReasons()),
        sourceReasons = finite(sourceFailures.sourceReasons()),
        sourceLimitations = finite(sourceFailures.sourceLimitations()),
        relationReasons =
            finite(
                failures.filterIsInstance<QueryItemFailure.Relation>().map {
                    it.reason.document()
                }
            ),
        walkOneHopReasons =
            finite(
                walks.filterIsInstance<TraversalRejection.OneHopRejected>().map {
                    it.reason.document()
                }
            ),
        walkReasons = finite(walks.map { it.summaryKind() }),
        firstUnprovenCallback =
            if (completion == QueryCallbackCompletion.SOURCE_RELATIONSHIPS)
                callbacks.firstNotNullOfOrNull { it.unprovenNavigationCause() }
            else null,
        excludedCallbackCalls = summaryOffset(callbacks.excludedCallCount()),
        callableReferences =
            QueryCallableReferences.of(relationObservations.flatMap { it.callableReferences(completion) }),
        omissionSamples = omissionSamples(omissions, discoveryObservations.flatMap { it.unreadSources }),
        unreadableLibraries = QueryOriginalEvidenceSummaryDocument.unreadable(omissions.mapNotNull { it.unreadable() }),
        libraryDeclarations = QueryLibraryDeclarations.of(libraryNames()),
        factsReasons = finite(failures.filterIsInstance<QueryItemFailure.Facts>().map { it.reason.document() }),
    )
}

private fun List<QueryItemFailure>.refinementReasons(): List<QueryExactFailureDocument> =
    filterIsInstance<QueryItemFailure.Refinement>().map { QueryExactFailureDocument.valueOf(it.reason.name) }

private fun List<QueryItemFailure>.exactReasons(): List<QueryExactFailureDocument> =
    filterIsInstance<QueryItemFailure.ExactReference>().map { QueryExactFailureDocument.valueOf(it.reason.name) }

private fun List<QuerySourceFailure>.sourceLimitations(): List<SourceReadLimitationDocument> =
    filterIsInstance<QuerySourceFailure.EnumerationIncomplete>().flatMap { failure ->
        failure.qualification.limitations.map { SourceReadLimitationDocument.valueOf(it.name) }
    }

/**
 * One sample for each located omission and for each unread file that can hold a declaration; the samples document keeps
 * its own bound.
 */
private fun omissionSamples(
    omissions: List<QueryRelationOmission>,
    unread: List<SymbolDiscoveryFileIdentity>,
): QueryOmissionSamplesDocument =
    QueryOmissionSamplesDocument.of(
        unsampled = omissions.sumOf { it.evidence.unsampled },
        samples =
            omissions.flatMap { omission ->
                omission.evidence.samples.locations.map { location ->
                    QueryOmissionSampleDocument(
                        file = ProtocolText.parse(location.file.stableValue).required(),
                        start = summaryOffset(location.range.startInclusive),
                        end = summaryOffset(location.range.endExclusive),
                        reason = RelationLimitationDocument.valueOf(omission.evidence.reason.name),
                    )
                }
            } +
                unread.map { file ->
                    QueryOmissionSampleDocument(
                        file = ProtocolText.parse(file.stableValue).required(),
                        start = summaryOffset(0),
                        end = summaryOffset(1),
                        reason = RelationLimitationDocument.SOURCE_NOT_IMPORTED,
                    )
                },
    )

private fun QueryRelationOmission.unreadable(): QueryUnreadableLibraryDocument? =
    when (val named = evidence.cause) {
        is RelationOmissionCause.UnreadableLibrary ->
            QueryUnreadableLibraryDocument(
                module = ProtocolText.parse(named.module.value).required(),
                library = ProtocolText.parse(named.library.value).required(),
            )
        is RelationOmissionCause.ConventionSearch,
        RelationOmissionCause.Unattributed -> null
    }

/** The resolved callees and supers that are not rows because a library declares them. */
private fun QueryResult.libraryNames(): List<ProtocolText> =
    (relationObservations.flatMap { it.scopeExclusions } +
            walkObservations.flatMap { observation -> observation.scopeExclusions.map { it.exclusion } })
        .filter { it.reason == RelationScopeExclusionReason.LIBRARY_POLICY }
        .map { exclusion ->
            val target = exclusion.target
            when (val identity = target.qualifiedIdentity) {
                is ExactDeclarationQualifiedIdentity.Available -> ProtocolText.parse(identity.value).required()
                ExactDeclarationQualifiedIdentity.Unavailable -> ProtocolText.parse(target.name.value).required()
            }
        }

/**
 * The callable references of a callers read that no caller row credits. Each is a value the compiler passes as a
 * function object; one that an inline call runs in place is a caller row and has no callable observation. Each reason
 * is the completion proof of its observation: a rejected proof names its cause, and a proven one names its flow.
 */
private fun QueryRelationObservation.callableReferences(
    completion: QueryCallbackCompletion
): List<QueryCallableReferenceDocument> =
    if (question.meaning != RelationMeaning.Callers) emptyList()
    else
        callableObservations.mapNotNull { observation ->
            // The reason a proven reference has; a reference without a resolved flow is only traced.
            val proven =
                when (val target = observation.target) {
                    is RelationCallableTarget.NamedReference -> target.reference.flow.provenReason()
                    is RelationCallableTarget.UnavailableReference ->
                        QueryCallableReferenceReasonDocument.SourceReference
                    is RelationCallableTarget.DirectInvocations,
                    is RelationCallableTarget.UnavailableSupply,
                    is RelationCallableTarget.CallbackSupplies,
                    is RelationCallableTarget.ParameterInvocation,
                    is RelationCallableTarget.SourceLess -> return@mapNotNull null
                }
            val reason =
                when (val proof = observation.callableProof(completion)) {
                    is Refinement.Rejected -> QueryCallableReferenceReasonDocument.Unproven(proof.failure)
                    is Refinement.Refined -> proven
                }
            QueryCallableReferenceDocument(
                ProtocolText.parse(observation.occurrence.file.stableValue).required(),
                summaryOffset(observation.occurrence.range.startInclusive),
                reason,
            )
        }

/** What a proven callable reference flow does with its function object. An unavailable flow is only traced. */
private fun NamedCallbackReferenceFlow.provenReason(): QueryCallableReferenceReasonDocument =
    when (this) {
        is NamedCallbackReferenceFlow.Immutable -> QueryCallableReferenceReasonDocument.FunctionValue
        is NamedCallbackReferenceFlow.Supplied -> QueryCallableReferenceReasonDocument.InvokedByCallee
        is NamedCallbackReferenceFlow.ReviewedSupply -> QueryCallableReferenceReasonDocument.DependencyContract
        is NamedCallbackReferenceFlow.Direct -> QueryCallableReferenceReasonDocument.InvokedInPlace
        is NamedCallbackReferenceFlow.Unavailable -> QueryCallableReferenceReasonDocument.SourceReference
    }

/** Every callback observation of the original facts, from relation reads and from walk hops. */
private fun QueryResult.callbackObservations(): List<RelationCallbackObservation> =
    relationObservations.flatMap { it.callbackObservations } +
        walkObservations.flatMap { it.callbackObservations }.map { it.observation }

/**
 * A callback call that no proof names is not a caller row; counting it keeps a caller list from reading as a call-site
 * list. A proven callback edge is a row, so it is not counted.
 */
private fun List<RelationCallbackObservation>.excludedCallCount(): Int {
    val excluded = filter { observation ->
        observation.policy is CallbackNamedCallPolicy.Excluded &&
            when (observation.callbackRow()) {
                is CallbackRow.Named -> false
                CallbackRow.AlreadyNamed,
                is CallbackRow.None -> true
            }
    }
    return excluded.map { it.occurrence }.distinct().size
}

private fun List<QueryItemFailure>.predicateReasons(): List<QueryPredicateFailureDocument> =
    filterIsInstance<QueryItemFailure.Visibility>().map { QueryPredicateFailureDocument.valueOf(it.reason.name) } +
        filterIsInstance<QueryItemFailure.PredicateUnproven>().map {
            QueryPredicateFailureDocument.PREDICATE_UNPROVEN
        } +
        filterIsInstance<QueryItemFailure.CallAbsence>().map { it.reason.document() }

private fun List<QuerySourceFailure>.sourceReasons(): List<QuerySourceFailureDocument> =
    filterIsInstance<QuerySourceFailure.Rejected>().map { QuerySourceFailureDocument.valueOf(it.reason.name) } +
        filterIsInstance<QuerySourceFailure.Withheld>().map { QuerySourceFailureDocument.valueOf(it.reason.name) }

private fun QueryItemFailure.summaryKind(): QueryEvidenceFailureKind =
    when (this) {
        is QueryItemFailure.Refinement -> QueryEvidenceFailureKind.REFINEMENT
        is QueryItemFailure.ExactReference -> QueryEvidenceFailureKind.EXACT_REFERENCE
        is QueryItemFailure.Visibility,
        is QueryItemFailure.PredicateUnproven,
        is QueryItemFailure.CallAbsence -> QueryEvidenceFailureKind.PREDICATE
        is QueryItemFailure.Source ->
            when (reason) {
                is QuerySourceFailure.EnumerationIncomplete -> QueryEvidenceFailureKind.SOURCE_ENUMERATION_INCOMPLETE
                is QuerySourceFailure.Rejected,
                is QuerySourceFailure.Withheld -> QueryEvidenceFailureKind.SOURCE
            }
        is QueryItemFailure.Facts -> QueryEvidenceFailureKind.FACTS
        is QueryItemFailure.Relation -> QueryEvidenceFailureKind.RELATION
        is QueryItemFailure.Walk -> QueryEvidenceFailureKind.WALK
    }

private fun TraversalRejection.summaryKind(): QueryEvidenceWalkFailureKind =
    when (this) {
        is TraversalRejection.OneHopRejected -> QueryEvidenceWalkFailureKind.ONE_HOP
        TraversalRejection.RequiredEvidenceUnavailable -> QueryEvidenceWalkFailureKind.REQUIRED_EVIDENCE_UNAVAILABLE
        TraversalRejection.RequiredEvidenceStale -> QueryEvidenceWalkFailureKind.REQUIRED_EVIDENCE_STALE
        TraversalRejection.ReaderContractViolation -> QueryEvidenceWalkFailureKind.READER_CONTRACT_VIOLATION
        TraversalRejection.TraversalContractViolation -> QueryEvidenceWalkFailureKind.TRAVERSAL_CONTRACT_VIOLATION
    }

private fun summaryOffset(value: Int): ProtocolOffset = ProtocolOffset.parse(value).required()

private fun <T : Enum<T>> finite(values: List<T>): BoundedProtocolList<T> =
    BoundedProtocolList.create(values.distinct().sortedBy { it.ordinal }).required()
