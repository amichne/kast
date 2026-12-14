package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * A callback scan reads the body of the declaration that the compiler resolves the call to. That body is the code that
 * runs only when the declaration has a body and no override can replace it. Otherwise the lambda goes to code that the
 * scan cannot read, so the scan cannot prove what runs or stores the lambda (#1632).
 */
internal fun IntellijCallbackFlowContext.calleeBodyProof(
    function: KtNamedFunction
): Refinement<Unit, CallbackInvocationFlowCause> {
    if (function.bodyExpression == null) return Refinement.Rejected(CallbackInvocationFlowCause.UNIMPLEMENTED_CALLEE)
    val overridable =
        observation.observedAnalyze(function) {
            val symbol = function.symbol
            val owner = symbol.containingDeclaration as? KaClassSymbol
            owner != null && symbol.modality != KaSymbolModality.FINAL && owner.modality != KaSymbolModality.FINAL
        }
    return if (overridable) Refinement.Rejected(CallbackInvocationFlowCause.OVERRIDABLE_CALLEE)
    else Refinement.Refined(Unit)
}
