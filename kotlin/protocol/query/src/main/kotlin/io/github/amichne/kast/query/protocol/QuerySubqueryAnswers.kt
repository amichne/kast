package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySubqueryDocument
import io.github.amichne.kast.protocol.contract.setOperand
import io.github.amichne.kast.query.contract.QueryCount
import io.github.amichne.kast.query.contract.QueryCoverage
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/** The answers that the steps of one run compare with. They live as long as the invocation and have no reference. */
internal class QuerySubqueryAnswers
private constructor(private val answers: Map<QuerySubqueryDocument, QueryRetainedResult>) {
    operator fun get(subquery: QuerySubqueryDocument): QueryRetainedResult? = answers[subquery]

    fun with(subquery: QuerySubqueryDocument, answer: QueryRetainedResult): QuerySubqueryAnswers =
        QuerySubqueryAnswers(answers + (subquery to answer))

    companion object {
        val None = QuerySubqueryAnswers(emptyMap())

        /** Empty answers, which admit the steps of a run before any of its sub-queries reads the workspace. */
        fun unread(subqueries: Set<QuerySubqueryDocument>, lease: SemanticReadAuthority): QuerySubqueryAnswers {
            val nothing = QueryResult(QueryRows.Symbols.of(emptyList()), emptyList())
            val complete =
                QueryExecutionResult.Complete.create(nothing, QueryCoverage.Complete(QueryCount.parse(0).required()))
            val answer = QueryRetainedResult.capture(lease, complete).required()
            return QuerySubqueryAnswers(subqueries.associateWith { answer })
        }
    }
}

/** Everything that the steps of one run read beside their own rows. */
internal class QueryStepInputs(
    private val retained: Map<QueryFromDocument.Result, QueryRetainedResult>,
    private val subqueries: QuerySubqueryAnswers,
) {
    operator fun get(result: QueryFromDocument.Result): QueryRetainedResult? = retained[result]

    /** Only declarations can be compared, so an input with other rows is no operand. */
    fun operand(operand: QuerySetOperandDocument): QueryRetainedResult.Symbols? =
        when (operand) {
            is QueryFromDocument.Result -> retained[operand] as? QueryRetainedResult.Symbols
            is QuerySetOperandDocument.Query -> subqueries[operand.query] as? QueryRetainedResult.Symbols
        }

    companion object {
        val None = QueryStepInputs(emptyMap(), QuerySubqueryAnswers.None)
    }
}

/** The sub-queries of this run in the order of its steps. A sub-query that two steps hold runs once. */
internal fun QueryRunRequest.Run.subqueries(): Set<QuerySubqueryDocument> =
    steps.values.mapNotNull { (it.setOperand() as? QuerySetOperandDocument.Query)?.query }.toSet()

/**
 * The right inputs whose absence a step uses: the right input of a set difference and of an anti join. Each needs a
 * complete answer whatever the run accepts, because a partial answer only adds rows and never proves that a row is
 * absent.
 */
internal fun QueryRunRequest.Run.completeRightInputs(): Set<QuerySetOperandDocument> =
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
 * Whether the answer was proven complete under its own question. Complete coverage alone does not prove it: a callback
 * graph can still be open.
 */
internal fun QueryRetainedResult.completionProven(question: QueryCallbackCompletion): Boolean =
    when (completionProof(this, question)) {
        is Refinement.Refined -> true
        is Refinement.Rejected -> false
    }
