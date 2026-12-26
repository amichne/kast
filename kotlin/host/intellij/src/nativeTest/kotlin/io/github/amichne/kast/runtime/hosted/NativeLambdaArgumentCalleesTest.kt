package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.originalEvidenceSummaryDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * `entry` passes a lambda, and another function receives it. When the receiving function runs the lambda in place, a
 * callees answer of `entry` names the call in the lambda, as the callers answer of `target` names `entry`. Without that
 * proof the callees answer is not complete.
 */
internal class NativeLambdaArgumentCalleesTest : NativeLambdaCompletenessFixtureTest() {
    fun testACallInALambdaThatRunsInPlaceIsACallee() =
        assertComplete(TWICE, callees("entry"), "twice" to LEXICAL, "target" to IN_PLACE)

    /** The mirror: both answers read one proof. */
    fun testTheCallersAnswerNamesTheSameEdge() =
        assertComplete(TWICE, request(), "entry" to IN_PLACE, "other" to LEXICAL)

    /** A row means that a path runs the call, as a lexical call in a branch does. */
    fun testACallInALambdaThatRunsInOneBranchIsACallee() =
        assertComplete(
            "fun maybe(run: Boolean, block: () -> Int): Int = if (run) block() else 0\n" +
                "fun entry(run: Boolean): Int = maybe(run) { proof.target() }\n",
            callees("entry"),
            "maybe" to LEXICAL,
            "target" to IN_PLACE,
        )

    /** The form of the test-calls recipe: `withOrder { cancel(it) }`. */
    fun testACallInALambdaThatReceivesAValueIsACallee() =
        assertComplete(
            "class Order\nfun cancel(order: Order): Int = proof.target()\n" +
                "fun withOrder(block: (Order) -> Int): Int = block(Order())\n" +
                "fun entry(): Int = withOrder { cancel(it) }\n",
            callees("entry"),
            "withOrder" to LEXICAL,
            "cancel" to IN_PLACE,
        )

    fun testAForwardedLambdaThatRunsInPlaceNamesItsCall() =
        assertComplete(
            "fun once(block: () -> Int): Int = block()\nfun relay(block: () -> Int): Int = once(block)\n" +
                "fun entry(): Int = relay { proof.target() }\n",
            callees("entry"),
            "relay" to LEXICAL,
            "target" to IN_PLACE,
        )

    /** `outer` calls `entry`, and the walk reaches `target` through the lambda. */
    fun testAWalkContinuesThroughTheLambda(): Unit = runBlocking {
        val fixture = fixture(TWICE)
        val result = completeResult(fixture.protocol().run(fixture, calleesWalk("outer")))
        assertEquals(setOf("entry" to LEXICAL, "twice" to LEXICAL, "target" to IN_PLACE), result.rows())
    }

    fun testARetainedCompleteAnswerIsARightInput(): Unit = runBlocking {
        val fixture = fixture(TWICE)
        val protocol = fixture.protocol()
        val retained =
            completeResult(protocol.run(fixture, callees("entry").copy(retention = QueryRetentionModeDocument.RETAIN)))
        val right = QueryFromDocument.Result((retained.retention as QueryResultRetention.Retained).reference)
        for (step in
            listOf(QueryStepDocument.Difference(right), QueryStepDocument.Join(QueryJoinModeDocument.Anti, right))) {
            val left = callees("other")
            val steps = left.steps.values + step
            val query = left.copy(steps = BoundedProtocolList.create(steps).traceRefined())
            val result = completeResult(protocol.run(fixture, query))
            assertEquals("$step kept another set", setOf("spare" to LEXICAL), result.rows())
        }
    }

    /** The control: an inline function admits the call as a call of `entry`, so its row stays lexical. */
    fun testAnInlineLambdaArgumentKeepsItsLexicalRow() =
        assertComplete(INLINE, callees("entry"), "twice" to LEXICAL, "target" to LEXICAL)

    /** The receiving function never invokes its parameter, so nothing runs the lambda and no row names its call. */
    fun testALambdaArgumentThatNothingInvokesNamesNoCall() =
        assertComplete(NEVER_INVOKED, callees("entry"), "skip" to LEXICAL)

    /** A read of the local delegate runs the lambda, and no callee row of `entry` names `target`. */
    fun testALocalLazyDelegateLeavesTheCalleesQueryUnproven() = assertUnproven(LOCAL_LAZY, callees("entry"))

    fun testALocalLazyDelegateIsRefusedAsARightInput() =
        assertRefusedAsARightInput(
            fixture(LOCAL_LAZY),
            callees("entry").copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL),
        )

    /** The receiving function keeps the lambda and runs it only when another declaration reads the lazy value. */
    fun testAReceiverThatDefersTheLambdaLeavesTheCalleesQueryUnproven(): Unit = runBlocking {
        val fixture = fixture(DEFERRING_RECEIVER)
        val _ = assertCallbackGraphUnproven(fixture, callees("entry"))
        val query = callees("entry").copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
        val result = partialResult(fixture.protocol().run(fixture, query))
        assertEquals(setOf("later" to LEXICAL), result.rows())
        assertEquals(1, result.originalEvidenceSummaryDocument?.excludedCallbackCalls?.value)
    }

    /** An override can run or store the lambda, so no proof covers the call. */
    fun testAnOverridableReceiverLeavesTheCalleesQueryUnproven(): Unit = runBlocking {
        val fixture =
            fixture(
                "open class Base { open fun each(block: () -> Int): Int = block() }\n" +
                    "fun entry(base: Base): Int = base.each { proof.target() }\n"
            )
        val _ = assertCallbackGraphUnproven(fixture, callees("entry"))
        val query = callees("entry").copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
        assertEquals(setOf("each" to LEXICAL), partialResult(fixture.protocol().run(fixture, query)).rows())
    }

    private companion object {
        const val TWICE =
            "fun twice(block: () -> Int): Int = block() + block()\n" +
                "fun entry(): Int = twice { proof.target() }\n" +
                "fun outer(): Int = entry()\n" +
                "fun spare(): Int = 2\nfun other(): Int = proof.target() + spare()\n"
        const val INLINE =
            "inline fun twice(block: () -> Int): Int = block() + block()\n" +
                "fun entry(): Int = twice { proof.target() }\n"
        const val NEVER_INVOKED = "fun skip(block: () -> Int): Int = 0\nfun entry(): Int = skip { proof.target() }\n"
        const val LOCAL_LAZY = "fun entry(): Int { val x by lazy { proof.target() }; return x }\n"
        const val DEFERRING_RECEIVER =
            "fun later(block: () -> Int): Lazy<Int> = lazy { block() }\n" +
                "fun entry(): Lazy<Int> = later { proof.target() }\n"
    }
}
