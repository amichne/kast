package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * A lambda inside another lambda runs only when the enclosing lambda runs. The callers answer of `target` and the
 * callees answer of the declaration that holds the lambdas read one proof, which covers each enclosing lambda.
 */
internal class NativeNestedLambdaRowsTest : NativeLambdaCompletenessFixtureTest() {
    fun testEachLambdaRunsInPlaceNamesTheCaller() = assertComplete(NESTED, request(), "entry" to IN_PLACE)

    /** `entry` calls `twice` itself, and calls it again in the outer lambda. */
    fun testEachLambdaRunsInPlaceNamesTheCallees() =
        assertComplete(NESTED, callees("entry"), "twice" to LEXICAL, "twice" to IN_PLACE, "target" to IN_PLACE)

    fun testAnOuterLambdaThatNothingInvokesNamesNoCaller() = assertComplete(NEVER_INVOKED_OUTER, request())

    fun testAnOuterLambdaThatNothingInvokesNamesOnlyItsReceiver() =
        assertComplete(NEVER_INVOKED_OUTER, callees("entry"), "skip" to LEXICAL)

    fun testAnInlineLambdaInALambdaThatNothingInvokesNamesNoCaller() = assertComplete(NEVER_INVOKED_INLINE, request())

    fun testAnInlineLambdaInALambdaThatNothingInvokesNamesNoCallee() =
        assertComplete(NEVER_INVOKED_INLINE, callees("entry"), "skip" to LEXICAL)

    /** Each read of the `Lazy` value can run the outer lambda, and no row names a reader. */
    fun testAnOuterLazyValueLeavesTheCallersQueryUnproven() = assertUnproven(LAZY_VALUE)

    fun testAnOuterLazyValueNamesNoCallee(): Unit = runBlocking {
        val fixture = fixture(LAZY_VALUE)
        val _ = assertCallbackGraphUnproven(fixture, callees("entry"))
        val query = callees("entry").copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
        assertEquals(emptySet<Any>(), partialResult(fixture.protocol().run(fixture, query)).rows())
    }

    /** The first read of the property runs both lambdas, so the edge is deferred and not in place. */
    fun testAnOuterLazyDelegateNamesTheProperty() =
        assertComplete(
            "fun twice(block: () -> Int): Int = block() + block()\nval client by lazy { twice { proof.target() } }\n",
            request(),
            "client" to
                RelationCallerAttributionDocument.CallbackDeferred(
                    CallbackEvidenceClassDocument.REVIEWED_STANDARD_LIBRARY_CONTRACT
                ),
        )

    /** `entry` runs the literal in the lambda that `twice` runs. */
    fun testALiteralThatIsInvokedInALambdaNamesTheCaller() =
        assertComplete(
            "fun twice(block: () -> Int): Int = block() + block()\n" +
                "fun entry(): Int = twice { ({ proof.target() })() }\n",
            request(),
            "entry" to IN_PLACE,
        )

    fun testAStoredLambdaThatItsOwnerInvokesKeepsTheCaller() =
        assertComplete(
            "fun twice(block: () -> Int): Int = block() + block()\n" +
                "fun entry(): Int { val run = { twice { proof.target() } }; return run() }\n",
            request(),
            "entry" to IN_PLACE,
        )

    fun testThreeLevelsInPlaceNameTheCaller() = assertComplete(threeLevels("twice"), request(), "entry" to IN_PLACE)

    fun testThreeLevelsInPlaceNameTheCallees() =
        assertComplete(
            threeLevels("twice"),
            callees("entry"),
            "twice" to LEXICAL,
            "twice" to IN_PLACE,
            "target" to IN_PLACE,
        )

    /** The middle lambda never runs, so the lambda in it never runs, but the outer lambda calls `skip`. */
    fun testAMiddleLambdaThatNothingInvokesEndsTheCallees() =
        assertComplete(threeLevels("skip"), callees("entry"), "twice" to LEXICAL, "skip" to IN_PLACE)

    fun testAMiddleLambdaThatNothingInvokesNamesNoCaller() = assertComplete(threeLevels("skip"), request())

    /** The inner lambda has a proof, and an override of `each` decides whether the outer lambda runs. */
    fun testOnlyTheOuterProofMissingLeavesBothQueriesUnproven(): Unit = runBlocking {
        val fixture = fixture(OVERRIDABLE_OUTER)
        for ((query, rows) in listOf(request() to emptySet(), callees("entry") to setOf("each" to LEXICAL))) {
            val _ = assertCallbackGraphUnproven(fixture, query)
            val partial = query.copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
            assertEquals(rows, partialResult(fixture.protocol().run(fixture, partial)).rows())
        }
    }

    private companion object {
        fun threeLevels(middle: String) =
            "fun twice(block: () -> Int): Int = block() + block()\nfun skip(block: () -> Int): Int = 0\n" +
                "fun entry(): Int = twice { $middle { twice { proof.target() } } }\n"

        const val OVERRIDABLE_OUTER =
            "fun twice(block: () -> Int): Int = block() + block()\n" +
                "open class Base { open fun each(block: () -> Int): Int = block() }\n" +
                "fun entry(base: Base): Int = base.each { twice { proof.target() } }\n"
        const val NESTED =
            "fun twice(block: () -> Int): Int = block() + block()\n" +
                "fun entry(): Int = twice { twice { proof.target() } }\n"
        const val NEVER_INVOKED_OUTER =
            "fun twice(block: () -> Int): Int = block() + block()\nfun skip(block: () -> Int): Int = 0\n" +
                "fun entry(): Int = skip { twice { proof.target() } }\n"
        const val NEVER_INVOKED_INLINE =
            "inline fun once(block: () -> Int): Int = block()\nfun skip(block: () -> Int): Int = 0\n" +
                "fun entry(): Int = skip { once { proof.target() } }\n"
        const val LAZY_VALUE =
            "fun twice(block: () -> Int): Int = block() + block()\n" +
                "fun entry(): Lazy<Int> = lazy { twice { proof.target() } }\n"
    }
}
