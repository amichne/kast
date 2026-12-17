package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import kotlinx.coroutines.runBlocking

/**
 * An inline function with a functional interface parameter. The compiler inlines only function-typed parameters, so the
 * SAM-converted lambda is an interface instance that the function can store, and the inline modifier proves nothing.
 */
internal class NativeInlineSamParameterRuleTest : NativeDeclaredEffectSetFixtureTest() {
    /** The check scans the body instead, which stores the block, so it refutes the in-place rule. */
    fun testAnInlineFunctionDoesNotProveItsSamParameter(): Unit = runBlocking {
        val fixture = prepare(listOf("Targets.kt" to SOURCE), "workspace-sam-parameter.json")
        assertEquals(
            listOf(
                "defer.block" to
                    DeclaredEffectsCheckRuleBindingDocument.Contradicted(
                        DeclaredEffectsCheckRuleOriginDocument.WORKSPACE
                    )
            ),
            checkedRules(fixture),
        )
    }

    private companion object {
        const val SOURCE =
            "package proof\nfun target() = 1\nobject Deferred { var last: Runnable? = null }\n" +
                "@Suppress(\"NOTHING_TO_INLINE\")\ninline fun defer(block: Runnable) { Deferred.last = block }\n"
    }
}
