package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryExactFailureDocument
import io.github.amichne.kast.protocol.contract.QueryItemFailureDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateFailureDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRefinementLocationDocument
import io.github.amichne.kast.protocol.contract.QueryRelationOmissionDocument
import io.github.amichne.kast.protocol.contract.QuerySourceFailureDocument
import io.github.amichne.kast.protocol.contract.QueryWalkFailureDocument
import io.github.amichne.kast.query.contract.QueryCallAbsenceFailure
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryRelationOmission
import io.github.amichne.kast.query.contract.QuerySourceFailure
import io.github.amichne.kast.symbol.contract.DirectCallGap
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateLocation
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.traversal.contract.TraversalRejection

internal fun QueryRelationOmission.projectIssue(authority: QueryReferenceAuthority): QueryRelationOmissionDocument? =
    QueryRelationOmissionDocument(
        subject.exactReference(authority) ?: return null,
        meaning.protocolDocument(),
        evidence.protocolDocument() ?: return null,
    )

internal fun QueryItemFailure.projectIssue(authority: QueryReferenceAuthority): QueryItemFailureDocument? =
    when (this) {
        is QueryItemFailure.Refinement -> projectRefinement()
        is QueryItemFailure.ExactReference ->
            QueryItemFailureDocument.ExactReference(
                selector.exactReference(authority) ?: return null,
                QueryExactFailureDocument.valueOf(reason.name),
            )
        is QueryItemFailure.Visibility ->
            QueryItemFailureDocument.Predicate(
                selector.exactReference(authority) ?: return null,
                QueryPredicateFailureDocument.valueOf(reason.name),
            )
        is QueryItemFailure.PredicateUnproven ->
            QueryItemFailureDocument.Predicate(
                selector.exactReference(authority) ?: return null,
                QueryPredicateFailureDocument.PREDICATE_UNPROVEN,
            )
        is QueryItemFailure.CallAbsence ->
            selector.exactReference(authority)?.let { QueryItemFailureDocument.Predicate(it, reason.document()) }
        is QueryItemFailure.Source -> projectSourceIssue(authority)
        is QueryItemFailure.Facts ->
            selector.exactReference(authority)?.let { QueryItemFailureDocument.Facts(it, reason.document()) }
        is QueryItemFailure.Relation ->
            QueryItemFailureDocument.Relation(
                selector.exactReference(authority) ?: return null,
                meaning.protocolDocument(),
                reason.document(),
            )
        is QueryItemFailure.Walk ->
            QueryItemFailureDocument.Walk(
                selector.exactReference(authority) ?: return null,
                meaning.protocolDocument(),
                reason.walkFailure(),
            )
    }

internal fun QueryCallAbsenceFailure.document(): QueryPredicateFailureDocument =
    when (this) {
        is QueryCallAbsenceFailure.CanMissCalls ->
            when (gap) {
                DirectCallGap.NOT_A_FUNCTION -> QueryPredicateFailureDocument.CALLS_NOT_A_FUNCTION
                DirectCallGap.MAPPED_TYPE -> QueryPredicateFailureDocument.CALLS_OF_MAPPED_TYPE_UNPROVEN
                DirectCallGap.CONSTRUCTOR -> QueryPredicateFailureDocument.CALLS_OF_CONSTRUCTOR_UNPROVEN
                DirectCallGap.STRING_CONVERSION -> QueryPredicateFailureDocument.CALLS_OF_TO_STRING_UNPROVEN
                DirectCallGap.EQUALITY -> QueryPredicateFailureDocument.CALLS_OF_EQUALITY_UNPROVEN
            }
        QueryCallAbsenceFailure.UnclassifiedReference -> QueryPredicateFailureDocument.CALLS_REFERENCE_UNCLASSIFIED
    }

private fun QueryItemFailure.Source.projectSourceIssue(authority: QueryReferenceAuthority): QueryItemFailureDocument? =
    when (val cause = reason) {
        is QuerySourceFailure.Rejected ->
            QueryItemFailureDocument.Source(
                selector.exactReference(authority) ?: return null,
                QuerySourceFailureDocument.valueOf(cause.reason.name),
            )
        is QuerySourceFailure.Withheld ->
            QueryItemFailureDocument.Source(
                selector.exactReference(authority) ?: return null,
                QuerySourceFailureDocument.valueOf(cause.reason.name),
            )
        is QuerySourceFailure.EnumerationIncomplete ->
            QueryItemFailureDocument.SourceEnumerationIncomplete(
                selector.exactReference(authority) ?: return null,
                cause.qualification.protocol() ?: return null,
            )
    }

private fun QueryItemFailure.Refinement.projectRefinement(): QueryItemFailureDocument.Refinement? {
    val location = candidate.candidate.location as? SymbolDiscoveryCandidateLocation.Declaration ?: return null
    val file =
        (ProtocolText.parse(location.file.stableValue) as? io.github.amichne.kast.kernel.Refinement.Refined)?.value
            ?: return null
    val offset =
        (ProtocolOffset.parse(location.offset.value) as? io.github.amichne.kast.kernel.Refinement.Refined)?.value
            ?: return null
    return QueryItemFailureDocument.Refinement(
        QueryRefinementLocationDocument(file, offset),
        QueryExactFailureDocument.valueOf(reason.name),
    )
}

private fun TraversalRejection.walkFailure(): QueryWalkFailureDocument =
    when (this) {
        is TraversalRejection.OneHopRejected -> QueryWalkFailureDocument.OneHop(reason.document())
        TraversalRejection.RequiredEvidenceUnavailable -> QueryWalkFailureDocument.RequiredEvidenceUnavailable
        TraversalRejection.RequiredEvidenceStale -> QueryWalkFailureDocument.RequiredEvidenceStale
        TraversalRejection.ReaderContractViolation -> QueryWalkFailureDocument.ReaderContractViolation
        TraversalRejection.TraversalContractViolation -> QueryWalkFailureDocument.TraversalContractViolation
    }

private fun SymbolSelector.exactReference(authority: QueryReferenceAuthority): QueryReferenceDocument.ExactSymbol? =
    when (val issued = authority.issueExact(this)) {
        is ExactSelectorIssuance.Issued -> QueryReferenceDocument.ExactSymbol(issued.selector)
        is ExactSelectorIssuance.Rejected -> null
    }
