package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtSuperExpression

/**
 * A callback scan reads the body of the declaration that the compiler resolves the call to. That body is the code that
 * runs only when the declaration has a body and no override can replace it. Otherwise the lambda goes to code that the
 * scan cannot read, so the scan cannot prove what runs or stores the lambda (#1632). A `super` call dispatches
 * statically, so no override replaces the body that it names.
 */
internal fun IntellijCallbackFlowContext.calleeBodyProof(
    function: KtNamedFunction,
    call: KtCallElement,
): Refinement<Unit, CallbackInvocationFlowCause> {
    if (function.bodyExpression == null) return Refinement.Rejected(CallbackInvocationFlowCause.UNIMPLEMENTED_CALLEE)
    if (call.isSuperCall()) return Refinement.Refined(Unit)
    return if (overridable(function)) Refinement.Rejected(CallbackInvocationFlowCause.OVERRIDABLE_CALLEE)
    else Refinement.Refined(Unit)
}

/** A member is overridable when neither it nor its class is final. A call can then reach an override of it. */
internal fun IntellijCallbackFlowContext.overridable(function: KtNamedFunction): Boolean =
    observation.observedAnalyze(function) {
        val symbol = function.symbol
        val owner = symbol.containingDeclaration as? KaClassSymbol
        owner != null && symbol.modality != KaSymbolModality.FINAL && owner.modality != KaSymbolModality.FINAL
    }

private fun KtCallElement.isSuperCall(): Boolean {
    val qualified = parent as? KtDotQualifiedExpression ?: return false
    return qualified.selectorExpression === this && qualified.receiverExpression is KtSuperExpression
}
