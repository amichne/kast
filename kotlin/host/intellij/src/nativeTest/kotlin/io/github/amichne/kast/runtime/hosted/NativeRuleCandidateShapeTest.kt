package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.protocol.contract.PacksCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleProofDocument
import kotlinx.coroutines.runBlocking

/**
 * A rule without a receiver names only a function without one, so extension functions of the same name and arity are
 * excluded before they use the candidate budget. More of them than the budget holds must not hide the one target.
 */
internal class NativeRuleCandidateShapeTest : NativeCallbackEffectPackFixtureTest() {
    fun testExtensionsBeyondTheCandidateBudgetDoNotHideTheTargetWithoutAReceiver(): Unit = runBlocking {
        val fixture = prepare(listOf("Targets.kt" to SOURCE), "workspace-extension-crowd.json")
        assertEquals(
            listOf(
                "step.block" to
                    PacksCheckRuleBindingDocument.CompilerProven(
                        PacksCheckRuleOriginDocument.WORKSPACE,
                        PacksCheckRuleProofDocument.INLINE_PARAMETER,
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
