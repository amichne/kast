package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.OperationOutcome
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

    private fun assertBothUnproven(source: String): Unit = runBlocking {
        val fixture = fixture(source)
        assertCallbackGraphUnproven(fixture, request())
        assertCallbackGraphUnproven(fixture, callees("entry"))
    }

    private fun relay(last: String, entry: String) =
        "fun last(block: () -> Int): Int = $last\nfun relay(block: () -> Int): Int = last(block)\n$entry"

    private companion object {
        const val SKIP = "0"
        const val ONCE = "block()"
        const val LITERAL = "fun entry(): Int = relay { proof.target() }\n"
        const val STORED = "fun entry(): Int { val run = { proof.target() }; return relay(run) }\n"
        const val OVERRIDABLE =
            "open class Base { open fun last(block: () -> Int): Int = 0 }\n" +
                "fun relay(block: () -> Int): Int = Base().last(block)\n"
    }
}
