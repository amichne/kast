package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleProofDocument
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect

/**
 * What a `--declared-effects` query does with one bound rule, from one compiler-only read of the rule's own parameter.
 * A query reads each call site, so a call that the parameter read cannot see can still give another answer at that
 * site.
 */
internal sealed interface EffectRuleCheck {
    /** The compiler leaves the rule's question open, and the rule closes it. */
    data object Applies : EffectRuleCheck

    /** The compiler already proves the answer, so the rule changes nothing. */
    data class CompilerProven(val proof: DeclaredEffectsCheckRuleProofDocument) : EffectRuleCheck

    /** The compiler refutes the rule, so a query keeps the rule in its evidence and fails closed. */
    data object Contradicted : EffectRuleCheck

    /** The rule cannot close what the compiler leaves open. */
    data class Unproven(val reason: DeclaredEffectsCheckRuleNotAppliedReasonDocument) : EffectRuleCheck
}

/**
 * Gives the outcome that a query applies to the same evidence. A limit fails the read, so it never gives [Applies]: a
 * rule that the check could not finish reading is unproven.
 */
internal fun DeclaredCallbackEffectEvidence.ruleCheck(effect: DeclaredCallbackEffect): EffectRuleCheck {
    val application =
        when (effect) {
            is DeclaredCallbackEffect.InPlace -> inPlaceApplication(effect)
            is DeclaredCallbackEffect.InvokedBy -> invokedByApplication()
        }
    return when (application) {
        EffectRuleApplication.Closable -> EffectRuleCheck.Applies
        EffectRuleApplication.CompilerProven -> EffectRuleCheck.CompilerProven(proof())
        is EffectRuleApplication.Contradicted -> EffectRuleCheck.Contradicted
        EffectRuleApplication.StillFailing ->
            EffectRuleCheck.Unproven(
                if (causes().any { it.isLimit() }) DeclaredEffectsCheckRuleNotAppliedReasonDocument.LIMIT_REACHED
                else DeclaredEffectsCheckRuleNotAppliedReasonDocument.CAUSE_NOT_CLOSED
            )
    }
}

private fun DeclaredCallbackEffectEvidence.proof(): DeclaredEffectsCheckRuleProofDocument =
    when (this) {
        is DeclaredCallbackEffectEvidence.BinaryContract -> DeclaredEffectsCheckRuleProofDocument.BINARY_CONTRACT
        DeclaredCallbackEffectEvidence.DeclaredEffectContract,
        is DeclaredCallbackEffectEvidence.Scanned,
        is DeclaredCallbackEffectEvidence.Unavailable,
        DeclaredCallbackEffectEvidence.Failed -> DeclaredEffectsCheckRuleProofDocument.SCAN
    }

private fun DeclaredCallbackEffectEvidence.causes(): Set<CallbackInvocationFlowCause> =
    when (this) {
        is DeclaredCallbackEffectEvidence.Scanned -> obligations
        is DeclaredCallbackEffectEvidence.Unavailable -> setOf(cause)
        is DeclaredCallbackEffectEvidence.BinaryContract,
        DeclaredCallbackEffectEvidence.DeclaredEffectContract,
        DeclaredCallbackEffectEvidence.Failed -> emptySet()
    }

private fun CallbackInvocationFlowCause.isLimit(): Boolean =
    this == CallbackInvocationFlowCause.WORK_LIMIT_REACHED ||
        this == CallbackInvocationFlowCause.TIME_LIMIT_REACHED ||
        this == CallbackInvocationFlowCause.RESULT_LIMIT_REACHED ||
        this == CallbackInvocationFlowCause.BYTE_LIMIT_REACHED
