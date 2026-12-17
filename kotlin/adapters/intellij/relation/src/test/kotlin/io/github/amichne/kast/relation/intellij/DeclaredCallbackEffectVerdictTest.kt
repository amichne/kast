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

class DeclaredCallbackEffectVerdictTest {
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
                    in escaping -> DeclaredCallbackEffectVerdict.Closable
                    CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED ->
                        DeclaredCallbackEffectVerdict.Contradicted(setOf(cause))
                    else -> DeclaredCallbackEffectVerdict.StillFailing
                }
            assertEquals(expected, CallbackInvocationFlowRead.Unavailable(cause).invokedByVerdict(), cause.name)
        }
        assertEquals(
            DeclaredCallbackEffectVerdict.StillFailing,
            CallbackInvocationFlowRead.ContractRejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
                .invokedByVerdict(),
        )
    }

    /**
     * `kast declared-effects check` reads a bodiless callable as missing proof. A query scan of the same callable must
     * reach the same verdict for each rule kind; an exhaustive empty scan would refute every rule that requires an
     * invocation.
     */
    @Test
    fun `a bodiless scan gets the verdict of the set check for every rule kind`() {
        val bodiless =
            DeclaredCallbackEffectEvidence.Scanned(
                invoked = false,
                obligations = setOf(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN),
                scan = CallbackInvocationScan.INCOMPLETE,
            )
        val check = DeclaredCallbackEffectEvidence.Unavailable(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN)
        // ZERO_OR_MORE is no admissible in-place rule, so only the admitted kinds have a verdict.
        for (kind in CallbackDependencyInvocationKind.entries) {
            val effect = (DeclaredCallbackEffect.InPlace.of(kind) as? Refinement.Refined)?.value ?: continue
            assertEquals(DeclaredCallbackEffectVerdict.Closable, bodiless.inPlaceVerdict(effect), kind.name)
            assertEquals(check.inPlaceVerdict(effect), bodiless.inPlaceVerdict(effect), kind.name)
        }
        assertEquals(DeclaredCallbackEffectVerdict.Closable, bodiless.invokedByVerdict())
        assertEquals(check.invokedByVerdict(), bodiless.invokedByVerdict())
        assertEquals(
            DeclaredCallbackEffectVerdict.Contradicted(setOf(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN)),
            DeclaredCallbackEffectEvidence.Scanned(false, emptySet(), CallbackInvocationScan.EXHAUSTIVE)
                .inPlaceVerdict(exactlyOnce),
        )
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
