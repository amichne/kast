package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.workspace.contract.SemanticReadIdentity

/**
 * A set rule's statement that [invoker], a member of the rule's owner, later runs the callback that [target] received.
 * The named lexical [owner] contains the supplying call; the answer reports [invoker] as the body's caller. The rule
 * states no invocation count, and [invoker] is evidence, not a graph node, so a library member stays admissible. A call
 * inside another lambda has no named owner and stays outside this binding.
 */
@ConsistentCopyVisibility
data class CallbackDeclaredInvoker
private constructor(
    val basis: SemanticReadIdentity,
    val occurrence: RelationOccurrence,
    val owner: RelationCallableBody.Named,
    val target: CompilerGroundedSymbolEvidence,
    val position: ValueArgumentPosition,
    val rule: DeclaredCallbackEffectRuleIdentity,
    val invoker: CompilerGroundedSymbolEvidence,
) {
    companion object {
        /** The rule must name [target], this parameter, and [invoker]; the owner must contain the supplying call. */
        fun fromDeclaredEffect(
            basis: SemanticReadIdentity,
            occurrence: RelationOccurrence,
            owner: RelationCallableBody.Named,
            target: CompilerGroundedSymbolEvidence,
            invoker: CompilerGroundedSymbolEvidence,
            rule: DeclaredCallbackEffectRule,
        ): Refinement<CallbackDeclaredInvoker, CallbackInvocationFlowFailure> {
            val effect =
                when (val declared = rule.effect) {
                    is DeclaredCallbackEffect.InvokedBy -> declared
                    is DeclaredCallbackEffect.InPlace ->
                        return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
                }
            if (target.compilerIdentity != rule.callable || !effect.names(invoker))
                return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
            if (occurrence.file != owner.file || !owner.range.containsValueRange(occurrence.range))
                return Refinement.Rejected(CallbackInvocationFlowFailure.INVOCATION_OUTSIDE_OWNER)
            val signature =
                target.signature as? CanonicalCompilerSignature.Function
                    ?: return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
            if (rule.position.value !in signature.valueParameters.indices)
                return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
            if (invoker.signature !is CanonicalCompilerSignature.Function)
                return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
            return Refinement.Refined(
                CallbackDeclaredInvoker(basis, occurrence, owner, target, rule.position, rule.identity, invoker)
            )
        }
    }
}

/** The invoker is the member the rule names, by compiler identity and by simple name. */
private fun DeclaredCallbackEffect.InvokedBy.names(invoker: CompilerGroundedSymbolEvidence): Boolean =
    invoker.compilerIdentity == member && invoker.name == name
