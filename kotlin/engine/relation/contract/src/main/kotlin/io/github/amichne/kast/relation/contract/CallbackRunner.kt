package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence

/**
 * Who runs one callback body, with each enclosing lambda taken into account. The CALLERS row and the CALLEES row of a
 * callback both read this proof, so the two answers cannot name different runs.
 */
internal sealed interface CallbackRunner {
    /** The lexical owner invokes the body itself, with no function between them. */
    data object Direct : CallbackRunner

    /** A function that the lexical owner calls runs the body before it returns, as [proof] shows. */
    data class InPlace(val proof: CallbackInPlaceProof) : CallbackRunner

    /** A set rule names the member that later runs the body. */
    data class Invoker(val binding: CallbackDeclaredInvoker) : CallbackRunner

    /** The first read of [property] runs the body through its `lazy` delegate. */
    data class Delegate(val property: CompilerGroundedSymbolEvidence) : CallbackRunner

    /** An exhaustive scan shows that nothing runs the body. */
    data object Nobody : CallbackRunner

    /** No proof names one declaration that runs the body. */
    data class Unproven(val reason: CallbackRowAbsence) : CallbackRunner
}

internal fun CallbackInvocationFlowRead.runner(): CallbackRunner =
    when (this) {
        is CallbackInvocationFlowRead.Observed -> flow.runner
        is CallbackInvocationFlowRead.Immutable -> flow.runner
        is CallbackInvocationFlowRead.Unavailable -> CallbackRunner.Unproven(CallbackRowAbsence.Flow(cause))
        is CallbackInvocationFlowRead.ContractRejected ->
            CallbackRunner.Unproven(CallbackRowAbsence.ContractRejected(cause))
    }

/** The runner of an argument body: its own binding first, then the body that supplies it. */
internal fun CallbackInvocationFlow.provenRunner(): CallbackRunner =
    unprovenObligation(obligations)
        ?: when (val evidence = binding) {
            is CallbackBindingEvidence.Bound ->
                formalRunner(scan, invocations, ownerBindings).within(evidence.binding.invocationOwner, ownerBindings)
            is CallbackBindingEvidence.DependencyContract ->
                CallbackRunner.InPlace(evidence.binding.authority.inPlaceProof())
                    .within(evidence.binding.owner, ownerBindings)
            is CallbackBindingEvidence.Direct -> CallbackRunner.Direct.within(evidence.binding.owner, ownerBindings)
            is CallbackBindingEvidence.DeclaredInvoker -> CallbackRunner.Invoker(evidence.binding)
            is CallbackBindingEvidence.DeferredDependency -> evidence.binding.owner.runner()
            is CallbackBindingEvidence.Default -> CallbackRunner.Unproven(CallbackRowAbsence.DefaultParameter)
            is CallbackBindingEvidence.Unavailable -> CallbackRunner.Unproven(CallbackRowAbsence.Flow(evidence.cause))
        }

/**
 * The runner of a body that an immutable value holds. Only a use in the declaration that holds the value is a run by
 * that declaration; a use elsewhere names no single runner.
 */
internal fun ImmutableCallbackInvocationFlow.provenRunner(): CallbackRunner =
    unprovenObligation(obligations)
        ?: when (scan) {
            CallbackInvocationScan.INCOMPLETE,
            CallbackInvocationScan.NOT_APPLICABLE -> CallbackRunner.Unproven(CallbackRowAbsence.ScanUnproven)
            CallbackInvocationScan.EXHAUSTIVE ->
                uses
                    .map { use -> use.run(source.enclosing, ownerBindings) }
                    .runner(CallbackRunner.Direct, CallbackRowAbsence.ImmutableValue)
        }

/** Obligations reject the edge: the flow keeps each one. */
private fun unprovenObligation(obligations: Set<CallbackInvocationFlowCause>): CallbackRunner.Unproven? =
    obligations.minByOrNull { it.ordinal }?.let { CallbackRunner.Unproven(CallbackRowAbsence.Flow(it)) }

private fun CallbackDependencyContractAuthority.inPlaceProof(): CallbackInPlaceProof =
    when (this) {
        is CallbackDependencyContractAuthority.Binary -> CallbackInPlaceProof.BinaryContract
        is CallbackDependencyContractAuthority.DeclaredByEffectSet -> CallbackInPlaceProof.DeclaredEffect(rule)
    }

/** What one route to an invocation does while the call that supplies the body is active. */
private enum class CallbackRouteRun {
    IN_PLACE,
    ELSEWHERE,
    NEVER,
}

private fun CallbackRunner.routeRun(): CallbackRouteRun =
    when (this) {
        CallbackRunner.Direct,
        is CallbackRunner.InPlace -> CallbackRouteRun.IN_PLACE
        CallbackRunner.Nobody -> CallbackRouteRun.NEVER
        is CallbackRunner.Invoker,
        is CallbackRunner.Delegate,
        is CallbackRunner.Unproven -> CallbackRouteRun.ELSEWHERE
    }

/** One route in place is a run; no route, or only routes that never run, is no run. */
private fun List<CallbackRouteRun>.runner(inPlace: CallbackRunner, elsewhere: CallbackRowAbsence): CallbackRunner =
    when {
        CallbackRouteRun.IN_PLACE in this -> inPlace
        CallbackRouteRun.ELSEWHERE in this -> CallbackRunner.Unproven(elsewhere)
        else -> CallbackRunner.Nobody
    }

