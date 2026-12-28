package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.setOperand
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/** The retained results that this run reads itself. A sub-query reads its own before the run. */
internal fun QueryRunRequest.Run.resultInputs(): List<QueryFromDocument.Result> = buildList {
    (from as? QueryFromDocument.Result)?.let(::add)
    steps.values.forEach { step ->
        when (step) {
            is QueryStepDocument.Concat -> (step.input as? QueryFromDocument.Result)?.let(::add)
            is QueryStepDocument.Join,
            is QueryStepDocument.Intersect,
            is QueryStepDocument.Union,
            is QueryStepDocument.Difference -> (step.setOperand() as? QueryFromDocument.Result)?.let(::add)
            is QueryStepDocument.Trace,
            is QueryStepDocument.Where,
            is QueryStepDocument.Related,
            is QueryStepDocument.Walk,
            QueryStepDocument.Distinct,
            is QueryStepDocument.ProjectBinding -> Unit
        }
    }
}

private fun QueryResultRestoration.Restored.completionProven(): Boolean =
    result.completionProven(QueryCallbackCompletion.from(QueryQuestionDocument.from(request)))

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

/** The retained results that this run and every sub-query in it read. */
internal fun QueryRunRequest.Run.resultInputsWithSubqueries(): List<QueryFromDocument.Result> =
    resultInputs() + subqueries().flatMap { copy(from = it.from, steps = it.steps).resultInputsWithSubqueries() }

/** Restores exactly the retained inputs protected by the active execution claim. */
internal class QueryRetainedInputAdmission(private val state: QueryStateStore) {
    fun restore(
        request: QueryRunRequest.Run,
        lease: SemanticReadAuthority,
        owner: QueryInputOwner,
    ): Refinement<Map<QueryFromDocument.Result, QueryRetainedResult>, QueryRunRejection> {
        val retained = linkedMapOf<QueryFromDocument.Result, QueryRetainedResult>()
        for (source in request.resultInputs()) {
            if (source in retained) continue
            when (val restored = owner.restore(state, source.reference, lease)) {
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
