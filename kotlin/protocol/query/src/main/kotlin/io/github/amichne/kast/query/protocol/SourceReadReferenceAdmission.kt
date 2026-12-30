package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.SourceReadAnchorDocument
import io.github.amichne.kast.protocol.contract.SourceReadFailureDetail
import io.github.amichne.kast.protocol.contract.SourceReadPageDocument
import io.github.amichne.kast.protocol.contract.SourceReadRequest
import io.github.amichne.kast.protocol.contract.SourceReferenceRole
import io.github.amichne.kast.symbol.contract.ExactRevalidationPolicy
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/** A first-page exact-symbol read may recover its handle; source snapshots and later pages remain strict. */
internal suspend fun SourceReadRequest.admitFreshRead(
    authority: QueryReferenceAuthority,
    current: SemanticReadAuthority,
    budget: SourceProtocolBudget,
): SourceRequestAdmission {
    val admissionAuthority =
        when (page) {
            is SourceReadPageDocument.Continue -> authority
            SourceReadPageDocument.First -> anchor.admitReference(authority, current)
        }
    val resources =
        when (val remaining = authority.remainingReadBudget(budget.resources)) {
            is Refinement.Refined -> remaining.value
            is Refinement.Rejected ->
                return SourceRequestAdmission.Rejected(
                    SourceReadFailureDetail.ReferenceRejected(
                        SourceReferenceRole.SYMBOL,
                        remaining.failure.decodingFailure().sourceFailure(),
                    )
                )
        }
    return admit(admissionAuthority, current, budget.copy(resources = resources))
}

/** A snapshot focus survives a new import of the model, and never a change of the file that declares it. */
private suspend fun SourceReadAnchorDocument.admitReference(
    authority: QueryReferenceAuthority,
    current: SemanticReadAuthority,
): QueryReferenceAuthority =
    when (this) {
        is SourceReadAnchorDocument.Symbol ->
            authority.admitReadReferences(listOf(selector), current, ExactRevalidationPolicy.CURRENT_DECLARATION)
        is SourceReadAnchorDocument.SnapshotSymbol ->
            authority.admitReadReferences(listOf(selector), current, ExactRevalidationPolicy.ORIGINAL_DOCUMENT)
        is SourceReadAnchorDocument.Candidate,
        is SourceReadAnchorDocument.Source -> authority
    }