/** The body that a formal parameter receives runs in place when one route in the scanned callee does. */
private fun formalRunner(
    scan: CallbackInvocationScan,
    invocations: List<CallbackParameterInvocation>,
    bindings: List<CallbackBodyBinding>,
): CallbackRunner =
    when (scan) {
        CallbackInvocationScan.INCOMPLETE,
        CallbackInvocationScan.NOT_APPLICABLE -> CallbackRunner.Unproven(CallbackRowAbsence.ScanUnproven)
        CallbackInvocationScan.EXHAUSTIVE ->
            invocations
                .map { it.run(bindings) }
                .runner(
                    CallbackRunner.InPlace(CallbackInPlaceProof.CompilerScan),
                    CallbackRowAbsence.DeferredByReceiver,
                )
    }

/** Each function that forwards the parameter, and then the invocation, can sit inside a lambda of its own. */
private fun CallbackParameterInvocation.run(bindings: List<CallbackBodyBinding>): CallbackRouteRun =
    (forwardings.map { it.target.invocationOwner } + owner)
        .fold(CallbackRunner.Direct as CallbackRunner) { runner, body -> runner.within(body, bindings) }
        .routeRun()

private fun ImmutableCallbackInvocationUse.run(
    holder: RelationEndpoint,
    bindings: List<CallbackBodyBinding>,
): CallbackRouteRun =
    when (this) {
        is ImmutableCallbackInvocationUse.Unused -> CallbackRouteRun.NEVER
        is ImmutableCallbackInvocationUse.Direct ->
            CallbackRunner.Direct.within(binding.owner, bindings)
                .routeRun()
                .inHolder(value.destination.enclosing, holder)
        is ImmutableCallbackInvocationUse.Supplied ->
            formalRunner(summary.scan, summary.invocations, summary.ownerBindings)
                .within(supplier.binding.invocationOwner, bindings)
                .routeRun()
                .inHolder(supplier.binding.invocation.enclosing, holder)
    }

private fun CallbackRouteRun.inHolder(user: RelationEndpoint, holder: RelationEndpoint): CallbackRouteRun =
    when (this) {
        CallbackRouteRun.IN_PLACE ->
            if (user.valueIdentity == holder.valueIdentity) CallbackRouteRun.IN_PLACE else CallbackRouteRun.ELSEWHERE
        CallbackRouteRun.ELSEWHERE,
        CallbackRouteRun.NEVER -> this
    }

/**
 * A body that [owner] supplies or invokes runs only when [owner] runs. A named owner is the end of the route. A runner
 * that does not depend on the owner's own activation keeps its answer.
 */
private fun CallbackRunner.within(owner: RelationCallableBody, bindings: List<CallbackBodyBinding>): CallbackRunner =
    when (this) {
        CallbackRunner.Direct -> owner.runner(bindings)
        is CallbackRunner.InPlace ->
            when (val enclosing = owner.runner(bindings)) {
                CallbackRunner.Direct,
                is CallbackRunner.InPlace -> this
                is CallbackRunner.Invoker,
                is CallbackRunner.Delegate,
                CallbackRunner.Nobody,
                is CallbackRunner.Unproven -> enclosing
            }
        is CallbackRunner.Invoker,
        is CallbackRunner.Delegate,
        CallbackRunner.Nobody,
        is CallbackRunner.Unproven -> this
    }

private fun RelationCallableBody.runner(bindings: List<CallbackBodyBinding>): CallbackRunner =
    when (this) {
        is RelationCallableBody.Named -> CallbackRunner.Direct
        is RelationCallableBody.Anonymous ->
            when (val execution = bindings.singleOrNull { it.body == this }?.execution) {
                null,
                CallbackOwnerExecution.Unproven ->
                    CallbackRunner.Unproven(
                        CallbackRowAbsence.Flow(CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION)
                    )
                is CallbackOwnerExecution.Observed -> execution.flow.runner
                is CallbackOwnerExecution.Immutable -> execution.flow.runner
            }
    }

/** Only a property delegate names one declaration that runs `lazy`; any other supplier has no row. */
private fun CallbackDeferredSupplier.runner(): CallbackRunner =
    when (execution) {
        CallbackDeferredExecution.Delegate ->
            when (evidence.signature) {
                is CanonicalCompilerSignature.Property -> CallbackRunner.Delegate(evidence)
                is CanonicalCompilerSignature.Function,
                is CanonicalCompilerSignature.TypeAlias,
                is CanonicalCompilerSignature.ClassLike,
                is CanonicalCompilerSignature.EnumEntry,
                is CanonicalCompilerSignature.LocalFunction,
                is CanonicalCompilerSignature.LocalProperty,
                is CanonicalCompilerSignature.AnonymousObject ->
                    CallbackRunner.Unproven(CallbackRowAbsence.DeferredOutsideDelegate)
            }
        CallbackDeferredExecution.Declaration,
        is CallbackDeferredExecution.Accessor,
        is CallbackDeferredExecution.Initializer,
        is CallbackDeferredExecution.Invoked -> CallbackRunner.Unproven(CallbackRowAbsence.DeferredOutsideDelegate)
    }
