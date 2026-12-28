package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryBindingNameDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySubqueryDocument
import io.github.amichne.kast.query.contract.AdmittedQueryPlan
import io.github.amichne.kast.query.contract.ExactQueryStage
import io.github.amichne.kast.query.contract.QueryCompositionInput
import io.github.amichne.kast.query.contract.QueryContinuationState
import io.github.amichne.kast.query.contract.QueryCount
import io.github.amichne.kast.query.contract.QueryCoverage
import io.github.amichne.kast.query.contract.QueryExecutionRequest
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryOperations
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.query.contract.QueryTerminalReason
import io.github.amichne.kast.query.contract.QueryWorkCount
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** The hosted tests prove the answers against the compiler. These cases own order, budget and completeness. */
internal class QuerySubqueryResolutionTest : AutomaticSymbolQueryCase(WITHOUT_PARAMETERS) {
    private val one = QueryCount.parse(1).refined()
    private val result = QueryResult(QueryRows.Symbols.of(listOf(row)), emptyList())
    private val complete = QueryExecutionResult.Complete.create(result, QueryCoverage.Complete(one))
    private val partial =
        QueryExecutionResult.Qualified(
            result,
            QueryCoverage.Qualified.create(one, setOf(QueryLimitation.DISCOVERY_INCOMPLETE)).refined(),
            QueryContinuationState.Terminal(QueryTerminalReason.UPSTREAM_INCOMPLETE),
        )
    private val everything =
        QueryFromDocument.Symbols(
            QueryMatchDocument.All,
            QueryScopeDocument(sourceSets = null, directory = null, packageName = null),
            bounded(listOf(QueryDeclarationKindDocument.FUNCTION)),
        )
    private val keyed =
        QueryFromDocument.DeclarationKey(
            DeclarationKeyDocument.parse("v1:function:sample.subject:()").refined(),
            everything.scope,
        )
    private val operand = operand()
    private val absenceSteps =
        listOf(QueryStepDocument.Difference(operand), QueryStepDocument.Join(QueryJoinModeDocument.Anti, operand))
    private val presenceSteps =
        listOf(
            QueryStepDocument.Intersect(operand),
            QueryStepDocument.Union(operand),
            QueryStepDocument.Join(QueryJoinModeDocument.Semi, operand),
        )

    @Test
    fun `each step reads the answer of its sub-query, with the budget that the sub-query left`() = runTest {
        for (step in absenceSteps + presenceSteps) {
            val reads = Reads { complete }
            val asked = request.copy(steps = bounded(listOf(step)))
            val outcome = reads.answer(asked)

            assertEquals(asked.steps, (outcome as OperationOutcome.Complete).evidence.payload.question.steps, "$step")
            assertInstanceOf(AdmittedQueryPlan.Symbols::class.java, reads.executions[0].plan)
            val stage = (reads.executions[1].plan as AdmittedQueryPlan.ExactReferences).stage
            assertEquals(listOf(fixture.selector.fingerprint), stage.right().map { it.selector.fingerprint }, "$step")
            assertEquals(listOf(99L, 91L), reads.budgets(), "$step")
        }
    }

    @Test
    fun `a nested sub-query runs before the one that holds it, and a repeated one runs once`() = runTest {
        val nested = operand(QueryStepDocument.Difference(operand))
        val reads = Reads { complete }
        val steps = listOf(QueryStepDocument.Difference(nested), QueryStepDocument.Union(nested))
        assertInstanceOf(
            OperationOutcome.Complete::class.java,
            reads.answer(request.copy(steps = bounded(steps))),
        )

        assertEquals(listOf(99L, 91L, 83L), reads.budgets())
    }

    @Test
    fun `an unproven answer is no right input for a step that uses absence, whatever the run accepts`() = runTest {
        for (step in absenceSteps) for (accepted in QueryAcceptedCompletenessDocument.entries) {
            val reads = Reads { partial }
            val asked = request.copy(steps = bounded(listOf(step)), acceptedCompleteness = accepted)
            assertEquals(
                rejected(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE),
                reads.answer(asked),
                "$step with $accepted",
            )
            assertEquals(1, reads.executions.size)
        }
    }

    @Test
    fun `the gaps of a sub-query reach each step that does not use absence`() = runTest {
        for (step in presenceSteps) {
            val reads = Reads { partial }
            val asked =
                request.copy(
                    steps = bounded(listOf(step)),
                    acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL,
                )
            val _ = reads.answer(asked)
            val stage = (reads.executions[1].plan as AdmittedQueryPlan.ExactReferences).stage
            assertEquals(setOf(QueryLimitation.DISCOVERY_INCOMPLETE), stage.rightLimitations(), "$step")
        }
    }

