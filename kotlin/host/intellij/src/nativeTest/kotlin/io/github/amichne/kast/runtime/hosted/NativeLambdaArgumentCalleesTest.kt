package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackObservationOrigin
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.originalEvidenceSummaryDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * A function passes a lambda, and another function runs it. A callers answer names the function that passes the lambda,
 * but no callee row of that function names the call in the lambda. A callees answer is then not complete.
 */
internal class NativeLambdaArgumentCalleesTest : NativeLambdaCompletenessFixtureTest() {
    fun testALambdaArgumentThatRunsLeavesTheCalleesQueryUnproven() = assertUnproven(TWICE, callees("entry"))

    /** A read of the local delegate runs the lambda, and no callee row of `entry` names `target`. */
    fun testALocalLazyDelegateLeavesTheCalleesQueryUnproven() = assertUnproven(LOCAL_LAZY, callees("entry"))

    fun testALambdaArgumentThatRunsLeavesTheCalleesWalkUnproven(): Unit = runBlocking {
        val run = callees("outer")
        val related = run.steps.values.single() as QueryStepDocument.Related
        val walk = QueryStepDocument.Walk(RelationKindDocument.CALLEES, expansionScope = related.expansionScope)
        val walked = run.copy(steps = BoundedProtocolList.create(listOf<QueryStepDocument>(walk)).traceRefined())
        val failure = assertCallbackGraphUnproven(fixture(TWICE), walked).callbackGraphFailure
        assertEquals(QueryCallbackObservationOrigin.WALK, failure?.origin)
        assertEquals(UNSUPPORTED_SUPPLY, failure?.cause)
    }

    fun testARetainedCalleesAnswerIsRefusedAsARightInput() =
        assertRefusedAsARightInput(
            fixture(TWICE),
            callees("entry").copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL),
        )

    /** The partial answer keeps the row of the function that receives the lambda. */
    fun testAPartialCalleesAnswerKeepsTheReceivingFunction(): Unit = runBlocking {
        val fixture = fixture(TWICE)
        val query = callees("entry").copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
        val result = partialResult(fixture.protocol().run(fixture, query))
        assertEquals(1, result.items.values.size)
        assertEquals(1, result.originalEvidenceSummaryDocument?.excludedCallbackCalls?.value)
    }

    /** The control: a callers answer names `entry`, so it stays complete. */
    fun testALambdaArgumentKeepsItsCompleteCallersAnswer() = assertComplete(TWICE, request(), rows = 1)

    /** The control: an inline function admits the call as a call of `entry`, so a callee row names `target`. */
    fun testAnInlineLambdaArgumentKeepsItsCompleteCalleesAnswer() = assertComplete(INLINE, callees("entry"), rows = 2)

    /** The control: the receiving function never invokes its parameter, so nothing runs the lambda. */
    fun testALambdaArgumentThatNothingInvokesKeepsItsCompleteCalleesAnswer() =
        assertComplete(NEVER_INVOKED, callees("entry"), rows = 1)

    private fun assertComplete(source: String, query: QueryRunRequest, rows: Int): Unit = runBlocking {
        val fixture = fixture(source)
        val outcome = fixture.protocol().run(fixture, query)
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        assertEquals(rows, (outcome as OperationOutcome.Complete).evidence.payload.items.values.size)
    }

    private companion object {
        const val TWICE =
            "fun twice(block: () -> Int): Int = block() + block()\n" +
                "fun entry(): Int = twice { proof.target() }\n" +
                "fun outer(): Int = entry()\n"
        const val INLINE =
            "inline fun twice(block: () -> Int): Int = block() + block()\n" +
                "fun entry(): Int = twice { proof.target() }\n"
        const val NEVER_INVOKED = "fun skip(block: () -> Int): Int = 0\nfun entry(): Int = skip { proof.target() }\n"
        const val LOCAL_LAZY = "fun entry(): Int { val x by lazy { proof.target() }; return x }\n"
    }
}
