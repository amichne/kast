package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleProofDocument
import kotlinx.coroutines.runBlocking

/**
 * A rule without a receiver names only a function without one, so extension functions of the same name and arity are
 * excluded before they use the candidate budget. More of them than the budget holds must not hide the one target.
 */
internal class NativeRuleCandidateShapeTest : NativeDeclaredEffectSetFixtureTest() {
    fun testExtensionsBeyondTheCandidateBudgetDoNotHideTheTargetWithoutAReceiver(): Unit = runBlocking {
        val fixture = prepare(listOf("Targets.kt" to SOURCE), "workspace-extension-crowd.json")
        assertEquals(
            listOf(
                "step.block" to
                    DeclaredEffectsCheckRuleBindingDocument.CompilerProven(
                        DeclaredEffectsCheckRuleOriginDocument.WORKSPACE,
                        DeclaredEffectsCheckRuleProofDocument.INLINE_PARAMETER,
                    )
            ),
            checkedRules(fixture),
        )
    }

    private companion object {
        /** One more extension than the candidate budget of 64, each on its own receiver class. */
        val SOURCE =
            "package proof\nfun target() = 1\ninline fun step(block: () -> Unit) = block()\n" +
                (0..64).joinToString("") { "class R$it\nfun R$it.step(block: () -> Unit) = block()\n" }
    }
}
