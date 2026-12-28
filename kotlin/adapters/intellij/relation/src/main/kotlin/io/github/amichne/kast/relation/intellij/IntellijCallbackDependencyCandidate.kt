@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.relation.contract.CallbackDependencyContractProvenance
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
 * effect, a reviewed lazy initializer or iteration action, or an inline parameter. No call is needed, so `kast
 * declared-effects check` reads a library rule's parameter exactly as a query reads the parameter a call maps.
 *
 * A declared contract and a reviewed model keep precedence, because each states more than an inline parameter: an
 * inline parameter proves only that the lambda runs before the function returns, any number of times.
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
        else if (inlinesCallback(symbol, parameter))
            Refinement.Refined(
                NativeDependencyCandidate.CallsInPlace(
                    CallbackDependencyInvocationKind.UNKNOWN,
                    DeclaredCallbackResultEffect.UNSPECIFIED,
                    CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER,
                )
            )
        else Refinement.Rejected(CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN)
    } else {
        when (val admitted = admitDeclaredCallbackInvocationKind(effects)) {
            is Refinement.Refined ->
                Refinement.Refined(
                    NativeDependencyCandidate.CallsInPlace(
                        admitted.value,
                        symbol.resultEffect(parameter),
                        contractProvenance(symbol, parameter),
                    )
                )
            is Refinement.Rejected -> admitted
        }
    }
}

/** An inline parameter proves the in-place run by itself, so a contract on it is not the only evidence. */
private fun contractProvenance(
    symbol: KaNamedFunctionSymbol,
    parameter: KaValueParameterSymbol,
): CallbackDependencyContractProvenance =
    if (inlinesCallback(symbol, parameter)) CallbackDependencyContractProvenance.KOTLIN_INLINE_BINARY_CONTRACT
    else CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT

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
        val provenance: CallbackDependencyContractProvenance,
    ) : NativeDependencyCandidate

    data object Iteration : NativeDependencyCandidate

    data object LazyInitializer : NativeDependencyCandidate
}
