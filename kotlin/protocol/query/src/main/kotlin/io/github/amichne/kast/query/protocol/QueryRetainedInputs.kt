package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

internal fun QueryRunRequest.Run.resultInputs(): List<QueryFromDocument.Result> = buildList {
    (from as? QueryFromDocument.Result)?.let(::add)
    steps.values.forEach { step ->
        when (step) {
            is QueryStepDocument.Concat -> (step.input as? QueryFromDocument.Result)?.let(::add)
            is QueryStepDocument.Join -> (step.right as? QueryFromDocument.Result)?.let(::add)
            is QueryStepDocument.Intersect -> add(step.right)
            is QueryStepDocument.Union -> add(step.right)
            is QueryStepDocument.Difference -> add(step.right)
            else -> Unit
        }
    }
}

/**
 * The retained inputs whose absence a step uses: the right input of a set difference and of an anti join. Each needs a
 * complete answer whatever the run accepts, because a partial answer only adds rows and never proves that a row is
 * absent.
 */
internal fun QueryRunRequest.Run.completeRightInputs(): Set<QueryFromDocument.Result> =
    steps.values
        .mapNotNull { step ->
            when (step) {
                is QueryStepDocument.Difference -> step.right
                is QueryStepDocument.Join ->
                    when (step.mode) {
                        QueryJoinModeDocument.Anti -> step.right
                        is QueryJoinModeDocument.Inner,
                        QueryJoinModeDocument.Semi -> null
                    }
                is QueryStepDocument.Trace,
                is QueryStepDocument.Where,
                is QueryStepDocument.Related,
                is QueryStepDocument.Walk,
                QueryStepDocument.Distinct,
                is QueryStepDocument.ProjectBinding,
                is QueryStepDocument.Concat,
                is QueryStepDocument.Intersect,
                is QueryStepDocument.Union -> null
            }
        }
        .toSet()

/**
 * Whether the retained answer was proven complete under its own question. Complete coverage alone does not prove it: a
 * callback graph can still be open.
 */
private fun QueryResultRestoration.Restored.completionProven(): Boolean =
    when (completionProof(result, QueryCallbackCompletion.from(QueryQuestionDocument.from(request)))) {
        is Refinement.Refined -> true
        is Refinement.Rejected -> false
    }

internal fun QueryResultRestoration.Restored.selectRows(
    selectedIds: List<QueryResultRowReference>?
): QueryRetainedResult? {
    if (selectedIds == null) return result
    if (selectedIds.distinct().size != selectedIds.size) return null
    val positions = rowIds.withIndex().associate { (position, rowId) -> rowId to position }
    val indices = selectedIds.map { positions[it] ?: return null }
    return when (val selected = result.selectRows(indices)) {
        is Refinement.Refined -> selected.value
        is Refinement.Rejected -> null
    }
}

/** Restores exactly the retained inputs protected by the active execution claim. */
internal class QueryRetainedInputAdmission(private val state: QueryStateStore) {
    fun restore(
        request: QueryRunRequest.Run,
        lease: SemanticReadAuthority,
        publicationOwner: QueryExecutionClaim?,
    ): Refinement<Map<QueryFromDocument.Result, QueryRetainedResult>, QueryRunRejection> {
        val retained = linkedMapOf<QueryFromDocument.Result, QueryRetainedResult>()
        for (source in request.resultInputs()) {
            if (source in retained) continue
            when (val restored = state.restoreResult(source.reference, lease, publicationOwner)) {
                is QueryResultRestoration.Restored -> {
                    if (source in request.completeRightInputs() && !restored.completionProven())
                        return rejectedResultInput(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE)
                    val selected =
                        restored.selectRows(source.rowIds?.values)
                            ?: return rejectedResultInput(QueryExecutionRejectionDocument.RESULT_ROW_UNAVAILABLE)
                    retained[source] = selected
                }
                QueryResultRestoration.Unavailable ->
                    return rejectedResultInput(QueryExecutionRejectionDocument.RESULT_UNAVAILABLE)
                QueryResultRestoration.StaleBasis ->
                    return rejectedResultInput(QueryExecutionRejectionDocument.RESULT_STALE_BASIS)
            }
        }
        return Refinement.Refined(retained)
    }

    private fun rejectedResultInput(reason: QueryExecutionRejectionDocument): Refinement.Rejected<QueryRunRejection> =
        Refinement.Rejected(QueryRunRejection.ExecutionRejected(reason))
}
