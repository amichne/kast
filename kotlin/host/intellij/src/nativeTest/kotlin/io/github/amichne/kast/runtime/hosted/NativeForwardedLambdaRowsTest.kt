package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * `relay` forwards the lambda of `entry` to another function. An exhaustive scan reads each function that can receive
 * the lambda, so a forwarding call alone is no run: only an invocation is.
 */
internal class NativeForwardedLambdaRowsTest : NativeLambdaCompletenessFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testAForwardedLambdaThatNothingInvokesNamesNoCallee() =
        assertComplete(relay(SKIP, LITERAL), callees("entry"), "relay" to LEXICAL)

    fun testAForwardedLambdaThatNothingInvokesNamesNoCaller() = assertComplete(relay(SKIP, LITERAL), request())

    fun testAForwardedValueThatNothingInvokesNamesNoCaller() = assertComplete(relay(SKIP, STORED), request())

    fun testAForwardedValueThatNothingInvokesNamesNoCallee() =
        assertComplete(relay(SKIP, STORED), callees("entry"), "relay" to LEXICAL)

    /** The control: the last function invokes the lambda, so both answers name the edge. */
    fun testAForwardedLambdaThatRunsNamesTheCaller() =
        assertComplete(relay(ONCE, LITERAL), request(), "entry" to IN_PLACE)

    /** The control: `entry` holds the value that runs, and no row names that run. */
    fun testAForwardedValueThatRunsLeavesTheCallersQueryUnproven() = assertUnproven(relay(ONCE, STORED))

    /** The read of the supplied value also stops before a complete answer. */
    fun testAForwardedValueThatRunsLeavesTheCalleesQueryUnproven(): Unit = runBlocking {
        val fixture = fixture(relay(ONCE, STORED))
        val outcome = fixture.protocol().run(fixture, callees("entry"))
        val reason = (outcome as OperationOutcome.Rejected).reason as QueryRunRejection.CompletionUnproven
        assertEquals(QueryCompletionUnprovenReason.INCOMPLETE_EXECUTION, reason.reason)
    }

    /** The control: an override of `last` can run what this body discards. */
    fun testALambdaForwardedToAnOverridableFunctionLeavesBothQueriesUnproven() =
        assertBothUnproven(OVERRIDABLE + LITERAL)

    fun testAValueForwardedToAnOverridableFunctionLeavesBothQueriesUnproven() = assertBothUnproven(OVERRIDABLE + STORED)

    /** `entry` runs the lambda now, and a reader of the returned value can run it again. No row names the reader. */
    fun testALambdaThatAlsoRunsLaterLeavesTheCallersQueryUnproven(): Unit = runBlocking {
        val fixture = fixture(RUN_AND_KEPT)
        val _ = assertCallbackGraphUnproven(fixture, request())
        assertEquals(
            setOf("entry" to IN_PLACE_AND_LAZY),
            partialResult(fixture.protocol().run(fixture, partial())).rows(),
        )
    }

    /** The row stands. The read of the lambda supply finds no summary for a parameter that a `lazy` body also uses. */
    fun testALambdaThatAlsoRunsLaterIsStillACallee(): Unit = runBlocking {
        val fixture = fixture(RUN_AND_KEPT)
        val _ = assertCallbackGraphUnproven(fixture, callees("entry"))
        val query = callees("entry").copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
        val rows = partialResult(fixture.protocol().run(fixture, query)).rows()
        assertEquals(setOf("both" to LEXICAL, "target" to IN_PLACE_AND_LAZY), rows)
    }

    private fun assertBothUnproven(source: String): Unit = runBlocking {
        val fixture = fixture(source)
        val _ = assertCallbackGraphUnproven(fixture, request())
        val _ = assertCallbackGraphUnproven(fixture, callees("entry"))
    }

    private fun relay(last: String, entry: String) =
        "fun last(block: () -> Int): Int = $last\nfun relay(block: () -> Int): Int = last(block)\n$entry"

    private companion object {
        /** Kast scanned the body of `both`, and the flow through `lazy` relies on the weaker reviewed contract. */
        val IN_PLACE_AND_LAZY =
            IN_PLACE.copy(evidence = CallbackEvidenceClassDocument.REVIEWED_STANDARD_LIBRARY_CONTRACT)
        const val RUN_AND_KEPT =
            "fun both(block: () -> Int): Lazy<Int> { block(); return lazy { block() } }\n" +
                "fun entry(): Lazy<Int> = both { proof.target() }\n"
        const val SKIP = "0"
        const val ONCE = "block()"
        const val LITERAL = "fun entry(): Int = relay { proof.target() }\n"
        const val STORED = "fun entry(): Int { val run = { proof.target() }; return relay(run) }\n"
        const val OVERRIDABLE =
            "open class Base { open fun last(block: () -> Int): Int = 0 }\n" +
                "fun relay(block: () -> Int): Int = Base().last(block)\n"
    }
}
