package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.InPlaceProofKind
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

    /** Evidence without the rule already gives the answer, so the rule changes nothing. [proof] names that evidence. */
    data class AlreadyAnswered(val proof: InPlaceProofKind) : EffectRuleCheck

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
        EffectRuleApplication.CompilerProven -> EffectRuleCheck.AlreadyAnswered(proof())
        is EffectRuleApplication.Contradicted -> EffectRuleCheck.Contradicted
        EffectRuleApplication.StillFailing ->
            EffectRuleCheck.Unproven(
                causes().firstNotNullOfOrNull { it.limitReason() }
                    ?: DeclaredEffectsCheckRuleNotAppliedReasonDocument.CAUSE_NOT_CLOSED
            )
    }
}

private fun DeclaredCallbackEffectEvidence.proof(): InPlaceProofKind =
    when (this) {
        is DeclaredCallbackEffectEvidence.BinaryContract -> InPlaceProofKind.BINARY_CONTRACT
        DeclaredCallbackEffectEvidence.DeclaredEffectContract,
        is DeclaredCallbackEffectEvidence.Scanned,
        is DeclaredCallbackEffectEvidence.Unavailable,
        DeclaredCallbackEffectEvidence.Failed -> InPlaceProofKind.COMPILER_SCAN
    }

private fun DeclaredCallbackEffectEvidence.causes(): Set<CallbackInvocationFlowCause> =
    when (this) {
        is DeclaredCallbackEffectEvidence.Scanned -> obligations
        is DeclaredCallbackEffectEvidence.Unavailable -> setOf(cause)
        is DeclaredCallbackEffectEvidence.BinaryContract,
        DeclaredCallbackEffectEvidence.DeclaredEffectContract,
        DeclaredCallbackEffectEvidence.Failed -> emptySet()
    }

/** The limit that stopped the read, each as its own reason, or none when [this] is not a limit. */
internal fun CallbackInvocationFlowCause.limitReason(): DeclaredEffectsCheckRuleNotAppliedReasonDocument? =
    when (this) {
        CallbackInvocationFlowCause.WORK_LIMIT_REACHED ->
            DeclaredEffectsCheckRuleNotAppliedReasonDocument.WORK_LIMIT_REACHED
        CallbackInvocationFlowCause.TIME_LIMIT_REACHED ->
            DeclaredEffectsCheckRuleNotAppliedReasonDocument.TIME_LIMIT_REACHED
        CallbackInvocationFlowCause.RESULT_LIMIT_REACHED ->
            DeclaredEffectsCheckRuleNotAppliedReasonDocument.RESULT_LIMIT_REACHED
        CallbackInvocationFlowCause.BYTE_LIMIT_REACHED ->
            DeclaredEffectsCheckRuleNotAppliedReasonDocument.BYTE_LIMIT_REACHED
        CallbackInvocationFlowCause.FINALLY_UNSUPPORTED,
        CallbackInvocationFlowCause.ABRUPT_COMPLETION,
        CallbackInvocationFlowCause.STORED_CALLBACK,
        CallbackInvocationFlowCause.RETURNED_CALLBACK,
        CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY,
        CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE,
        CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING,
        CallbackInvocationFlowCause.SUPPLIER_TARGET_MISMATCH,
        CallbackInvocationFlowCause.SUPPLIER_INVOCATION_UNAVAILABLE,
        CallbackInvocationFlowCause.SUPPLIER_INVOCATION_MISMATCH,
        CallbackInvocationFlowCause.SUPPLIER_BINDING_REJECTED,
        CallbackInvocationFlowCause.SUPPLIER_ARGUMENT_UNAVAILABLE,
        CallbackInvocationFlowCause.UNRESOLVED_PARAMETER_REFERENCE,
        CallbackInvocationFlowCause.EXTERNAL_CALLABLE,
        CallbackInvocationFlowCause.OUTSIDE_DOMAIN,
        CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN,
        CallbackInvocationFlowCause.DEPENDENCY_DEFERRED_MODEL_UNPROVEN,
        CallbackInvocationFlowCause.DEPENDENCY_BINARY_UNAVAILABLE,
        CallbackInvocationFlowCause.DEPENDENCY_BINARY_CHANGED,
        CallbackInvocationFlowCause.DEPENDENCY_TARGET_UNAVAILABLE,
        CallbackInvocationFlowCause.PARAMETER_ESCAPES,
        CallbackInvocationFlowCause.CALLBACK_CYCLE,
        CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION,
        CallbackInvocationFlowCause.NO_INVOCATION_PROVEN,
        CallbackInvocationFlowCause.UNIMPLEMENTED_CALLEE,
        CallbackInvocationFlowCause.OVERRIDABLE_CALLEE,
        CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED -> null
    }
