package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.directory
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * A CALLERS query in the directory `inside`, for a lambda that `entry` supplies in the directory `outside`. A run that
 * no row names can be in either directory, so only a proof of each run permits a complete answer without a row.
 */
internal class NativeScopedLambdaRowsTest : NativeLambdaCompletenessFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    /** `entry` runs the lambda now, outside. `reader` can run it again, inside. */
    fun testAnInsideReceiverThatAlsoKeepsTheLambdaIsUnproven() =
        assertScopedUnproven(inside = BOTH + READER, outside = ENTRY_BOTH)

    fun testAnOutsideReceiverThatAlsoKeepsTheLambdaIsUnproven() =
        assertScopedUnproven(inside = READER, outside = BOTH + ENTRY_BOTH)

    /** Only a reader of the value runs the lambda, and the reader is inside. */
    fun testAnOutsideLazyValueIsUnproven() =
        assertScopedUnproven(inside = READER, outside = "fun entry(): Lazy<Int> = lazy { proof.target() }\n")

    fun testAnOutsideReceiverThatOnlyKeepsTheLambdaIsUnproven() =
        assertScopedUnproven(
            inside = READER,
            outside =
                "fun later(block: () -> Int): Lazy<Int> = lazy { block() }\n" +
                    "fun entry(): Lazy<Int> = later { proof.target() }\n",
        )

    /** The control: `entry` is the only runner, and it is outside. */
    fun testAnInsideReceiverThatOnlyRunsTheLambdaIsComplete() =
        assertScopedComplete(inside = TWICE, outside = ENTRY_TWICE)

    fun testAnOutsideReceiverThatOnlyRunsTheLambdaIsComplete() =
        assertScopedComplete(inside = "fun other(): Int = 0\n", outside = TWICE + ENTRY_TWICE)

    /** The control: nothing runs the lambda, so no declaration inside can. */
    fun testAnOutsideLambdaThatNothingRunsIsComplete() =
        assertScopedComplete(
            inside = "fun other(): Int = 0\n",
            outside = "fun skip(block: () -> Int): Int = 0\nfun entry(): Int = skip { proof.target() }\n",
        )

    private fun assertScopedUnproven(inside: String, outside: String): Unit = runBlocking {
        val _ = assertCallbackGraphUnproven(scoped(inside, outside), callersInside())
    }

    private fun assertScopedComplete(inside: String, outside: String): Unit = runBlocking {
        val fixture = scoped(inside, outside)
        assertEquals(emptySet<Any>(), completeResult(fixture.protocol().run(fixture, callersInside())).rows())
    }

    private fun callersInside(): QueryRunRequest.Run =
        request(destination = directory("${NativeScopedTraceFixture.SOURCE_DIRECTORY}/inside"))

    private fun scoped(inside: String, outside: String): NativeScopedTraceFixture =
        prepare(
            listOf(
                "Targets.kt" to "package proof\nfun target() = 1\n",
                "inside/Inside.kt" to "package consumer\n$inside",
                "outside/Outside.kt" to "package consumer\n$outside",
            ),
            "stdlib-run-catching.json",
        )

    private companion object {
        const val BOTH = "fun both(block: () -> Int): Lazy<Int> { block(); return lazy { block() } }\n"
        const val TWICE = "fun twice(block: () -> Int): Int = block() + block()\n"
        const val READER = "fun reader(): Int = entry().value\n"
        const val ENTRY_BOTH = "fun entry(): Lazy<Int> = both { proof.target() }\n"
        const val ENTRY_TWICE = "fun entry(): Int = twice { proof.target() }\n"
    }
}
