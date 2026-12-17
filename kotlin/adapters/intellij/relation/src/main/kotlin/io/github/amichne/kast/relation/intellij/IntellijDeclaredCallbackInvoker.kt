package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackDeclaredInvoker
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.symbol.contract.CanonicalCompilerReceiver
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * Builds the invoker binding for [supply]. The supplying call must sit directly in a named function, and the member the
 * rule names must resolve to one workspace declaration on this read. Any gap leaves the compiler-only answer.
 */
internal fun IntellijCallbackFlowContext.declaredInvoker(
    supply: DeclaredCallbackSupply,
    effect: DeclaredCallbackEffect.InvokedBy,
): Refinement<CallbackDeclaredInvoker, CallbackInvocationFlowCause> {
    val occurrence =
        occurrence(supply.call.valueInvocationExpression())
            ?: return Refinement.Rejected(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
    val owner =
        when (val body = owner(supply.call)) {
            is RelationCallableBody.Named -> body
            is RelationCallableBody.Anonymous,
            null -> return Refinement.Rejected(CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE)
        }
    val function =
        supply.declaration as? KtNamedFunction
            ?: return Refinement.Rejected(CallbackInvocationFlowCause.DEPENDENCY_TARGET_UNAVAILABLE)
    val invoker =
        when (val grounded = groundedInvoker(function, effect, targetRead)) {
            is Refinement.Refined -> grounded.value
            is Refinement.Rejected -> return grounded
        }
    // A library invoker is no workspace caller, so the rule cannot close the answer; the compiler's cause stays.
    if (!invoker.inWorkspace()) return Refinement.Rejected(CallbackInvocationFlowCause.EXTERNAL_CALLABLE)
    return when (
        val binding =
            CallbackDeclaredInvoker.fromDeclaredEffect(
                basis = scope.request.subject.lease.identity,
                occurrence = occurrence,
                owner = owner,
                target = supply.target,
                invoker = invoker,
                rule = supply.rule,
            )
    ) {
        is Refinement.Refined -> binding
        is Refinement.Rejected -> Refinement.Rejected(CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING)
    }
}

/**
 * The one same-owner function with the rule's name whose compiler identity is the rule's member. It reads only the
 * rule's callable, so `kast declared-effects check` grounds the member exactly as a query does.
 */
internal fun groundedInvoker(
    function: KtNamedFunction,
    effect: DeclaredCallbackEffect.InvokedBy,
    read: CallbackTargetRead,
): Refinement<CompilerGroundedSymbolEvidence, CallbackInvocationFlowCause> {
    val name = effect.name.value
    val shape =
        RuleCandidateShape(
            effect.signature.valueParameters.size,
            extension = effect.signature.receiver is CanonicalCompilerReceiver.Present,
        )
    val owner = function.containingClassOrObject
    val candidates =
        if (owner != null) RuleFunctionCandidates.members(owner, name, shape)
        else {
            val fqName = function.containingKtFile.packageFqName.child(org.jetbrains.kotlin.name.Name.identifier(name))
            RuleFunctionCandidates.topLevel(function.project, fqName.asString(), shape)
        }
    if (candidates.termination == ProviderTermination.HALTED)
        return Refinement.Rejected(CallbackInvocationFlowCause.WORK_LIMIT_REACHED)
    val invoker =
        candidates.declarations
            .asSequence()
            .mapNotNull { candidate ->
                read.observation.observedAnalyze(candidate) {
                    val symbol = candidate.symbol as? KaNamedFunctionSymbol ?: return@observedAnalyze null
                    supplyTarget(read, symbol, candidate)
                }
            }
            .filter { it.compilerIdentity == effect.member }
            .distinctBy { it.ruleDeclarationKey() }
            .singleOrNull() ?: return Refinement.Rejected(CallbackInvocationFlowCause.DEPENDENCY_TARGET_UNAVAILABLE)
    return Refinement.Refined(invoker)
}

/** Only a workspace member can be the CALLERS row an `INVOKED_BY` rule names. */
internal fun CompilerGroundedSymbolEvidence.inWorkspace(): Boolean =
    when (file) {
        is SymbolDiscoveryFileIdentity.Workspace -> true
        is SymbolDiscoveryFileIdentity.External -> false
    }
