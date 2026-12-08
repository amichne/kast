package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryInvocationDocument
import io.github.amichne.kast.protocol.contract.QueryInvocationStop
import io.github.amichne.kast.protocol.contract.QueryOriginalFailureDocument
import io.github.amichne.kast.protocol.contract.QueryPreviewDocument
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRetainedPresentationWindow
import io.github.amichne.kast.protocol.contract.QueryRunRejection

internal data class QueryInvocationPreview(
    val items: BoundedProtocolList<QueryResultItemDocument>,
    val retention: QueryResultRetention,
    val window: QueryRetainedPresentationWindow?,
    val summary: QueryInvocationDocument,
)

/** Pure fitting after the invocation owner issues row identities. */
internal fun QueryInvocationPolicy.fitPreview(
    candidates: List<QueryResultItemDocument>,
    issuance: QueryResultIssuance.Issued?,
    count: Int,
    stop: QueryInvocationStop,
    failure: QueryOriginalFailureDocument?,
): Refinement<QueryInvocationPreview, QueryRunRejection> {
    val rows = previewRows(candidates, issuance)
    val end = rows.size
    val bytes = previewBytes(rows)
    if (bytes !in 2..previewBytesLimit.value)
        return Refinement.Rejected(
            QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
        )
    val retention = issuance?.let { QueryResultRetention.Retained(it.reference) } ?: QueryResultRetention.NotRequested
    val window = issuance?.let { issued ->
        QueryRetainedPresentationWindow.create(
                issued.reference,
                QueryResultCursor.Start,
                QueryResultCursor.parse(end).required(),
                QueryResultCursor.parse(count).required(),
            )
            .required()
    }
    val summary =
        QueryInvocationDocument.create(
                count = count,
                preview =
                    if (end == count) QueryPreviewDocument.Inline(end, bytes)
                    else QueryPreviewDocument.Prefix(end, bytes),
                stop = stop,
                failure = failure,
            )
            .required()
    return Refinement.Refined(
        QueryInvocationPreview(
            BoundedProtocolList.create<QueryResultItemDocument>(rows).required(),
            retention,
            window,
            summary,
        )
    )
}

private fun QueryInvocationPolicy.previewRows(
    candidates: List<QueryResultItemDocument>,
    issuance: QueryResultIssuance.Issued?,
): List<QueryResultItemDocument> {
    val prefix = mutableListOf<QueryResultItemDocument>()
    var prefixBytes = EMPTY_LIST_BYTES
    // A compact JSON list is its rows joined by commas inside brackets, so each row is encoded once. The caller
    // re-encodes the whole prefix and rejects any page whose exact size exceeds the limit.
    fun withRow(row: QueryResultItemDocument): Long =
        prefixBytes + (previewBytes(listOf(row)) - EMPTY_LIST_BYTES) + if (prefix.isEmpty()) 0 else 1
    for ((ordinal, row) in candidates.withIndex()) {
        val alone = withRow(row)
        val fitted =
            when {
                alone <= previewBytesLimit.value -> row to alone
                issuance == null || previewBytes(listOf(row)) <= previewBytesLimit.value -> null
                else ->
                    deferRow?.invoke(row, issuance.reference, ordinal)?.let { deferred ->
                        withRow(deferred).takeIf { it <= previewBytesLimit.value }?.let { deferred to it }
                    }
            }
        val (kept, bytes) = fitted ?: break
        prefix += kept
        prefixBytes = bytes
    }
    return prefix
}

private const val EMPTY_LIST_BYTES = 2L
