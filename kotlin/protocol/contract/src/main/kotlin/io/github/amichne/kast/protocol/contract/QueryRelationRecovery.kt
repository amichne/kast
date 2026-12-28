package io.github.amichne.kast.protocol.contract

/**
 * The direction one relation failure gives a caller. A scope or subject the request named wrongly is corrected in the
 * request; a compiler failure is reported, since the same read fails the same way again.
 */
fun QueryRelationFailureDocument.recoveryAction(): ReadRecoveryAction =
    when (val direction = direction()) {
        is UnprovenReadDirection.Rerun -> direction.rerun.action
        UnprovenReadDirection.Unattributed -> ReadRecoveryAction.REPORT_FAILURE
    }

private fun QueryRelationFailureDocument.direction(): UnprovenReadDirection =
    when (this) {
        QueryRelationFailureDocument.WORKSPACE_NOT_READY,
        QueryRelationFailureDocument.WORKSPACE_INDEX_UNAVAILABLE -> UnprovenReadDirection.Rerun(RelationRerun.WAIT)
        QueryRelationFailureDocument.WORKSPACE_ROOT_MISMATCH,
        QueryRelationFailureDocument.STALE_GENERATION,
        QueryRelationFailureDocument.STALE_SELECTOR,
        QueryRelationFailureDocument.CONTINUATION_CURSOR_MOVED -> UnprovenReadDirection.Rerun(RelationRerun.REACQUIRE)
        QueryRelationFailureDocument.SCOPE_SOURCE_SET_NOT_IN_MODEL,
        QueryRelationFailureDocument.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
        QueryRelationFailureDocument.SCOPE_DIRECTORY_ABSENT,
        QueryRelationFailureDocument.OUTSIDE_SCOPE,
        QueryRelationFailureDocument.AMBIGUOUS_SUBJECT,
        QueryRelationFailureDocument.UNSUPPORTED_SUBJECT -> UnprovenReadDirection.Rerun(RelationRerun.CORRECT)
        QueryRelationFailureDocument.SCOPE_REJECTED,
        QueryRelationFailureDocument.COMPILER_IDENTITY_UNAVAILABLE,
        QueryRelationFailureDocument.COMPILER_CONTRACT_VIOLATION,
        QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE,
        QueryRelationFailureDocument.COMPILER_LINKAGE_FAILURE -> UnprovenReadDirection.Unattributed
    }

/** A change that a second semantic read needs before it can answer differently. */
internal enum class RelationRerun(val action: ReadRecoveryAction) {
    WAIT(ReadRecoveryAction.WAIT_FOR_WORKSPACE),
    REACQUIRE(ReadRecoveryAction.REACQUIRE_AUTHORITY),
    CORRECT(ReadRecoveryAction.CORRECT_REQUEST),
}

/** What the original evidence of an unproven read says the caller can change. */
internal sealed interface UnprovenReadDirection {
    /** Every failure is a relation failure, and all of them name the same change. */
    data class Rerun(val rerun: RelationRerun) : UnprovenReadDirection

    /** No change to the request or the workspace is known to give a different answer. */
    data object Unattributed : UnprovenReadDirection
}

/**
 * The direction of a read whose completion was not proven. A known change to the request or workspace comes first.
 * Otherwise retained rows are read as a partial answer, a refused read runs again as one that accepts a partial answer,
 * and a read that retained none is reported. The evidence variant decides between them, so no read action exists
 * without retained rows.
 */
internal fun QueryRunRejection.CompletionUnproven.recoveryAction(): ReadRecoveryAction =
    when (val retained = evidence) {
        is QueryCompletionEvidenceDocument.Retained ->
            when (val direction = retained.originalEvidenceSummary.direction()) {
                is UnprovenReadDirection.Rerun -> direction.rerun.action
                UnprovenReadDirection.Unattributed -> ReadRecoveryAction.READ_RETAINED_RESULT
            }
        is QueryCompletionEvidenceDocument.Unavailable ->
            when (val direction = retained.originalEvidenceSummary.direction()) {
                is UnprovenReadDirection.Rerun -> direction.rerun.action
                UnprovenReadDirection.Unattributed -> ReadRecoveryAction.REPORT_FAILURE
            }
        is QueryCompletionEvidenceDocument.Refused ->
            when (val direction = retained.originalEvidenceSummary.direction()) {
                is UnprovenReadDirection.Rerun -> direction.rerun.action
                UnprovenReadDirection.Unattributed -> ReadRecoveryAction.RERUN_ACCEPTING_PARTIAL
            }
    }

private fun QueryEvidenceSummaryState.direction(): UnprovenReadDirection =
    when (this) {
        QueryEvidenceSummaryState.Uncaptured -> UnprovenReadDirection.Unattributed
        is QueryEvidenceSummaryState.Captured -> summary.relationDirection()
    }

internal fun QueryOriginalEvidenceSummaryDocument.relationDirection(): UnprovenReadDirection {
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
                QueryEvidenceFailureKind.SOURCE_ENUMERATION_INCOMPLETE,
                QueryEvidenceFailureKind.FACTS -> false
            }
        }
    val directions = (relationReasons.values + walkOneHopReasons.values).map { it.direction() }.toSet()
    return if (onlyRelationFailures && directions.size == 1) directions.single() else UnprovenReadDirection.Unattributed
}
