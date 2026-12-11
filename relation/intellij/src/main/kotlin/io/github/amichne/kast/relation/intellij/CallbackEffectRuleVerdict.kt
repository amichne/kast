package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.protocol.contract.PacksCheckRuleProofDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleUnprovenDocument
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect

/**
 * What a `--packs` query does with one bound rule, from one compiler-only read of the rule's own parameter. A query
 * reads each call site, so a call that the parameter read cannot see can still give another answer at that site.
 */
internal sealed interface CallbackEffectRuleVerdict {
    /** The compiler leaves the rule's question open, and the rule closes it. */
    data object Applies : CallbackEffectRuleVerdict

    /** The compiler already proves the answer, so the rule changes nothing. */
    data class CompilerProven(val proof: PacksCheckRuleProofDocument) : CallbackEffectRuleVerdict

    /** The compiler refutes the rule, so a query keeps the rule in its evidence and fails closed. */
    data object Contradicted : CallbackEffectRuleVerdict

    /** The rule cannot close what the compiler leaves open. */
    data class Unproven(val reason: PacksCheckRuleUnprovenDocument) : CallbackEffectRuleVerdict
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
                if (causes().any { it.isLimit() }) PacksCheckRuleUnprovenDocument.LIMIT_REACHED
                else PacksCheckRuleUnprovenDocument.CAUSE_NOT_CLOSED
            )
    }
}

private fun DeclaredCallbackEffectEvidence.proof(): PacksCheckRuleProofDocument =
    when (this) {
        is DeclaredCallbackEffectEvidence.BinaryContract -> PacksCheckRuleProofDocument.BINARY_CONTRACT
        DeclaredCallbackEffectEvidence.PackContract,
        is DeclaredCallbackEffectEvidence.Scanned,
        is DeclaredCallbackEffectEvidence.Unavailable,
        DeclaredCallbackEffectEvidence.Failed -> PacksCheckRuleProofDocument.SCAN
    }

private fun DeclaredCallbackEffectEvidence.causes(): Set<CallbackInvocationFlowCause> =
    when (this) {
        is DeclaredCallbackEffectEvidence.Scanned -> obligations
        is DeclaredCallbackEffectEvidence.Unavailable -> setOf(cause)
        is DeclaredCallbackEffectEvidence.BinaryContract,
        DeclaredCallbackEffectEvidence.PackContract,
        DeclaredCallbackEffectEvidence.Failed -> emptySet()
    }

private fun CallbackInvocationFlowCause.isLimit(): Boolean =
    this == CallbackInvocationFlowCause.WORK_LIMIT_REACHED ||
        this == CallbackInvocationFlowCause.TIME_LIMIT_REACHED ||
        this == CallbackInvocationFlowCause.RESULT_LIMIT_REACHED ||
        this == CallbackInvocationFlowCause.BYTE_LIMIT_REACHED
