package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowFailure
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeclaredCallbackEffectVerdictTest {
    private val exactlyOnce =
        (DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.EXACTLY_ONCE) as Refinement.Refined).value

    /** A rule supplies only the missing effect proof; it never answers for identity, staleness, or limits. */
    private val closable =
        setOf(
            CallbackInvocationFlowCause.EXTERNAL_CALLABLE,
            CallbackInvocationFlowCause.OUTSIDE_DOMAIN,
            CallbackInvocationFlowCause.NO_INVOCATION_PROVEN,
            CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN,
        )

    private val refuting =
        setOf(
            CallbackInvocationFlowCause.STORED_CALLBACK,
            CallbackInvocationFlowCause.RETURNED_CALLBACK,
            CallbackInvocationFlowCause.PARAMETER_ESCAPES,
            CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED,
        )

    @Test
    fun `a rule closes only missing effect proof, is refuted by escape evidence, and leaves every other cause`() {
        for (cause in CallbackInvocationFlowCause.entries) {
            val expected =
                when (cause) {
                    in closable -> DeclaredCallbackEffectVerdict.Closable
                    in refuting -> DeclaredCallbackEffectVerdict.Contradicted(setOf(cause))
                    else -> DeclaredCallbackEffectVerdict.StillFailing
                }
            assertEquals(
                expected,
                CallbackInvocationFlowRead.Unavailable(cause).declaredVerdict(exactlyOnce),
                cause.name,
            )
        }
    }

    @Test
    fun `a rejected contract read is never closed by a rule`() {
        assertEquals(
            DeclaredCallbackEffectVerdict.StillFailing,
            CallbackInvocationFlowRead.ContractRejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
                .declaredVerdict(exactlyOnce),
        )
    }
}
