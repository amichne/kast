package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/** Who keeps the retained inputs of a run readable while the run needs them. */
internal sealed interface QueryInputOwner {
    fun restore(
        state: QueryStateStore,
        reference: QueryResultReference,
        lease: SemanticReadAuthority,
    ): QueryResultRestoration

    /** The owner of the inputs that the page under [page] reads. */
    fun forPage(page: QueryExecutionClaim): Claimed

    /** The first page reads the inputs at once and claims them itself. */
    data object FirstPage : QueryInputOwner {
        override fun restore(state: QueryStateStore, reference: QueryResultReference, lease: SemanticReadAuthority) =
            state.restoreResult(reference, lease)

        override fun forPage(page: QueryExecutionClaim) = Claimed(page)
    }

    /** One claim keeps the inputs of a run that reads something else before its first page. */
    class Claimed(private val claim: QueryExecutionClaim) : QueryInputOwner {
        override fun restore(state: QueryStateStore, reference: QueryResultReference, lease: SemanticReadAuthority) =
            state.restoreResult(reference, lease, claim)

        override fun forPage(page: QueryExecutionClaim) = this
    }
}

/** Runs [read] while one owner keeps every retained input of [request], and ends that ownership with the run. */
internal suspend fun QueryStateStore.withInputOwner(
    request: QueryRunRequest.Run,
    lease: SemanticReadAuthority,
    read: suspend (QueryInputOwner) -> QueryPublishedPage,
): QueryPublishedPage {
    if (!request.readsBeforeFirstPage()) return read(QueryInputOwner.FirstPage)
    val inputs = request.resultInputsWithSubqueries().map { it.reference }.toSet()
    return when (val acquired = acquireInitial(lease, inputs, request.executionMode)) {
        is QueryInitialAcquisition.Acquired ->
            try {
                read(QueryInputOwner.Claimed(acquired.claim))
            } finally {
                releasePublication(acquired.claim)
            }
        QueryInitialAcquisition.Unavailable -> unowned(QueryExecutionRejectionDocument.CONTINUATION_UNAVAILABLE)
        QueryInitialAcquisition.CapacityExceeded ->
            unowned(QueryExecutionRejectionDocument.CONTINUATION_CAPACITY_EXCEEDED)
    }
}

private fun QueryRunRequest.Run.readsBeforeFirstPage() =
    from is QueryFromDocument.DeclarationKey || subqueries().isNotEmpty()

private fun unowned(reason: QueryExecutionRejectionDocument) =
    OperationOutcome.Rejected(QueryRunRejection.ExecutionRejected(reason))
