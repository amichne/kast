package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionLimitationsDocument
import io.github.amichne.kast.protocol.contract.QueryKnownMinimum
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryResultInterpretationDocument
import io.github.amichne.kast.protocol.contract.QueryRunQualification
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.QueryTerminalReasonDocument
import io.github.amichne.kast.query.contract.QueryExecutionResult

/** How one invocation answers once its rows are read. */
internal sealed interface QueryInvocationAnswer {
    /** Kast proved the answer complete. */
    data object Complete : QueryInvocationAnswer

    /**
     * Kast did not prove the answer complete, and the run accepts a partial answer. The page keeps every confirmed row
     * and names [failure]. It never proves that a row is absent.
     */
    data class Partial(val failure: QueryCompletionFailure) : QueryInvocationAnswer
}

/**
 * A proven answer, a partial answer that the run accepts, or the rejection that [reject] builds for an unproven one.
 */
internal fun admittedAnswer(
    request: QueryRunRequest.Run,
    execution: QueryExecutionResult,
    reject: (QueryCompletionFailure) -> QueryPublishedPage,
): Refinement<QueryInvocationAnswer, QueryPublishedPage> =
    when (val proof = completionProof(execution, QueryCallbackCompletion.from(QueryQuestionDocument.from(request)))) {
        is Refinement.Refined -> Refinement.Refined(QueryInvocationAnswer.Complete)
        is Refinement.Rejected ->
            acceptedAnswer(request.acceptedCompleteness, execution, proof.failure) { reject(proof.failure) }
    }

/**
 * The answer of a run whose completion is not proven. A run that accepts a partial answer and read its rows gets a
 * partial page. Any other run gets the rejection that [reject] builds.
 */
private fun acceptedAnswer(
    accepted: QueryAcceptedCompletenessDocument,
    execution: QueryExecutionResult,
    failure: QueryCompletionFailure,
    reject: () -> QueryPublishedPage,
): Refinement<QueryInvocationAnswer, QueryPublishedPage> =
    when (accepted) {
        QueryAcceptedCompletenessDocument.COMPLETE -> Refinement.Rejected(reject())
        QueryAcceptedCompletenessDocument.PARTIAL ->
            when (execution.readExtent()) {
                QueryReadExtent.Read -> Refinement.Refined(QueryInvocationAnswer.Partial(failure))
                is QueryReadExtent.Refused -> Refinement.Rejected(reject())
            }
    }

/**
 * The page of [answer]. A complete answer keeps [page]. A partial answer turns it into a partial page: the same rows,
 * the limitations of the original coverage and `STATIC_MODEL_UNPROVEN`, and the cause that kept the proof open, as a
 * read of its retained result reports them.
 */
internal fun QueryInvocationAnswer.page(
    page: QueryPublishedPage,
    execution: QueryExecutionResult,
    progress: QueryQualifiedProgressDocument?,
    model: QueryStaticModelDocument,
    count: Int,
): QueryPublishedPage =
    when (this) {
        QueryInvocationAnswer.Complete -> page
        is QueryInvocationAnswer.Partial ->
            when (page) {
                is OperationOutcome.Complete -> partialPage(page, execution, progress, model, count)
                is OperationOutcome.Qualified,
                is OperationOutcome.Rejected -> page
            }
    }

private fun QueryInvocationAnswer.Partial.partialPage(
    page: OperationOutcome.Complete<io.github.amichne.kast.protocol.contract.QueryRunResult>,
    execution: QueryExecutionResult,
    progress: QueryQualifiedProgressDocument?,
    model: QueryStaticModelDocument,
    count: Int,
): QueryPublishedPage {
    val coverage = execution.completionCoverage(progress) ?: return invocationContractRejection()
    val qualification =
        when (
            val admitted =
                QueryRunQualification.create(
                    QueryKnownMinimum.parse(count).required(),
                    unprovenLimitations(
                        when (coverage) {
                            QueryCompletionCoverageDocument.Complete -> emptyList()
                            is QueryCompletionCoverageDocument.Qualified -> coverage.limitations.values
                        }
                    ),
                    QueryQualifiedProgressDocument.TerminalIncomplete(QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE),
                )
        ) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return invocationContractRejection()
        }
    val interpretation =
        QueryResultInterpretationDocument.EvidenceOnly(model, failure.protocolCompletionCause(), coverage)
    return OperationOutcome.Qualified(
        page.evidence.copy(payload = page.evidence.payload.copy(interpretation = interpretation)),
        qualification,
    )
}

/** The limitations of an answer whose completion is not proven: those of its coverage and `STATIC_MODEL_UNPROVEN`. */
internal fun unprovenLimitations(coverage: List<QueryLimitationDocument>): List<QueryLimitationDocument> =
    (coverage + QueryLimitationDocument.STATIC_MODEL_UNPROVEN).distinct().sortedBy { it.ordinal }

/** The original coverage of an execution, or null for a rejected execution, which has no coverage. */
internal fun QueryExecutionResult.completionCoverage(
    progress: QueryQualifiedProgressDocument?
): QueryCompletionCoverageDocument? =
    when (this) {
        is QueryExecutionResult.Complete -> QueryCompletionCoverageDocument.Complete
        is QueryExecutionResult.Qualified ->
            QueryCompletionCoverageDocument.Qualified(
                ProtocolOffset.parse(coverage.knownMinimum.value).required(),
                QueryCompletionLimitationsDocument.from(
                        coverage.limitations.map { QueryLimitationDocument.valueOf(it.name) }
                    )
                    .required(),
                progress
                    ?: QueryQualifiedProgressDocument.TerminalIncomplete(
                        QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE
                    ),
            )
        is QueryExecutionResult.Rejection -> null
    }

private fun invocationContractRejection(): QueryPublishedPage =
    OperationOutcome.Rejected(
        io.github.amichne.kast.protocol.contract.QueryRunRejection.ExecutionRejected(
            io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION
        )
    )
