package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.query.contract.AdmittedQueryPlan
import io.github.amichne.kast.query.contract.QueryContinuationState
import io.github.amichne.kast.query.contract.QueryCount
import io.github.amichne.kast.query.contract.QueryCoverage
import io.github.amichne.kast.query.contract.QueryExecutionRequest
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryOperations
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.query.contract.QueryTerminalReason
import io.github.amichne.kast.query.contract.QueryWorkCount
import io.github.amichne.kast.symbol.contract.DeclarationOverload
import io.github.amichne.kast.symbol.contract.DeclarationOverloadFacts
import io.github.amichne.kast.symbol.contract.DeclarationParameters
import io.github.amichne.kast.symbol.contract.DeclarationReceiver
import io.github.amichne.kast.symbol.contract.DeclarationVisibilityToCallers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

private val WITHOUT_PARAMETERS =
    DeclarationOverload.of(
        DeclarationOverloadFacts(
            typeParameters = emptyList(),
            contexts = emptyList(),
            receiver = DeclarationReceiver.Absent,
            parameters = DeclarationParameters.Of(emptyList()),
            callers = DeclarationVisibilityToCallers.Callable,
        )
    )

/** NativeDeclarationKeyTest proves the keys against the compiler. These cases own budget and completeness. */
internal class DeclarationKeyResolutionTest : AutomaticSymbolQueryCase(WITHOUT_PARAMETERS) {
    private val source =
        QueryFromDocument.DeclarationKey(
            DeclarationKeyDocument.parse("v1:function:sample.subject:()").refined(),
            QueryScopeDocument(sourceSets = null, directory = null, packageName = null),
        )
    private val result = QueryResult(QueryRows.Symbols.of(listOf(row)), emptyList())
    private val one = QueryCount.parse(1).refined()
    private val complete = QueryExecutionResult.Complete.create(result, QueryCoverage.Complete(one))
    private val partial =
        QueryExecutionResult.Qualified(
            result,
            QueryCoverage.Qualified.create(one, setOf(QueryLimitation.DISCOVERY_INCOMPLETE)).refined(),
            QueryContinuationState.Terminal(QueryTerminalReason.UPSTREAM_INCOMPLETE),
        )

    @Test
    fun `the question reads the declaration that the search found, with the budget that the search left`() = runTest {
        val executions = mutableListOf<QueryExecutionRequest>()
        val outcome =
            protocol(executions, complete)
                .execute(request = keyed(), lease = fixture.authority, budget = budget, policy = policy())

        assertEquals(source, (outcome as OperationOutcome.Complete).evidence.payload.question.from)
        assertInstanceOf(AdmittedQueryPlan.Symbols::class.java, executions[0].plan)
        val question = assertInstanceOf(AdmittedQueryPlan.ExactReferences::class.java, executions[1].plan)
        assertEquals(listOf(fixture.selector.fingerprint), question.source.values.map { it.fingerprint })
        assertEquals(
            listOf(99L, 91L),
            executions.map { (it.budget.resources as ResourceBudget.Bounded).workUnitLimit.value },
        )
    }

    @Test
    fun `a partial search selects nothing, even for a run that accepts a partial answer`() = runTest {
        val executions = mutableListOf<QueryExecutionRequest>()
        val request = keyed().copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
        val outcome =
            protocol(executions, partial)
                .execute(request = request, lease = fixture.authority, budget = budget, policy = policy())

        assertEquals(
            OperationOutcome.Rejected(
                QueryRunRejection.DeclarationKeyRejected(
                    key = source.key,
                    reason = DeclarationKeyRejectionReason.SEARCH_INCOMPLETE,
                    candidates = bounded(emptyList()),
                    omittedCandidates = 0,
                )
            ),
            outcome,
        )
        assertEquals(1, executions.size)
    }

    @Test
    fun `a search that spends the budget names the limit`() = runTest {
        val resources = budget.resources as ResourceBudget.Bounded
        val spent = budget.copy(resources = resources.copy(workUnitLimit = WorkUnitLimit.parse(8).refined()))
        assertEquals(
            OperationOutcome.Rejected(
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INVOCATION_WORK_LIMIT)
            ),
            protocol(mutableListOf(), complete)
                .execute(request = keyed(), lease = fixture.authority, budget = spent, policy = policy()),
        )
        var now = 0L
        val clock = policy(nanoTime = { now })
        val protocol =
            CanonicalQueryProtocol(
                QueryOperations {
                    now += resources.elapsedTimeLimit.value * 1_000_000L
                    complete.observedWork(QueryWorkCount.parse(7).refined())
                },
                fixture.references,
            )
        assertEquals(
            OperationOutcome.Rejected(
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INVOCATION_TIME_LIMIT)
            ),
            protocol.execute(request = keyed(), lease = fixture.authority, budget = budget, policy = clock),
        )
    }

    private fun keyed() = request.copy(from = source)

    private fun protocol(executions: MutableList<QueryExecutionRequest>, answer: QueryExecutionResult) =
        CanonicalQueryProtocol(
            QueryOperations { execution ->
                executions += execution
                answer.observedWork(QueryWorkCount.parse(7).refined())
            },
            fixture.references,
        )
}
