package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowFailure
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EffectRuleApplicationTest {
    private val exactlyOnce =
        (DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.EXACTLY_ONCE) as Refinement.Refined).value

    /** A rule supplies only the missing effect proof; it never answers for identity, staleness, or limits. */
    private val closable =
        setOf(
            CallbackInvocationFlowCause.EXTERNAL_CALLABLE,
            CallbackInvocationFlowCause.OUTSIDE_DOMAIN,
            CallbackInvocationFlowCause.NO_INVOCATION_PROVEN,
            // The scan cannot read the member that runs the lambda; a rule for that member supplies the effect.
            CallbackInvocationFlowCause.UNIMPLEMENTED_CALLEE,
            CallbackInvocationFlowCause.OVERRIDABLE_CALLEE,
            CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN,
        )

    private val refuting =
        setOf(
            CallbackInvocationFlowCause.STORED_CALLBACK,
            CallbackInvocationFlowCause.RETURNED_CALLBACK,
            CallbackInvocationFlowCause.PARAMETER_ESCAPES,
            CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED,
        )

    @Test
    fun `a rule closes only missing effect proof, is refuted by escape evidence, and leaves every other cause`() {
        for (cause in CallbackInvocationFlowCause.entries) {
            val expected =
                when (cause) {
                    in closable -> EffectRuleApplication.Closable
                    in refuting -> EffectRuleApplication.Contradicted(setOf(cause))
                    else -> EffectRuleApplication.StillFailing
                }
            assertEquals(
                expected,
                CallbackInvocationFlowRead.Unavailable(cause).declaredApplication(exactlyOnce),
                cause.name,
            )
        }
    }

    /**
     * An invoked-by rule claims the parameter leaves the callable, so escape is what it closes, not what refutes it.
     */
    @Test
    fun `an invoker rule closes escape, is refuted only by a contradiction, and leaves every other cause`() {
        val escaping =
            closable +
                setOf(
                    CallbackInvocationFlowCause.STORED_CALLBACK,
                    CallbackInvocationFlowCause.RETURNED_CALLBACK,
                    CallbackInvocationFlowCause.PARAMETER_ESCAPES,
                )
        for (cause in CallbackInvocationFlowCause.entries) {
            val expected =
                when (cause) {
                    in escaping -> EffectRuleApplication.Closable
                    CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED ->
                        EffectRuleApplication.Contradicted(setOf(cause))
                    else -> EffectRuleApplication.StillFailing
                }
            assertEquals(expected, CallbackInvocationFlowRead.Unavailable(cause).invokedByApplication(), cause.name)
        }
        assertEquals(
            EffectRuleApplication.StillFailing,
            CallbackInvocationFlowRead.ContractRejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
                .invokedByApplication(),
        )
    }

    /**
     * `kast declared-effects check` reads a bodiless callable as missing proof. A query scan of the same callable must
     * reach the same outcome for each rule kind; an exhaustive empty scan would refute every rule that requires an
     * invocation.
     */
    @Test
    fun `a bodiless scan gets the outcome of the set check for every rule kind`() {
        val bodiless =
            DeclaredCallbackEffectEvidence.Scanned(
                invoked = false,
                obligations = setOf(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN),
                scan = CallbackInvocationScan.INCOMPLETE,
            )
        val check = DeclaredCallbackEffectEvidence.Unavailable(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN)
        // ZERO_OR_MORE is no admissible in-place rule, so only the admitted kinds have an outcome.
        for (kind in CallbackDependencyInvocationKind.entries) {
            val effect = (DeclaredCallbackEffect.InPlace.of(kind) as? Refinement.Refined)?.value ?: continue
            assertEquals(EffectRuleApplication.Closable, bodiless.inPlaceApplication(effect), kind.name)
            assertEquals(check.inPlaceApplication(effect), bodiless.inPlaceApplication(effect), kind.name)
        }
        assertEquals(EffectRuleApplication.Closable, bodiless.invokedByApplication())
        assertEquals(check.invokedByApplication(), bodiless.invokedByApplication())
        assertEquals(
            EffectRuleApplication.Contradicted(setOf(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN)),
            DeclaredCallbackEffectEvidence.Scanned(false, emptySet(), CallbackInvocationScan.EXHAUSTIVE)
                .inPlaceApplication(exactlyOnce),
        )
    }

    @Test
    fun `a rejected contract read is never closed by a rule`() {
        assertEquals(
            EffectRuleApplication.StillFailing,
            CallbackInvocationFlowRead.ContractRejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
                .declaredApplication(exactlyOnce),
        )
    }
}
