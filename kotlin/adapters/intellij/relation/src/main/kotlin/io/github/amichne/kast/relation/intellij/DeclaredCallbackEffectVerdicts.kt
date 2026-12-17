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
 * The compiler-only evidence a rule verdict reads. A query takes it from its callback flow; `kast declared-effects
 * check` takes it from one read of the rule's formal parameter. Both apply the same verdict, so the check reports what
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
internal fun CallbackInvocationFlowRead.declaredVerdict(
    effect: DeclaredCallbackEffect.InPlace
): DeclaredCallbackEffectVerdict = declaredEvidence().inPlaceVerdict(effect)

/**
 * Classifies the compiler-only read against an invoked-by rule. The rule claims the parameter leaves the callable and
 * only the member runs it, so escape is what it may close. An invocation the compiler proved inside the callable, a
 * binary in-place contract, or an exhaustive scan that shows the parameter never leaves, refutes it.
 */
internal fun CallbackInvocationFlowRead.invokedByVerdict(): DeclaredCallbackEffectVerdict =
    declaredEvidence().invokedByVerdict()

/** A binary contract that agrees with the rule proves the answer; one that disagrees refutes the rule. */
internal fun DeclaredCallbackEffectEvidence.inPlaceVerdict(
    effect: DeclaredCallbackEffect.InPlace
): DeclaredCallbackEffectVerdict =
    when (this) {
        is DeclaredCallbackEffectEvidence.BinaryContract ->
            if (invocation == effect.invocation) DeclaredCallbackEffectVerdict.CompilerProven
            else
                DeclaredCallbackEffectVerdict.Contradicted(
                    setOf(CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED)
                )
        DeclaredCallbackEffectEvidence.DeclaredEffectContract,
        DeclaredCallbackEffectEvidence.Failed -> DeclaredCallbackEffectVerdict.StillFailing
        is DeclaredCallbackEffectEvidence.Unavailable -> setOf(cause).declaredVerdict()
        is DeclaredCallbackEffectEvidence.Scanned ->
            when {
                obligations.isNotEmpty() -> obligations.declaredVerdict()
                invoked -> DeclaredCallbackEffectVerdict.CompilerProven
                scan != CallbackInvocationScan.EXHAUSTIVE -> DeclaredCallbackEffectVerdict.StillFailing
                effect.invocation.requiresInvocation() ->
                    DeclaredCallbackEffectVerdict.Contradicted(setOf(CallbackInvocationFlowCause.NO_INVOCATION_PROVEN))
                else -> DeclaredCallbackEffectVerdict.CompilerProven
            }
    }

/** A binary in-place contract refutes an invoked-by rule, and so does a proven or provably absent escape. */
internal fun DeclaredCallbackEffectEvidence.invokedByVerdict(): DeclaredCallbackEffectVerdict =
    when (this) {
        is DeclaredCallbackEffectEvidence.BinaryContract ->
            DeclaredCallbackEffectVerdict.Contradicted(setOf(CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED))
        DeclaredCallbackEffectEvidence.DeclaredEffectContract,
        DeclaredCallbackEffectEvidence.Failed -> DeclaredCallbackEffectVerdict.StillFailing
        is DeclaredCallbackEffectEvidence.Unavailable -> setOf(cause).declaredVerdict(::invokedByClass)
        is DeclaredCallbackEffectEvidence.Scanned ->
            when {
                // A closed answer would drop this compiler-proven call, so it refutes the rule rather than being
                // erased.
                invoked ->
                    DeclaredCallbackEffectVerdict.Contradicted(
                        setOf(CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED)
                    )
                obligations.isNotEmpty() -> obligations.declaredVerdict(::invokedByClass)
                scan == CallbackInvocationScan.EXHAUSTIVE ->
                    DeclaredCallbackEffectVerdict.Contradicted(
                        setOf(CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED)
                    )
                else -> DeclaredCallbackEffectVerdict.StillFailing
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
