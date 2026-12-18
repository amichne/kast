package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryEvidenceSummaryState
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.query.contract.QueryAcceptedCompleteness
import io.github.amichne.kast.query.contract.QueryContinuationState
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryTerminalReason

/** The domain value of the completeness that a run accepts. */
internal fun QueryAcceptedCompletenessDocument.domain(): QueryAcceptedCompleteness =
    when (this) {
        QueryAcceptedCompletenessDocument.COMPLETE -> QueryAcceptedCompleteness.COMPLETE
        QueryAcceptedCompletenessDocument.PARTIAL -> QueryAcceptedCompleteness.PARTIAL
    }

/** How far a run read before its completion was not proven. */
internal sealed interface QueryReadExtent {
    /** The run read what it could, so its confirmed rows can be retained. */
    data object Read : QueryReadExtent

    /** The run refused before a read that it knew could not be complete, so it has no row to retain. */
    data class Refused(val execution: QueryExecutionResult.Qualified) : QueryReadExtent
}

internal fun QueryExecutionResult.readExtent(): QueryReadExtent =
    when (this) {
        is QueryExecutionResult.Complete,
        is QueryExecutionResult.Rejection -> QueryReadExtent.Read
        is QueryExecutionResult.Qualified ->
            when (val stop = continuation) {
                is QueryContinuationState.Resumable -> QueryReadExtent.Read
                is QueryContinuationState.Terminal ->
                    when (stop.reason) {
                        QueryTerminalReason.COMPLETENESS_KNOWN_PARTIAL -> QueryReadExtent.Refused(this)
                        QueryTerminalReason.UPSTREAM_INCOMPLETE,
                        QueryTerminalReason.OUTPUT_ITEM_TOO_LARGE,
                        QueryTerminalReason.CHECKPOINT_CAPACITY_EXCEEDED,
                        QueryTerminalReason.NO_PROGRESS -> QueryReadExtent.Read
                    }
            }
    }

/** A refusal keeps each gap with its cause and retains nothing, so it cannot be read as a partial answer. */
internal fun refusedCompletionEvidence(
    refused: QueryReadExtent.Refused,
    authority: QueryReferenceAuthority,
    originalEvidenceSummary: QueryEvidenceSummaryState,
): Refinement<QueryCompletionEvidenceDocument, QueryRunRejection> {
    val omissions =
        refused.execution.result.omissions.mapProjected { it.projectIssue(authority) }.boundedProjectedOrNull()
    return if (omissions == null || omissions.values.isEmpty())
        Refinement.Rejected(
            QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
        )
    else Refinement.Refined(QueryCompletionEvidenceDocument.Refused(omissions, originalEvidenceSummary))
}