    @Test
    fun `steps that do not fit together are rejected before a sub-query reads`() = runTest {
        val unknown = QueryStepDocument.ProjectBinding(QueryBindingNameDocument.parse("other").refined())
        val names =
            QueryJoinModeDocument.Inner(
                QueryBindingNameDocument.parse("left").refined(),
                QueryBindingNameDocument.parse("right").refined(),
            )
        val inner = QueryStepDocument.Join(names, operand)
        val reads = Reads { complete }
        assertEquals(
            rejected(QueryExecutionRejectionDocument.UNKNOWN_BINDING_NAME),
            reads.answer(request.copy(steps = bounded(listOf(inner, unknown)))),
        )
        assertEquals(
            rejected(QueryExecutionRejectionDocument.OUTPUT_KIND_MISMATCH),
            reads.answer(request.copy(steps = bounded(listOf(inner)))),
        )
        assertEquals(emptyList<QueryExecutionRequest>(), reads.executions)
    }

    @Test
    fun `a sub-query that spends the budget names the limit`() = runTest {
        val resources = budget.resources as ResourceBudget.Bounded
        val spent = budget.copy(resources = resources.copy(workUnitLimit = WorkUnitLimit.parse(8).refined()))
        val reads = Reads { complete }
        val asked = request.copy(steps = bounded(absenceSteps.take(1)))
        assertEquals(
            rejected(QueryExecutionRejectionDocument.INVOCATION_WORK_LIMIT),
            reads.protocol.execute(request = asked, lease = fixture.authority, budget = spent, policy = policy()),
        )
        assertEquals(1, reads.executions.size)
    }

    @Test
    fun `a retained result that expires while another input reads still answers the run that named it`() = runTest {
        val union = QueryStepDocument.Union(operand)
        val shapes =
            mapOf<String, (QueryFromDocument.Result) -> QueryRunRequest.Run>(
                "source" to { input -> request.copy(from = input, steps = bounded(listOf(union))) },
                "right input" to
                    { input ->
                        request.copy(steps = bounded(listOf(union, QueryStepDocument.Difference(input))))
                    },
                "right input beside a declaration key" to
                    { input ->
                        request.copy(from = keyed, steps = bounded(listOf(QueryStepDocument.Difference(input))))
                    },
                "input of the next sub-query" to
                    { input ->
                        val next = operand(QueryStepDocument.Difference(input))
                        request.copy(steps = bounded(listOf(union, QueryStepDocument.Difference(next))))
                    },
            )
        for ((place, ask) in shapes) {
            var now = 0L
            val store = QueryStateStore(clock = { TimeUnit.MILLISECONDS.toNanos(now) }, ttlMillis = 10)
            val retained = QueryRetainedResult.capture(fixture.authority, complete).refined()
            val issued = assertInstanceOf(QueryResultIssuance.Issued::class.java, store.issueResult(request, retained))
            val reads =
                Reads(store) {
                    if (now < 12) now += 6
                    complete
                }
            now = 6
            val asked = ask(QueryFromDocument.Result(issued.reference))

            assertInstanceOf(OperationOutcome.Complete::class.java, reads.answer(asked), place)
            assertEquals(
                rejected(QueryExecutionRejectionDocument.RESULT_UNAVAILABLE),
                reads.answer(asked),
                "$place after the run released it",
            )
        }
    }

    private inner class Reads(store: QueryStateStore = QueryStateStore(), answer: () -> QueryExecutionResult) {
        val executions = mutableListOf<QueryExecutionRequest>()
        val protocol =
            CanonicalQueryProtocol(
                QueryOperations { execution ->
                    executions += execution
                    answer().observedWork(QueryWorkCount.parse(7).refined())
                },
                fixture.references,
                store,
            )

        suspend fun answer(run: QueryRunRequest.Run) =
            protocol.execute(request = run, lease = fixture.authority, budget = budget, policy = policy())

        fun budgets() = executions.map { (it.budget.resources as ResourceBudget.Bounded).workUnitLimit.value }
    }

    private fun operand(vararg steps: QueryStepDocument) =
        QuerySetOperandDocument.Query(QuerySubqueryDocument.create(everything, bounded(steps.toList())).refined())

    private fun ExactQueryStage.retained() =
        when (this) {
            is ExactQueryStage.Set -> right
            is ExactQueryStage.Join -> right
            is ExactQueryStage.Concat -> (input as QueryCompositionInput.Retained).result
            is ExactQueryStage.Trace,
            is ExactQueryStage.ProjectBinding,
            is ExactQueryStage.Where,
            is ExactQueryStage.Related,
            is ExactQueryStage.Walk,
            is ExactQueryStage.Distinct,
            is ExactQueryStage.Emit -> error("The first stage compares with no input: $this")
        }

    private fun ExactQueryStage.right() = retained().symbols

    private fun ExactQueryStage.rightLimitations() =
        (retained().coverage as QueryCoverage.Qualified).limitations.toSet()

    private fun rejected(reason: QueryExecutionRejectionDocument) =
        OperationOutcome.Rejected(QueryRunRejection.ExecutionRejected(reason))
}
