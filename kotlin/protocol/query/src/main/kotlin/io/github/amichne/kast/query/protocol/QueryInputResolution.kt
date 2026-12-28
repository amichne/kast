package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.QuerySubqueryDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.query.contract.QueryBudget
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/**
 * A run with the inputs that its pages need. [run] is the question of the caller, with every completion basis that its
 * inputs add. [source] replaces a declaration key with the declaration that has it.
 */
internal class ResolvedQueryInputs(
    val run: QueryRunRequest.Run,
    val source: QueryFromDocument,
    val subqueries: QuerySubqueryAnswers,
)

/** The reads that the inputs of a run need. Each one is its own invocation and publishes nothing. */
internal interface QueryInputReads {
    /** Admits the plan of the run without a semantic read. */
    suspend fun admit(
        request: QueryRunRequest.Run,
        subqueries: QuerySubqueryAnswers,
    ): Refinement<QueryPlanAcquisition, QueryRunRejection>

    suspend fun read(
        request: QueryRunRequest.Run,
        subqueries: QuerySubqueryAnswers,
        budget: QueryBudget,
    ): Refinement<AccumulatedSymbolQuery, QueryRunRejection>
}

/**
 * Reads what a run compares with, before the run itself.
 *
 * A sub-query answers under the rules of a retained result: an answer that is not proven complete is no right input for
 * a step that uses absence, and in each other step its gaps become gaps of the run. A run whose steps do not fit
 * together is rejected before its first sub-query reads the workspace.
 */
internal class QueryInputResolution(
    private val state: QueryStateStore,
    private val authority: QueryReferenceAuthority,
    private val lease: SemanticReadAuthority,
    private val owner: QueryInputOwner,
    private val meter: QueryInvocationMeter,
    private val reads: QueryInputReads,
) {
    suspend fun resolve(request: QueryRunRequest.Run): Refinement<ResolvedQueryInputs, QueryRunRejection> {
        val run = request.withRetainedCompletionBases(state, lease, owner)
        val source =
            when (val resolved = declarationKey(run).resolve()) {
                is Refinement.Refined -> resolved.value
                is Refinement.Rejected -> return resolved
            }
        val subqueries = run.subqueries()
        if (subqueries.isEmpty()) return Refinement.Refined(ResolvedQueryInputs(run, source, QuerySubqueryAnswers.None))
        return when (
            val admitted = reads.admit(run.copy(from = source), QuerySubqueryAnswers.unread(subqueries, lease))
        ) {
            is Refinement.Refined -> answer(run, source, subqueries)
            is Refinement.Rejected -> admitted
        }
    }

    private fun declarationKey(run: QueryRunRequest.Run) =
        DeclarationKeyResolution(run = run, authority = authority, meter = meter) { search, budget ->
            reads.read(search, QuerySubqueryAnswers.None, budget)
        }

    private suspend fun answer(
        run: QueryRunRequest.Run,
        source: QueryFromDocument,
        subqueries: Set<QuerySubqueryDocument>,
    ): Refinement<ResolvedQueryInputs, QueryRunRejection> {
        val complete = run.completeRightInputs()
        var answers = QuerySubqueryAnswers.None
        var basis = run.completionBasis
        for (subquery in subqueries) {
            val absence = QuerySetOperandDocument.Query(subquery) in complete
            when (val answered = answer(run.asking(subquery, absence), absence)) {
                is Refinement.Refined -> {
                    answers = answers.with(subquery, answered.value.answer)
                    basis = basis.union(answered.value.basis)
                }
                is Refinement.Rejected -> return answered
            }
        }
        return Refinement.Refined(ResolvedQueryInputs(run.copy(completionBasis = basis), source, answers))
    }

    private suspend fun answer(
        request: QueryRunRequest.Run,
        absence: Boolean,
    ): Refinement<QuerySubqueryAnswer, QueryRunRejection> {
        val inputs =
            when (val resolved = resolve(request)) {
                is Refinement.Refined -> resolved.value
                is Refinement.Rejected -> return resolved
            }
        val accumulated =
            when (val read = read(inputs)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return read
            }
        val answer =
            when (val captured = QueryRetainedResult.capture(lease, accumulated.execution)) {
                is Refinement.Refined -> captured.value
                is Refinement.Rejected -> return rejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
            }
        val question = QueryCallbackCompletion.from(QueryQuestionDocument.from(inputs.run))
        return if (absence && !answer.completionProven(question))
            rejected(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE)
        else
            Refinement.Refined(
                QuerySubqueryAnswer(answer, inputs.run.completionBasis.withCallbackEvidence(answer.callbackEvidence()))
            )
    }

    private suspend fun read(inputs: ResolvedQueryInputs): Refinement<AccumulatedSymbolQuery, QueryRunRejection> {
        val budget =
            when (val remaining = meter.remaining()) {
                is Refinement.Refined -> remaining.value
                is Refinement.Rejected -> return remaining
            }
        return when (val read = reads.read(inputs.run.copy(from = inputs.source), inputs.subqueries, budget)) {
            is Refinement.Refined -> {
                meter.consume(read.value.consumedWork)
                read.value.failure?.let { Refinement.Rejected(it) } ?: read
            }
            is Refinement.Rejected -> read
        }
    }
}

private class QuerySubqueryAnswer(
    val answer: QueryRetainedResult,
    val basis: QueryProofModelDocument,
)

/** The sub-query as its own run. It keeps the declared effects and the limits of the run that holds it. */
private fun QueryRunRequest.Run.asking(subquery: QuerySubqueryDocument, absence: Boolean): QueryRunRequest.Run =
    copy(
        from = subquery.from,
        steps = subquery.steps,
        output =
            QueryOutputDocument.Symbols(BoundedProtocolList.create(emptyList<QuerySymbolFieldDocument>()).required()),
        retention = QueryRetentionModeDocument.DISCARD,
        acceptedCompleteness = if (absence) QueryAcceptedCompletenessDocument.COMPLETE else acceptedCompleteness,
    )

private fun rejected(reason: QueryExecutionRejectionDocument): Refinement.Rejected<QueryRunRejection> =
    Refinement.Rejected(QueryRunRejection.ExecutionRejected(reason))
