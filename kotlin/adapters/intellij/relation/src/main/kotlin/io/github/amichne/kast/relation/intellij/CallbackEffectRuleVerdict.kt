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
internal sealed interface CallbackEffectRuleVerdict {
    /** The compiler leaves the rule's question open, and the rule closes it. */
    data object Applies : CallbackEffectRuleVerdict

    /** The compiler already proves the answer, so the rule changes nothing. */
    data class CompilerProven(val proof: DeclaredEffectsCheckRuleProofDocument) : CallbackEffectRuleVerdict

    /** The compiler refutes the rule, so a query keeps the rule in its evidence and fails closed. */
    data object Contradicted : CallbackEffectRuleVerdict

    /** The rule cannot close what the compiler leaves open. */
    data class Unproven(val reason: DeclaredEffectsCheckRuleNotAppliedReasonDocument) : CallbackEffectRuleVerdict
}

/**
 * Applies the verdict a query applies to the same evidence. A limit fails the read, so it never gives [Applies]: a rule
 * that the check could not finish reading is unproven.
 */
internal fun DeclaredCallbackEffectEvidence.ruleVerdict(effect: DeclaredCallbackEffect): CallbackEffectRuleVerdict {
    val verdict =
        when (effect) {
            is DeclaredCallbackEffect.InPlace -> inPlaceVerdict(effect)
            is DeclaredCallbackEffect.InvokedBy -> invokedByVerdict()
        }
    return when (verdict) {
        DeclaredCallbackEffectVerdict.Closable -> CallbackEffectRuleVerdict.Applies
        DeclaredCallbackEffectVerdict.CompilerProven -> CallbackEffectRuleVerdict.CompilerProven(proof())
        is DeclaredCallbackEffectVerdict.Contradicted -> CallbackEffectRuleVerdict.Contradicted
        DeclaredCallbackEffectVerdict.StillFailing ->
            CallbackEffectRuleVerdict.Unproven(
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
