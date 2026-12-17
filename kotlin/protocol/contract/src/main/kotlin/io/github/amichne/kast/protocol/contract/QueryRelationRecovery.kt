package io.github.amichne.kast.protocol.contract

/**
 * The direction one relation failure gives a caller. A scope or subject the request named wrongly is corrected in the
 * request; a compiler failure is reported, since the same read fails the same way again.
 */
fun QueryRelationFailureDocument.recoveryAction(): ReadRecoveryAction =
    when (this) {
        QueryRelationFailureDocument.WORKSPACE_NOT_READY,
        QueryRelationFailureDocument.WORKSPACE_INDEX_UNAVAILABLE -> ReadRecoveryAction.WAIT_FOR_WORKSPACE
        QueryRelationFailureDocument.WORKSPACE_ROOT_MISMATCH,
        QueryRelationFailureDocument.STALE_GENERATION,
        QueryRelationFailureDocument.STALE_SELECTOR,
        QueryRelationFailureDocument.CONTINUATION_CURSOR_MOVED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryRelationFailureDocument.SCOPE_SOURCE_SET_NOT_IN_MODEL,
        QueryRelationFailureDocument.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
        QueryRelationFailureDocument.SCOPE_DIRECTORY_ABSENT,
        QueryRelationFailureDocument.OUTSIDE_SCOPE,
        QueryRelationFailureDocument.AMBIGUOUS_SUBJECT,
        QueryRelationFailureDocument.UNSUPPORTED_SUBJECT -> ReadRecoveryAction.CORRECT_REQUEST
        QueryRelationFailureDocument.SCOPE_REJECTED,
        QueryRelationFailureDocument.COMPILER_IDENTITY_UNAVAILABLE,
        QueryRelationFailureDocument.COMPILER_CONTRACT_VIOLATION,
        QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE,
        QueryRelationFailureDocument.COMPILER_LINKAGE_FAILURE -> ReadRecoveryAction.REPORT_FAILURE
    }

/**
 * The direction of a read whose completion was not proven. It follows the relation failures only when they are the
 * read's only failures and all give one direction. Any other evidence leaves the cause unknown here, so the read is
 * reported.
 */
internal fun QueryRunRejection.CompletionUnproven.recoveryAction(): ReadRecoveryAction =
    when (val state = evidence.summaryState()) {
        QueryEvidenceSummaryState.Uncaptured -> ReadRecoveryAction.REPORT_FAILURE
        is QueryEvidenceSummaryState.Captured -> state.summary.relationRecoveryAction()
    }

private fun QueryCompletionEvidenceDocument.summaryState(): QueryEvidenceSummaryState =
    when (this) {
        is QueryCompletionEvidenceDocument.Retained -> originalEvidenceSummary
        is QueryCompletionEvidenceDocument.Unavailable -> originalEvidenceSummary
    }

internal fun QueryOriginalEvidenceSummaryDocument.relationRecoveryAction(): ReadRecoveryAction {
    val onlyRelationFailures =
        failureKinds.values.all { kind ->
            when (kind) {
                QueryEvidenceFailureKind.RELATION -> true
                QueryEvidenceFailureKind.WALK ->
                    walkReasons.values.all { walk ->
                        when (walk) {
                            QueryEvidenceWalkFailureKind.ONE_HOP -> true
                            QueryEvidenceWalkFailureKind.REQUIRED_EVIDENCE_UNAVAILABLE,
                            QueryEvidenceWalkFailureKind.REQUIRED_EVIDENCE_STALE,
                            QueryEvidenceWalkFailureKind.READER_CONTRACT_VIOLATION,
                            QueryEvidenceWalkFailureKind.TRAVERSAL_CONTRACT_VIOLATION -> false
                        }
                    }
                QueryEvidenceFailureKind.REFINEMENT,
                QueryEvidenceFailureKind.EXACT_REFERENCE,
                QueryEvidenceFailureKind.PREDICATE,
                QueryEvidenceFailureKind.SOURCE,
                QueryEvidenceFailureKind.SOURCE_ENUMERATION_INCOMPLETE -> false
            }
        }
    val directions = (relationReasons.values + walkOneHopReasons.values).map { it.recoveryAction() }.toSet()
    return if (onlyRelationFailures && directions.size == 1) directions.first() else ReadRecoveryAction.REPORT_FAILURE
}
