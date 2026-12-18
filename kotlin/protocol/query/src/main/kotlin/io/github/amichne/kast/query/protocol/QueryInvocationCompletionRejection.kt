package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection

internal fun rejectInvocationCompletion(
    failure: QueryCompletionFailure,
    accumulated: AccumulatedSymbolQuery,
    progress: QueryQualifiedProgressDocument?,
    model: io.github.amichne.kast.protocol.contract.QueryStaticModelDocument,
    retain: () -> Refinement<QueryCompletionEvidenceDocument, QueryRunRejection>,
): QueryPublishedPage {
    val originalFailure =
        when (val admitted = optionalOriginalFailure(accumulated.failure)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return OperationOutcome.Rejected(admitted.failure)
        }
    val coverage =
        accumulated.execution.completionCoverage(progress)
            ?: return OperationOutcome.Rejected(invocationContractFailure())
    val retained =
        when (val captured = retain()) {
            is Refinement.Rejected -> return OperationOutcome.Rejected(captured.failure)
            is Refinement.Refined -> captured.value
        }
    return OperationOutcome.Rejected(
        QueryRunRejection.CompletionUnproven(
            model,
            failure.protocolCompletionCause(),
            coverage,
            accumulated.stop,
            retained,
            originalFailure = originalFailure,
        )
    )
}

private fun invocationContractFailure() =
    QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
