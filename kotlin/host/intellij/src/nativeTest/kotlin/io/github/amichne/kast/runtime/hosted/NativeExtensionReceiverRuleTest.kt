package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleProofDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import kotlinx.coroutines.runBlocking

/**
 * Extension overloads that differ only by receiver, such as `kotlin.collections.associateWith` on `Iterable` and on
 * `Array`. Only a rule's `receiver` can select one of them.
 */
internal class NativeExtensionReceiverRuleTest : NativeDeclaredEffectSetFixtureTest() {
    /** Owner, name and value parameters alone name no extension, so the rule binds nothing and rejects the run. */
    fun testARuleWithoutAReceiverBindsNoExtensionOverload(): Unit = runBlocking {
        val fixture = prepare("stdlib-extension-no-receiver.json")
        val failure = bindingFailure(fixture) as QueryDeclaredEffectSetFailureDocument.RuleUnresolved
        assertEquals("stdlib.associateWith", failure.rule.rule.value)
        assertEquals(
            listOf("stdlib.associateWith" to DeclaredEffectsCheckRuleBindingDocument.Invalid(failure)),
            checkedRules(fixture),
        )
    }

    /**
     * The receiver selects the `Iterable` overload. The compiler proves its inline parameter, so the run binds the
     * rule, completes, and applies none.
     */
    fun testAReceiverSelectsExactlyOneExtensionOverload(): Unit = runBlocking {
        val fixture =
            prepare(
                "stdlib-extension-receiver.json",
                "package consumer\nfun caller() = listOf(1).associateWith { proof.target() }\n",
            )
        assertEquals(
            listOf(
                "stdlib.associateWith" to
                    DeclaredEffectsCheckRuleBindingDocument.CompilerProven(
                        DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                        DeclaredEffectsCheckRuleProofDocument.INLINE_PARAMETER,
                    )
            ),
            checkedRules(fixture),
        )
        val result = complete(fixture)
        assertEquals(
            listOf("acme-stdlib" to emptyList<String>()),
            result.question.proofModel.declaredEffectSets.values.map { set ->
                set.id.value to set.rules.values.map { rule -> rule.id.value }
            },
        )
        assertEquals(1, result.items.values.size)
    }

    /** A receiver on a rule for a function without one binds nothing. */
    fun testAReceiverOnAFunctionWithoutOneIsUnresolved(): Unit = runBlocking {
        val fixture = prepare("stdlib-top-level-receiver.json")
        val failure = bindingFailure(fixture) as QueryDeclaredEffectSetFailureDocument.RuleUnresolved
        assertEquals("stdlib.runCatching", failure.rule.rule.value)
    }

    private fun prepare(set: String, caller: String? = null): NativeScopedTraceFixture =
        prepare(
            listOfNotNull("Targets.kt" to "package proof\nfun target() = 1\n", caller?.let { "Caller.kt" to it }),
            set,
        )
}
