@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackDependencyContract
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectLookup
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRule
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtFunction

/** The callable a literal is supplied to, when a bound pack rule names that exact callable and parameter. */
internal data class DeclaredCallbackSupply(
    val call: KtCallElement,
    val declaration: PsiNamedElement,
    val target: CompilerGroundedSymbolEvidence,
    val rule: DeclaredCallbackEffectRule,
    val inline: Boolean,
)

/** What the compiler-only read means for one applied rule. */
internal sealed interface DeclaredCallbackEffectVerdict {
    /** The compiler proved the answer itself; the rule changes nothing and is not reported as used. */
    data object CompilerProven : DeclaredCallbackEffectVerdict

    /** The compiler left the effect unproven for a reason the rule may close. */
    data object Closable : DeclaredCallbackEffectVerdict

    /** Stronger evidence refutes the rule. */
    data class Contradicted(val evidence: Set<CallbackInvocationFlowCause>) : DeclaredCallbackEffectVerdict

    /** The read failed for a reason no rule may close, such as a limit or a lost identity. */
    data object StillFailing : DeclaredCallbackEffectVerdict
}

/**
 * Looks up the rule for a literal supplied directly to a call. Only that first hop is ruled: a literal forwarded
 * through another function stays unproven, and nested owner reads never apply a rule.
 */
internal fun IntellijCallbackFlowContext.declaredSupply(
    literal: KtFunction,
    effects: DeclaredCallbackEffects,
): DeclaredCallbackSupply? {
    if (effects.bound.isEmpty()) return null
    val context = this
    val argument = classifyCallbackFunctionSupply(literal) as? IntellijCallbackLambdaSupply.Argument ?: return null
    val call = supplyingCallbackCall(argument.argument) ?: return null
    return context.observation.observedAnalyze(call) {
        val resolved = call.resolveCall() ?: return@observedAnalyze null
        val parameter = resolved.valueArgumentMapping[argument.expression]?.symbol ?: return@observedAnalyze null
        val symbol = resolved.signature.symbol as? KaNamedFunctionSymbol ?: return@observedAnalyze null
        val rule = declaredRule(context, symbol, parameter, effects) ?: return@observedAnalyze null
        val declaration = symbol.psi as? PsiNamedElement ?: return@observedAnalyze null
        val target = supplyTarget(context, symbol, declaration) ?: return@observedAnalyze null
        val inline = symbol.isInline && !parameter.isNoinline && !parameter.isCrossinline
        DeclaredCallbackSupply(call, declaration, target, rule, inline)
    }
}

/** The bound rule naming [symbol] and the position of [parameter], when one exists. */
private fun KaSession.declaredRule(
    context: IntellijCallbackFlowContext,
    symbol: KaNamedFunctionSymbol,
    parameter: KaValueParameterSymbol,
    effects: DeclaredCallbackEffects,
): DeclaredCallbackEffectRule? {
    val position =
        when (val parsed = ValueArgumentPosition.parse(symbol.valueParameters.indexOf(parameter))) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> return null
        }
    val identity =
        when (val projected = symbol.compilerProjection(this, observation = context.observation)) {
            is IntellijCompilerProjectionResult.Projected -> projected.projection.identity
            is IntellijCompilerProjectionResult.LocalRejected,
            IntellijCompilerProjectionResult.Unsupported -> return null
        }
    return when (val found = effects.find(identity, position)) {
        DeclaredCallbackEffectLookup.Undeclared -> null
        is DeclaredCallbackEffectLookup.Declared -> found.rule
    }
}

/** The workspace or library declaration a pack contract targets. */
internal fun KaSession.supplyTarget(
    context: IntellijCallbackFlowContext,
    symbol: KaNamedFunctionSymbol,
    declaration: PsiNamedElement,
): CompilerGroundedSymbolEvidence? = supplyTarget(context.targetRead, symbol, declaration)

internal fun KaSession.supplyTarget(
    read: CallbackTargetRead,
    symbol: KaNamedFunctionSymbol,
    declaration: PsiNamedElement,
): CompilerGroundedSymbolEvidence? {
    val file = declaration.containingFile?.virtualFile ?: return null
    return contractTarget(read, symbol, declaration, file)
}

/** Builds the pack contract for [supply]; its owner and occurrence are those of the supplying call. */
internal fun IntellijCallbackFlowContext.declaredContract(
    supply: DeclaredCallbackSupply
): Refinement<CallbackDependencyContract, CallbackInvocationFlowCause> {
    val occurrence =
        occurrence(supply.call.valueInvocationExpression())
            ?: return Refinement.Rejected(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
    val owner =
        owner(supply.call) ?: return Refinement.Rejected(CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE)
    return when (
        val contract =
            CallbackDependencyContract.fromPack(
                basis = scope.request.subject.lease.identity,
                occurrence = occurrence,
                owner = owner,
                target = supply.target,
                rule = supply.rule,
            )
    ) {
        is Refinement.Refined -> contract
        is Refinement.Rejected -> Refinement.Rejected(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
    }
}
