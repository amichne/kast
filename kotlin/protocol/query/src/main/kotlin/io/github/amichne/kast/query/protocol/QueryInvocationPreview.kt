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
    for ((ordinal, row) in candidates.withIndex()) {
        val separator = if (prefix.isEmpty()) 0L else 1L
        val (kept, bytes) = fittedRow(row, ordinal, issuance, prefixBytes + separator) ?: break
        prefix += kept
        prefixBytes = bytes
    }
    return prefix
}

/**
 * The row, or its deferred form, with the list's size after it, when it fits. A compact JSON list is its rows joined by
 * commas inside brackets, so each row is encoded once. The caller re-encodes the whole prefix and rejects any page
 * whose exact size exceeds the limit.
 */
private fun QueryInvocationPolicy.fittedRow(
    row: QueryResultItemDocument,
    ordinal: Int,
    issuance: QueryResultIssuance.Issued?,
    before: Long,
): Pair<QueryResultItemDocument, Long>? {
    fun after(candidate: QueryResultItemDocument): Long = before + previewBytes(listOf(candidate)) - EMPTY_LIST_BYTES
    val alone = after(row)
    if (alone <= previewBytesLimit.value) return row to alone
    if (issuance == null || previewBytes(listOf(row)) <= previewBytesLimit.value) return null
    val deferred = deferRow?.invoke(row, issuance.reference, ordinal) ?: return null
    return after(deferred).takeIf { it <= previewBytesLimit.value }?.let { deferred to it }
}

private const val EMPTY_LIST_BYTES = 2L
