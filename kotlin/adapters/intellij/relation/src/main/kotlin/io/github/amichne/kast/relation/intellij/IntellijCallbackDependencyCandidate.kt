@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.DeclaredCallbackResultEffect
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.contracts.description.KaContractCallsInPlaceContractEffectDeclaration
import org.jetbrains.kotlin.analysis.api.contracts.description.KaContractReturnsResultOfEffectDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType

/**
 * What a compiled callable declares for one function-typed parameter, read from the symbol alone: a `callsInPlace`
 * effect, a reviewed lazy initializer or iteration action, or else an inline parameter. No call is needed, so `kast
 * packs check` reads a library rule's parameter exactly as a query reads the parameter a call maps. A declared count
 * and a reviewed model are stronger than the inline modifier, so they keep precedence.
 */
internal fun KaSession.dependencyCandidate(
    symbol: KaNamedFunctionSymbol,
    parameter: KaValueParameterSymbol,
): Refinement<NativeDependencyCandidate, CallbackInvocationFlowCause> {
    if (parameter.returnType !is KaFunctionType)
        return Refinement.Rejected(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
    val effects =
        symbol.contractEffects
            .filterIsInstance<KaContractCallsInPlaceContractEffectDeclaration>()
            .filter { it.valueParameterReference.symbol == parameter }
            .map { it.invocationKind }
    return if (effects.isEmpty()) {
        if (symbol.isLazyInitializer(parameter)) Refinement.Refined(NativeDependencyCandidate.LazyInitializer)
        else if (symbol.isIterationAction(parameter)) Refinement.Refined(NativeDependencyCandidate.Iteration)
        else if (symbol.inlines(parameter)) Refinement.Refined(NativeDependencyCandidate.InlineParameter)
        else Refinement.Rejected(CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN)
    } else {
        when (val admitted = admitDeclaredCallbackInvocationKind(effects)) {
            is Refinement.Refined ->
                Refinement.Refined(
                    NativeDependencyCandidate.CallsInPlace(admitted.value, symbol.resultEffect(parameter))
                )
            is Refinement.Rejected -> admitted
        }
    }
}

/** The language forbids an inline callable to store this lambda: it runs only before the call returns. */
internal fun KaNamedFunctionSymbol.inlines(parameter: KaValueParameterSymbol): Boolean =
    classifyInlineCallback(
        isInline,
        parameter.isNoinline,
        parameter.isCrossinline,
        parameter.returnType is KaFunctionType,
    ) == InlineCallbackClassification.INLINE

private fun KaNamedFunctionSymbol.resultEffect(parameter: KaValueParameterSymbol): DeclaredCallbackResultEffect =
    if (
        contractEffects.filterIsInstance<KaContractReturnsResultOfEffectDeclaration>().any {
            it.valueParameterReference.symbol == parameter
        }
    )
        DeclaredCallbackResultEffect.RETURNS_RESULT_OF
    else DeclaredCallbackResultEffect.UNSPECIFIED

/** The workspace root, observation, and work allowance that ground a contract or invoker target. */
internal class CallbackTargetRead(
    val workspaceRoot: CanonicalWorkspaceRoot,
    val observation: IntellijReadObservation,
    val workAllowance: WorkAllowance,
)

internal val IntellijCallbackFlowContext.targetRead: CallbackTargetRead
    get() =
        CallbackTargetRead(
            scope.request.subject.lease.workspaceRoot,
            observation,
            scope.request.budget.resources.workAllowance,
        )

internal sealed interface NativeDependencyCandidate {
    data class CallsInPlace(
        val kind: CallbackDependencyInvocationKind,
        val resultEffect: DeclaredCallbackResultEffect,
    ) : NativeDependencyCandidate

    data object Iteration : NativeDependencyCandidate

    data object LazyInitializer : NativeDependencyCandidate

    /** In place by the language rule for inline parameters; the binary states no count. */
    data object InlineParameter : NativeDependencyCandidate
}
