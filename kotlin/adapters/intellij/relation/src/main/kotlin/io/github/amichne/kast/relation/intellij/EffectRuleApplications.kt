package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackDependencyContractAuthority
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackInvocationFlow
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect

/**
 * The compiler-only evidence that a rule check reads. A query takes it from its callback flow; `kast declared-effects
 * check` takes it from one read of the rule's formal parameter. Both apply the same outcome, so the check reports what
 * a query does.
 */
internal sealed interface DeclaredCallbackEffectEvidence {
    /** A compiled `callsInPlace` contract of the callable, with its invocation kind. */
    data class BinaryContract(val invocation: CallbackDependencyInvocationKind) : DeclaredCallbackEffectEvidence

    /** A contract that a set rule built; it is no compiler proof. */
    data object DeclaredEffectContract : DeclaredCallbackEffectEvidence

    /** A scan of the callable's body: whether it proved an invocation, the causes it left, and its coverage. */
    data class Scanned(
        val invoked: Boolean,
        val obligations: Set<CallbackInvocationFlowCause>,
        val scan: CallbackInvocationScan,
    ) : DeclaredCallbackEffectEvidence

    /** The read stopped with one cause. */
    data class Unavailable(val cause: CallbackInvocationFlowCause) : DeclaredCallbackEffectEvidence

    /** The read failed in a way that no rule may close. */
    data object Failed : DeclaredCallbackEffectEvidence
}

/** The evidence of a query's compiler-only callback read. */
internal fun CallbackInvocationFlowRead.declaredEvidence(): DeclaredCallbackEffectEvidence =
    when (this) {
        is CallbackInvocationFlowRead.Immutable,
        is CallbackInvocationFlowRead.ContractRejected -> DeclaredCallbackEffectEvidence.Failed
        is CallbackInvocationFlowRead.Unavailable -> DeclaredCallbackEffectEvidence.Unavailable(cause)
        is CallbackInvocationFlowRead.Observed -> flow.declaredEvidence()
    }

private fun CallbackInvocationFlow.declaredEvidence(): DeclaredCallbackEffectEvidence =
    when (val binding = binding) {
        is CallbackBindingEvidence.DependencyContract ->
            when (binding.binding.authority) {
                is CallbackDependencyContractAuthority.Binary ->
                    DeclaredCallbackEffectEvidence.BinaryContract(binding.binding.invocationKind)
                is CallbackDependencyContractAuthority.DeclaredByEffectSet ->
                    DeclaredCallbackEffectEvidence.DeclaredEffectContract
            }
        is CallbackBindingEvidence.Bound,
        is CallbackBindingEvidence.Default,
        is CallbackBindingEvidence.Direct,
        is CallbackBindingEvidence.DeferredDependency,
        is CallbackBindingEvidence.DeclaredInvoker,
        is CallbackBindingEvidence.Unavailable ->
            DeclaredCallbackEffectEvidence.Scanned(invocations.isNotEmpty(), obligations, scan)
    }

/**
 * Classifies the compiler-only read against an in-place rule. A rule never overrides stronger evidence: a stored,
 * returned, or escaping parameter, a different binary contract, or an exhaustive scan that finds no invocation of a
 * rule that requires one, refutes it.
 */
internal fun CallbackInvocationFlowRead.declaredApplication(
    effect: DeclaredCallbackEffect.InPlace
): EffectRuleApplication = declaredEvidence().inPlaceApplication(effect)

/**
 * Classifies the compiler-only read against an invoked-by rule. The rule claims the parameter leaves the callable and
 * only the member runs it, so escape is what it may close. An invocation the compiler proved inside the callable, a
 * binary in-place contract, or an exhaustive scan that shows the parameter never leaves, refutes it.
 */
internal fun CallbackInvocationFlowRead.invokedByApplication(): EffectRuleApplication =
    declaredEvidence().invokedByApplication()

