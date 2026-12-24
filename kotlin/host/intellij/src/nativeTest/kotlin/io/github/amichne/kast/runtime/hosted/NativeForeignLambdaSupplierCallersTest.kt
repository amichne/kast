package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackNavigationDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackObservationOrigin
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.originalEvidenceSummaryDocument
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.query.protocol.QueryPublishedPage
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * The declaration that holds the lambda does not supply it: a call omits the argument, or a factory returns the lambda.
 * The lambda runs, and no caller row names who runs it. A callers answer is then not complete: it names the gap
 * `UNSUPPORTED_CALLBACK_SUPPLY`, and it never proves that the target has no caller.
 */
internal class NativeForeignLambdaSupplierCallersTest : NativeDeclaredEffectSetFixtureTest() {
    fun testAnOmittedArgumentLeavesTheCallersQueryUnproven() = assertUnproven(OMITTED_ARGUMENT)

    fun testAnOmittedArgumentOfAnInlineFunctionLeavesTheCallersQueryUnproven() =
        assertUnproven(
            "inline fun wrapper(block: () -> Int = { proof.target() }): Int = block()\n" +
                "fun entry(): Int = wrapper()\n"
        )

    fun testAReturnedLambdaLeavesTheCallersQueryUnproven() = assertUnproven(RETURNED_LAMBDA)

    fun testAnOmittedArgumentLeavesTheCallersWalkUnproven(): Unit = runBlocking {
        val run = request()
        val related = run.steps.values.single() as QueryStepDocument.Related
        val walk = QueryStepDocument.Walk(RelationKindDocument.CALLERS, expansionScope = related.expansionScope)
        val walked = run.copy(steps = BoundedProtocolList.create(listOf<QueryStepDocument>(walk)).traceRefined())
        val failure = assertCallbackGraphUnproven(fixture(OMITTED_ARGUMENT), walked).callbackGraphFailure
        assertEquals(QueryCallbackObservationOrigin.WALK, failure?.origin)
        assertEquals(UNSUPPORTED_SUPPLY, failure?.cause)
    }

    /** A partial answer only adds rows. The count and the navigation name the call that has no row. */
    fun testAPartialCallersAnswerNamesTheOmittedArgument() = assertPartialAnswerNamesTheGap(OMITTED_ARGUMENT)

    fun testAPartialCallersAnswerNamesTheReturnedLambda() = assertPartialAnswerNamesTheGap(RETURNED_LAMBDA)

    private fun assertPartialAnswerNamesTheGap(source: String): Unit = runBlocking {
        val fixture = fixture(source)
        val result = partialResult(fixture.protocol().run(fixture, partial()))
        assertEquals(emptyList<QueryResultItemDocument>(), result.items.values)
        assertEquals(1, result.originalEvidenceSummaryDocument?.excludedCallbackCalls?.value)
        val navigation =
            result.relationObservations.values.flatMap { it.callbackObservations.values }.single().navigation
        assertEquals(UNSUPPORTED_SUPPLY, (navigation as QueryCallbackNavigationDocument.Unproven).cause)
    }

    /** The retained answer cannot prove an absence, so a set difference and an anti join refuse it on the right. */
    fun testARetainedCallersAnswerIsRefusedAsARightInput(): Unit = runBlocking {
        val fixture = fixture(OMITTED_ARGUMENT)
        val protocol = fixture.protocol()
        val retained = partial().copy(retention = QueryRetentionModeDocument.RETAIN)
        val result = partialResult(protocol.run(fixture, retained))
        val right = QueryFromDocument.Result((result.retention as QueryResultRetention.Retained).reference)
        val steps =
            listOf(QueryStepDocument.Difference(right), QueryStepDocument.Join(QueryJoinModeDocument.Anti, right))
        for (step in steps) for (accepted in QueryAcceptedCompletenessDocument.entries) {
            val query =
                request()
                    .copy(
                        steps = BoundedProtocolList.create(listOf<QueryStepDocument>(step)).traceRefined(),
                        acceptedCompleteness = accepted,
                    )
            val outcome = protocol.run(fixture, query)
            assertEquals(
                "$step accepted the callers answer when the run accepts $accepted: $outcome",
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE),
                (outcome as? OperationOutcome.Rejected)?.reason,
            )
        }
    }

    /**
     * The control: a call that supplies its own argument leaves the default value without a use. Nothing runs the
     * lambda, so the answer is complete with no caller, and the navigation is proven.
     */
    fun testAnUnusedDefaultKeepsItsCompleteAnswerAndItsProvenNavigation(): Unit = runBlocking {
        val fixture =
            fixture(
                "fun wrapper(block: () -> Int = { proof.target() }): Int = block()\n" +
                    "fun entry(): Int = wrapper { 2 }\n"
            )
        val outcome = fixture.protocol().run(fixture, request())
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        val result = (outcome as OperationOutcome.Complete).evidence.payload
        assertEquals(emptyList<QueryResultItemDocument>(), result.items.values)
        assertEquals(1, result.originalEvidenceSummaryDocument?.excludedCallbackCalls?.value)
        val navigation =
            result.relationObservations.values.flatMap { it.callbackObservations.values }.single().navigation
        assertTrue("Expected Proven, received $navigation", navigation is QueryCallbackNavigationDocument.Proven)
    }

    private fun assertUnproven(source: String): Unit = runBlocking {
        val failure = assertCallbackGraphUnproven(fixture(source), request()).callbackGraphFailure
        assertEquals(QueryCallbackObservationOrigin.RELATION, failure?.origin)
        assertEquals(UNSUPPORTED_SUPPLY, failure?.cause)
    }

    private suspend fun CanonicalQueryProtocol.run(
        fixture: NativeScopedTraceFixture,
        query: QueryRunRequest,
    ): QueryPublishedPage = execute(request = query, lease = fixture.lease, budget = budget, policy = policy)

    private fun partial(): QueryRunRequest.Run =
        request().copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)

    private fun partialResult(outcome: QueryPublishedPage): QueryRunResult {
        assertTrue("Expected a partial answer, received $outcome", outcome is OperationOutcome.Qualified)
        return (outcome as OperationOutcome.Qualified).evidence.payload
    }

    private fun fixture(source: String): NativeScopedTraceFixture =
        prepare(
            listOf(
                "Targets.kt" to "package proof\nfun target() = 1\n",
                "Suppliers.kt" to "package consumer\n$source",
            ),
            "stdlib-run-catching.json",
        )

    private companion object {
        const val OMITTED_ARGUMENT =
            "fun wrapper(block: () -> Int = { proof.target() }): Int = block()\n" + "fun entry(): Int = wrapper()\n"
        const val RETURNED_LAMBDA =
            "import proof.target\nfun wrapper(block: () -> Int): Int = block()\n" +
                "fun make(): () -> Int = { target() }\n" +
                "fun entry(): Int = wrapper(make())\n"
        val UNSUPPORTED_SUPPLY =
            QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY)
    }
}
