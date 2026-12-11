@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackDependencyContract
import io.github.amichne.kast.relation.contract.CallbackDependencyContractAuthority
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackInvocationFlow
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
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
): CompilerGroundedSymbolEvidence? {
    val file = declaration.containingFile?.virtualFile ?: return null
    return contractTarget(context, symbol, declaration, file)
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

/**
 * Classifies the compiler-only read against an in-place rule. A rule never overrides stronger evidence: a stored,
 * returned, or escaping parameter, a different binary contract, or an exhaustive scan that finds no invocation of a
 * rule that requires one, refutes it.
 */
internal fun CallbackInvocationFlowRead.declaredVerdict(
    effect: DeclaredCallbackEffect.InPlace
): DeclaredCallbackEffectVerdict =
    when (this) {
        is CallbackInvocationFlowRead.Immutable,
        is CallbackInvocationFlowRead.ContractRejected -> DeclaredCallbackEffectVerdict.StillFailing
        is CallbackInvocationFlowRead.Unavailable -> setOf(cause).declaredVerdict()
        is CallbackInvocationFlowRead.Observed -> flow.declaredVerdict(effect)
    }

private fun CallbackInvocationFlow.declaredVerdict(
    effect: DeclaredCallbackEffect.InPlace
): DeclaredCallbackEffectVerdict =
    when (val binding = binding) {
        is CallbackBindingEvidence.DependencyContract -> binding.binding.contractVerdict(effect)
        is CallbackBindingEvidence.Bound,
        is CallbackBindingEvidence.Default,
        is CallbackBindingEvidence.Direct,
        is CallbackBindingEvidence.DeferredDependency,
        is CallbackBindingEvidence.DeclaredInvoker,
        is CallbackBindingEvidence.Unavailable -> scanVerdict(effect)
    }

/** A binary contract that agrees with the rule proves the answer; one that disagrees refutes the rule. */
private fun CallbackDependencyContract.contractVerdict(
    effect: DeclaredCallbackEffect.InPlace
): DeclaredCallbackEffectVerdict =
    when (authority) {
        is CallbackDependencyContractAuthority.Binary ->
            if (invocationKind == effect.invocation) DeclaredCallbackEffectVerdict.CompilerProven
            else DeclaredCallbackEffectVerdict.Contradicted(setOf(CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED))
        is CallbackDependencyContractAuthority.DeclaredByPack -> DeclaredCallbackEffectVerdict.StillFailing
    }

private fun CallbackInvocationFlow.scanVerdict(effect: DeclaredCallbackEffect.InPlace): DeclaredCallbackEffectVerdict =
    when {
        obligations.isNotEmpty() -> obligations.declaredVerdict()
        invocations.isNotEmpty() -> DeclaredCallbackEffectVerdict.CompilerProven
        scan != CallbackInvocationScan.EXHAUSTIVE -> DeclaredCallbackEffectVerdict.StillFailing
        effect.invocation.requiresInvocation() ->
            DeclaredCallbackEffectVerdict.Contradicted(setOf(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN))
        else -> DeclaredCallbackEffectVerdict.CompilerProven
    }

private fun CallbackDependencyInvocationKind.requiresInvocation(): Boolean =
    when (this) {
        CallbackDependencyInvocationKind.EXACTLY_ONCE,
        CallbackDependencyInvocationKind.AT_LEAST_ONCE -> true
        CallbackDependencyInvocationKind.AT_MOST_ONCE,
        CallbackDependencyInvocationKind.UNKNOWN,
        CallbackDependencyInvocationKind.ZERO_OR_MORE -> false
    }

/** Refuting causes win over closable ones; any cause a rule may not close keeps the original failure. */
private fun Set<CallbackInvocationFlowCause>.declaredVerdict(): DeclaredCallbackEffectVerdict =
    declaredVerdict(CallbackInvocationFlowCause::declaredClass)

internal fun Set<CallbackInvocationFlowCause>.declaredVerdict(
    classify: (CallbackInvocationFlowCause) -> DeclaredCauseClass
): DeclaredCallbackEffectVerdict {
    val classes = associateWith(classify)
    val refuting = classes.filterValues { it == DeclaredCauseClass.REFUTES }.keys
    return when {
        refuting.isNotEmpty() -> DeclaredCallbackEffectVerdict.Contradicted(refuting)
        classes.values.any { it == DeclaredCauseClass.FAILS } -> DeclaredCallbackEffectVerdict.StillFailing
        classes.values.any { it == DeclaredCauseClass.CLOSABLE } -> DeclaredCallbackEffectVerdict.Closable
        else -> DeclaredCallbackEffectVerdict.StillFailing
    }
}

internal enum class DeclaredCauseClass {
    /** Missing proof that the declared effect supplies. */
    CLOSABLE,
    /** Stronger evidence that the callable does not run the parameter in place. */
    REFUTES,
    /** Re-derived when the contract is applied, so it neither closes nor refutes. */
    NEUTRAL,
    /** Identity, staleness, or resource failures that no declaration can discharge. */
    FAILS,
}

private fun CallbackInvocationFlowCause.declaredClass(): DeclaredCauseClass =
    when (this) {
        CallbackInvocationFlowCause.EXTERNAL_CALLABLE,
        CallbackInvocationFlowCause.OUTSIDE_DOMAIN,
        CallbackInvocationFlowCause.NO_INVOCATION_PROVEN,
        CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN -> DeclaredCauseClass.CLOSABLE
        CallbackInvocationFlowCause.STORED_CALLBACK,
        CallbackInvocationFlowCause.RETURNED_CALLBACK,
        CallbackInvocationFlowCause.PARAMETER_ESCAPES,
        CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED -> DeclaredCauseClass.REFUTES
        CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION -> DeclaredCauseClass.NEUTRAL
        CallbackInvocationFlowCause.FINALLY_UNSUPPORTED,
        CallbackInvocationFlowCause.ABRUPT_COMPLETION,
        CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY,
        CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE,
        CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING,
        CallbackInvocationFlowCause.SUPPLIER_TARGET_MISMATCH,
        CallbackInvocationFlowCause.SUPPLIER_INVOCATION_UNAVAILABLE,
        CallbackInvocationFlowCause.SUPPLIER_INVOCATION_MISMATCH,
        CallbackInvocationFlowCause.SUPPLIER_BINDING_REJECTED,
        CallbackInvocationFlowCause.SUPPLIER_ARGUMENT_UNAVAILABLE,
        CallbackInvocationFlowCause.UNRESOLVED_PARAMETER_REFERENCE,
        CallbackInvocationFlowCause.DEPENDENCY_DEFERRED_MODEL_UNPROVEN,
        CallbackInvocationFlowCause.DEPENDENCY_BINARY_UNAVAILABLE,
        CallbackInvocationFlowCause.DEPENDENCY_BINARY_CHANGED,
        CallbackInvocationFlowCause.DEPENDENCY_TARGET_UNAVAILABLE,
        CallbackInvocationFlowCause.CALLBACK_CYCLE,
        CallbackInvocationFlowCause.WORK_LIMIT_REACHED,
        CallbackInvocationFlowCause.TIME_LIMIT_REACHED,
        CallbackInvocationFlowCause.RESULT_LIMIT_REACHED,
        CallbackInvocationFlowCause.BYTE_LIMIT_REACHED -> DeclaredCauseClass.FAILS
    }
