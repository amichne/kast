package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.InPlaceProofKind
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateName
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * `kast declared-effects check` reports for each rule the outcome a query applies to the same compiler-only evidence.
 */
class EffectRuleCheckTest {
    private val exactlyOnce = inPlace(CallbackDependencyInvocationKind.EXACTLY_ONCE)
    private val atMostOnce = inPlace(CallbackDependencyInvocationKind.AT_MOST_ONCE)
    private val invokedBy =
        DeclaredCallbackEffect.InvokedBy(
            refined(
                CanonicalCompilerSignature.function(
                    rawQualifiedIdentity = "steps.Steps.run",
                    rawReceiverType = null,
                    rawContextReceiverTypes = emptyList(),
                    rawValueParameterTypes = emptyList(),
                    rawTypeParameterCount = 0,
                )
            )
                as CanonicalCompilerSignature.Function,
            refined(SymbolDiscoveryCandidateName.parse("run")),
        )

    @Test
    fun `a rule applies where the compiler leaves its question open`() {
        assertEquals(
            EffectRuleCheck.Applies,
            scanned(false, CallbackInvocationFlowCause.NO_INVOCATION_PROVEN).ruleCheck(exactlyOnce),
        )
        assertEquals(
            EffectRuleCheck.Applies,
            DeclaredCallbackEffectEvidence.Unavailable(CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN)
                .ruleCheck(invokedBy),
        )
        assertEquals(
            EffectRuleCheck.Applies,
            scanned(false, CallbackInvocationFlowCause.PARAMETER_ESCAPES).ruleCheck(invokedBy),
        )
    }

    @Test
    fun `a compiler proof names its source, and the rule changes nothing`() {
        assertEquals(
            EffectRuleCheck.AlreadyAnswered(InPlaceProofKind.COMPILER_SCAN),
            DeclaredCallbackEffectEvidence.Scanned(true, emptySet(), CallbackInvocationScan.EXHAUSTIVE)
                .ruleCheck(exactlyOnce),
        )
        assertEquals(
            EffectRuleCheck.AlreadyAnswered(InPlaceProofKind.BINARY_CONTRACT),
            DeclaredCallbackEffectEvidence.BinaryContract(CallbackDependencyInvocationKind.EXACTLY_ONCE)
                .ruleCheck(exactlyOnce),
        )
    }

    @Test
    fun `evidence that refutes the rule contradicts it`() {
        assertEquals(
            EffectRuleCheck.Contradicted,
            DeclaredCallbackEffectEvidence.BinaryContract(CallbackDependencyInvocationKind.EXACTLY_ONCE)
                .ruleCheck(atMostOnce),
        )
        assertEquals(
            EffectRuleCheck.Contradicted,
            scanned(false, CallbackInvocationFlowCause.STORED_CALLBACK).ruleCheck(exactlyOnce),
        )
        assertEquals(
            EffectRuleCheck.Contradicted,
            DeclaredCallbackEffectEvidence.Scanned(true, emptySet(), CallbackInvocationScan.EXHAUSTIVE)
                .ruleCheck(invokedBy),
        )
        assertEquals(
            EffectRuleCheck.Contradicted,
            DeclaredCallbackEffectEvidence.BinaryContract(CallbackDependencyInvocationKind.EXACTLY_ONCE)
                .ruleCheck(invokedBy),
        )
    }

    /** A check that could not finish its read never reports that a query applies the rule. */
    @Test
    fun `a limit leaves the rule unproven, even beside a cause the rule closes`() {
        // Each limit keeps its own reason, so a client can tell a time limit from a work limit.
        val limits =
            listOf(
                CallbackInvocationFlowCause.WORK_LIMIT_REACHED to
                    DeclaredEffectsCheckRuleNotAppliedReasonDocument.WORK_LIMIT_REACHED,
                CallbackInvocationFlowCause.TIME_LIMIT_REACHED to
                    DeclaredEffectsCheckRuleNotAppliedReasonDocument.TIME_LIMIT_REACHED,
                CallbackInvocationFlowCause.RESULT_LIMIT_REACHED to
                    DeclaredEffectsCheckRuleNotAppliedReasonDocument.RESULT_LIMIT_REACHED,
                CallbackInvocationFlowCause.BYTE_LIMIT_REACHED to
                    DeclaredEffectsCheckRuleNotAppliedReasonDocument.BYTE_LIMIT_REACHED,
            )
        for ((limit, reason) in limits) {
            for (effect in listOf(exactlyOnce, invokedBy)) {
                assertEquals(
                    EffectRuleCheck.Unproven(reason),
                    DeclaredCallbackEffectEvidence.Unavailable(limit).ruleCheck(effect),
                    "$limit $effect",
                )
                assertEquals(
                    EffectRuleCheck.Unproven(reason),
                    scanned(false, CallbackInvocationFlowCause.NO_INVOCATION_PROVEN, limit).ruleCheck(effect),
                    "$limit $effect",
                )
            }
        }
    }

    @Test
    fun `a failed read or a cause no rule closes leaves the rule unproven`() {
        for (effect in listOf(exactlyOnce, invokedBy)) {
            assertEquals(
                EffectRuleCheck.Unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.CAUSE_NOT_CLOSED),
                DeclaredCallbackEffectEvidence.Failed.ruleCheck(effect),
            )
            assertEquals(
                EffectRuleCheck.Unproven(DeclaredEffectsCheckRuleNotAppliedReasonDocument.CAUSE_NOT_CLOSED),
                DeclaredCallbackEffectEvidence.Unavailable(CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE)
                    .ruleCheck(effect),
            )
        }
    }

    private fun scanned(invoked: Boolean, vararg obligations: CallbackInvocationFlowCause) =
        DeclaredCallbackEffectEvidence.Scanned(invoked, obligations.toSet(), CallbackInvocationScan.INCOMPLETE)

    private fun inPlace(kind: CallbackDependencyInvocationKind) = refined(DeclaredCallbackEffect.InPlace.of(kind))

    private fun <Value> refined(value: Refinement<Value, *>): Value =
        when (value) {
            is Refinement.Refined -> value.value
            is Refinement.Rejected -> error("fixture value rejected: ${value.failure}")
        }
}
