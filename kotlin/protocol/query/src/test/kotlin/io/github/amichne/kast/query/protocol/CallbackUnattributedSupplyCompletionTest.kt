package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackObservationOrigin
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRows
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A caller list that leaves out a call which runs proves no absence. When another declaration supplies the lambda that
 * makes the call, the answer is not complete in a one-hop read, in a walk, or as the right input of a set step.
 */
internal class CallbackUnattributedSupplyCompletionTest : ForeignCallbackSupplierCase() {
    private val unsupportedSupply =
        QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY)

    @Test
    fun `a callers read is not complete while a lambda that another declaration supplies has no caller row`() =
        runTest {
            val script = script(QueryResult(noRows, emptyList(), relationObservations = listOf(omittedArgument())))
            val rejection = completionRejection(protocol(script).execute(strict, fixture.authority, budget, policy()))
            assertEquals(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN, rejection.reason)
            assertEquals(QueryCallbackObservationOrigin.RELATION, rejection.callbackGraphFailure?.origin)
            assertEquals(unsupportedSupply, rejection.callbackGraphFailure?.cause)
            script.assertDrained()
        }

    @Test
    fun `a callers walk is not complete while a lambda that another declaration supplies has no caller row`() =
        runTest {
            val walk = walkObservation(defaultValue(DefaultUse.OMITTED_ARGUMENT))
            val script = script(QueryResult(noRows, emptyList(), walkObservations = listOf(walk)))
            val rejection = completionRejection(protocol(script).execute(strict, fixture.authority, budget, policy()))
            assertEquals(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN, rejection.reason)
            assertEquals(QueryCallbackObservationOrigin.WALK, rejection.callbackGraphFailure?.origin)
            assertEquals(unsupportedSupply, rejection.callbackGraphFailure?.cause)
            script.assertDrained()
        }

    @Test
    fun `the retained callers answer is refused as the right input of a set difference and of an anti join`() =
        runTest {
            val script = script(QueryResult(noRows, emptyList(), relationObservations = listOf(omittedArgument())))
            val protocol = protocol(script)
            val run =
                strict.copy(
                    retention = QueryRetentionModeDocument.RETAIN,
                    acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL,
                )
            val page = protocol.execute(run, fixture.authority, budget, policy())
            assertTrue(page is OperationOutcome.Qualified, "Expected a partial answer, received $page")
            val partial = page as OperationOutcome.Qualified
            val right =
                QueryFromDocument.Result(
                    assertInstanceOf(QueryResultRetention.Retained::class.java, partial.evidence.payload.retention)
                        .reference
                )
            val steps =
                listOf(
                    QueryStepDocument.Difference(right),
                    QueryStepDocument.Join(QueryJoinModeDocument.Anti, right),
                )
            for (step in steps) for (accepted in QueryAcceptedCompletenessDocument.entries) {
                val request = strict.copy(steps = bounded(listOf(step)), acceptedCompleteness = accepted)
                val rejection =
                    assertInstanceOf(
                        OperationOutcome.Rejected::class.java,
                        protocol.executePage(request, fixture.authority, budget),
                    )
                assertEquals(
                    QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE),
                    rejection.reason,
                    "$step accepted the callers answer when the run accepts $accepted",
                )
            }
            assertEquals(1, script.calls)
        }

    /** The control: each call supplies its own argument, so nothing runs the default value and no caller is absent. */
    @Test
    fun `a default value that no call uses leaves the callers read complete`() = runTest {
        val unused = callersRead(defaultValue(DefaultUse.UNUSED))
        val script = script(QueryResult(noRows, emptyList(), relationObservations = listOf(unused)))
        val result = protocol(script).execute(strict, fixture.authority, budget, policy())
        assertTrue(result is OperationOutcome.Complete, "Expected a complete answer, received $result")
        script.assertDrained()
    }

    /** `wrapper` never invokes its parameter, so the supplied default value does not run and no caller is absent. */
    @Test
    fun `a supplied default value that nothing invokes leaves the callers read complete`() = runTest {
        val supplied = callersRead(defaultValue(DefaultUse.NEVER_INVOKED))
        val script = script(QueryResult(noRows, emptyList(), relationObservations = listOf(supplied)))
        val result = protocol(script).execute(strict, fixture.authority, budget, policy())
        assertTrue(result is OperationOutcome.Complete, "Expected a complete answer, received $result")
        script.assertDrained()
    }

    private val noRows = QueryRows.Symbols.of(emptyList())

    private fun omittedArgument() = callersRead(defaultValue(DefaultUse.OMITTED_ARGUMENT))

    private fun script(result: QueryResult) = Script(listOf(emptyList()), resultForPage = { _, _ -> result })

    private fun protocol(script: Script) = CanonicalQueryProtocol(script.operations, fixture.references)
}
