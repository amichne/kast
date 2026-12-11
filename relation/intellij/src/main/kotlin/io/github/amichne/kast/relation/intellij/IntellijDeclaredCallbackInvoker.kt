package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.search.ProjectScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackDeclaredInvoker
import io.github.amichne.kast.relation.contract.CallbackDependencyContractAuthority
import io.github.amichne.kast.relation.contract.CallbackInvocationFlow
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * Builds the invoker binding for [supply]. The supplying call must sit directly in a named function, and the member the
 * rule names must resolve to one declaration on this read. Either gap leaves the compiler-only answer.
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
    val invoker =
        groundedInvoker(supply, effect)
            ?: return Refinement.Rejected(CallbackInvocationFlowCause.DEPENDENCY_TARGET_UNAVAILABLE)
    return when (
        val binding =
            CallbackDeclaredInvoker.fromPack(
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

/** The one same-owner function with the rule's name whose compiler identity is the rule's member. */
private fun IntellijCallbackFlowContext.groundedInvoker(
    supply: DeclaredCallbackSupply,
    effect: DeclaredCallbackEffect.InvokedBy,
): CompilerGroundedSymbolEvidence? {
    val function = supply.declaration as? KtNamedFunction ?: return null
    val name = effect.name.value
    val candidates =
        function.containingClassOrObject?.let { owner ->
            owner.declarations.filterIsInstance<KtNamedFunction>().filter { it.name == name }
        } ?: topLevelFunctions(function, name)
    val context = this
    return candidates
        .mapNotNull { candidate ->
            context.observation.observedAnalyze(candidate) {
                val symbol = candidate.symbol as? KaNamedFunctionSymbol ?: return@observedAnalyze null
                supplyTarget(context, symbol, candidate)
            }
        }
        .filter { it.compilerIdentity == effect.member }
        // A compiled class and its attached source can both declare the member; they are one member.
        .distinctBy { it.compilerIdentity }
        .singleOrNull()
}

/** Top-level functions named [name] in [function]'s package, read from the index before any compiler session. */
private fun topLevelFunctions(function: KtNamedFunction, name: String): List<KtNamedFunction> {
    val functions = mutableListOf<KtNamedFunction>()
    val fqName = function.containingKtFile.packageFqName.child(org.jetbrains.kotlin.name.Name.identifier(name))
    KotlinTopLevelFunctionFqnNameIndex.processElements(
        fqName.asString(),
        function.project,
        ProjectScope.getAllScope(function.project),
    ) {
        ProgressManager.checkCanceled()
        functions += it
        functions.size <= MAX_INVOKER_CANDIDATES
    }
    return functions
}

/**
 * Classifies the compiler-only read against an invoked-by rule. The rule claims the parameter leaves the callable and
 * only the member runs it, so escape is what it may close. An invocation the compiler proved inside the callable, a
 * binary in-place contract, or an exhaustive scan that shows the parameter never leaves, refutes it.
 */
internal fun CallbackInvocationFlowRead.invokedByVerdict(): DeclaredCallbackEffectVerdict =
    when (this) {
        is CallbackInvocationFlowRead.Immutable,
        is CallbackInvocationFlowRead.ContractRejected -> DeclaredCallbackEffectVerdict.StillFailing
        is CallbackInvocationFlowRead.Unavailable -> setOf(cause).declaredVerdict(::invokedByClass)
        is CallbackInvocationFlowRead.Observed -> flow.invokedByVerdict()
    }

private fun CallbackInvocationFlow.invokedByVerdict(): DeclaredCallbackEffectVerdict =
    when (val binding = binding) {
        is CallbackBindingEvidence.DependencyContract ->
            when (binding.binding.authority) {
                is CallbackDependencyContractAuthority.Binary ->
                    DeclaredCallbackEffectVerdict.Contradicted(
                        setOf(CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED)
                    )
                is CallbackDependencyContractAuthority.DeclaredByPack -> DeclaredCallbackEffectVerdict.StillFailing
            }
        is CallbackBindingEvidence.Bound,
        is CallbackBindingEvidence.Default,
        is CallbackBindingEvidence.Direct,
        is CallbackBindingEvidence.DeferredDependency,
        is CallbackBindingEvidence.DeclaredInvoker,
        is CallbackBindingEvidence.Unavailable -> escapeVerdict()
    }

private fun CallbackInvocationFlow.escapeVerdict(): DeclaredCallbackEffectVerdict =
    when {
        // A closed answer would drop this compiler-proven call, so it refutes the rule rather than being erased.
        invocations.isNotEmpty() ->
            DeclaredCallbackEffectVerdict.Contradicted(setOf(CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED))
        obligations.isNotEmpty() -> obligations.declaredVerdict(::invokedByClass)
        scan == CallbackInvocationScan.EXHAUSTIVE ->
            DeclaredCallbackEffectVerdict.Contradicted(setOf(CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED))
        else -> DeclaredCallbackEffectVerdict.StillFailing
    }

private fun invokedByClass(cause: CallbackInvocationFlowCause): DeclaredCauseClass =
    when (cause) {
        CallbackInvocationFlowCause.STORED_CALLBACK,
        CallbackInvocationFlowCause.RETURNED_CALLBACK,
        CallbackInvocationFlowCause.PARAMETER_ESCAPES,
        CallbackInvocationFlowCause.EXTERNAL_CALLABLE,
        CallbackInvocationFlowCause.OUTSIDE_DOMAIN,
        CallbackInvocationFlowCause.NO_INVOCATION_PROVEN,
        CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN -> DeclaredCauseClass.CLOSABLE
        CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED -> DeclaredCauseClass.REFUTES
        // The invoker binding has no owner execution to re-derive, so a nested execution would be erased.
        CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION,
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

private const val MAX_INVOKER_CANDIDATES = 64