/** A binary contract that agrees with the rule proves the answer; one that disagrees refutes the rule. */
internal fun DeclaredCallbackEffectEvidence.inPlaceApplication(
    effect: DeclaredCallbackEffect.InPlace
): EffectRuleApplication =
    when (this) {
        is DeclaredCallbackEffectEvidence.BinaryContract ->
            if (invocation == effect.invocation) EffectRuleApplication.CompilerProven
            else EffectRuleApplication.Contradicted(setOf(CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED))
        DeclaredCallbackEffectEvidence.DeclaredEffectContract,
        DeclaredCallbackEffectEvidence.Failed -> EffectRuleApplication.StillFailing
        is DeclaredCallbackEffectEvidence.Unavailable -> setOf(cause).declaredApplication()
        is DeclaredCallbackEffectEvidence.Scanned ->
            when {
                obligations.isNotEmpty() -> obligations.declaredApplication()
                invoked -> EffectRuleApplication.CompilerProven
                scan != CallbackInvocationScan.EXHAUSTIVE -> EffectRuleApplication.StillFailing
                effect.invocation.requiresInvocation() ->
                    EffectRuleApplication.Contradicted(setOf(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN))
                else -> EffectRuleApplication.CompilerProven
            }
    }

/** A binary in-place contract refutes an invoked-by rule, and so does a proven or provably absent escape. */
internal fun DeclaredCallbackEffectEvidence.invokedByApplication(): EffectRuleApplication =
    when (this) {
        is DeclaredCallbackEffectEvidence.BinaryContract ->
            EffectRuleApplication.Contradicted(setOf(CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED))
        DeclaredCallbackEffectEvidence.DeclaredEffectContract,
        DeclaredCallbackEffectEvidence.Failed -> EffectRuleApplication.StillFailing
        is DeclaredCallbackEffectEvidence.Unavailable -> setOf(cause).declaredApplication(::invokedByClass)
        is DeclaredCallbackEffectEvidence.Scanned ->
            when {
                // A closed answer would drop this compiler-proven call, so it refutes the rule rather than being
                // erased.
                invoked ->
                    EffectRuleApplication.Contradicted(setOf(CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED))
                obligations.isNotEmpty() -> obligations.declaredApplication(::invokedByClass)
                scan == CallbackInvocationScan.EXHAUSTIVE ->
                    EffectRuleApplication.Contradicted(setOf(CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED))
                else -> EffectRuleApplication.StillFailing
            }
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
private fun Set<CallbackInvocationFlowCause>.declaredApplication(): EffectRuleApplication =
    declaredApplication(CallbackInvocationFlowCause::declaredClass)

internal fun Set<CallbackInvocationFlowCause>.declaredApplication(
    classify: (CallbackInvocationFlowCause) -> DeclaredCauseClass
): EffectRuleApplication {
    val classes = associateWith(classify)
    val refuting = classes.filterValues { it == DeclaredCauseClass.REFUTES }.keys
    return when {
        refuting.isNotEmpty() -> EffectRuleApplication.Contradicted(refuting)
        classes.values.any { it == DeclaredCauseClass.FAILS } -> EffectRuleApplication.StillFailing
        classes.values.any { it == DeclaredCauseClass.CLOSABLE } -> EffectRuleApplication.Closable
        else -> EffectRuleApplication.StillFailing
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
        CallbackInvocationFlowCause.UNIMPLEMENTED_CALLEE,
        CallbackInvocationFlowCause.OVERRIDABLE_CALLEE,
        CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN -> DeclaredCauseClass.CLOSABLE
        CallbackInvocationFlowCause.STORED_CALLBACK,
        CallbackInvocationFlowCause.RETURNED_CALLBACK,
        CallbackInvocationFlowCause.PARAMETER_ESCAPES,
        CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED -> DeclaredCauseClass.REFUTES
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

private fun invokedByClass(cause: CallbackInvocationFlowCause): DeclaredCauseClass =
    when (cause) {
        CallbackInvocationFlowCause.STORED_CALLBACK,
        CallbackInvocationFlowCause.RETURNED_CALLBACK,
        CallbackInvocationFlowCause.PARAMETER_ESCAPES,
        CallbackInvocationFlowCause.EXTERNAL_CALLABLE,
        CallbackInvocationFlowCause.OUTSIDE_DOMAIN,
        CallbackInvocationFlowCause.NO_INVOCATION_PROVEN,
        CallbackInvocationFlowCause.UNIMPLEMENTED_CALLEE,
        CallbackInvocationFlowCause.OVERRIDABLE_CALLEE,
        CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN -> DeclaredCauseClass.CLOSABLE
        CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED -> DeclaredCauseClass.REFUTES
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
