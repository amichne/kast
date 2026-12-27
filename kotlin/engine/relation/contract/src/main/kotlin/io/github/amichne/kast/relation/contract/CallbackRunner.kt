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
    data class Unproven(val reason: UnprovenCallbackRun) : CallbackRunner
}

/** Whether [CallbackRuns.runner] accounts for each run of the body. */
internal enum class CallbackRunCoverage {
    EVERY_RUN,

    /** Another route keeps the body, and no proof names the declaration that runs it there. */
    SOME_RUNS,
}

/** The declaration that a row can name for one callback body, and whether another run stays without a name. */
internal data class CallbackRuns(
    val runner: CallbackRunner,
    val coverage: CallbackRunCoverage = CallbackRunCoverage.EVERY_RUN,
)

private val directRun = CallbackRuns(CallbackRunner.Direct)

private fun unproven(reason: UnprovenCallbackRun) = CallbackRuns(CallbackRunner.Unproven(reason))

internal fun CallbackInvocationFlowRead.runs(): CallbackRuns =
    when (this) {
        is CallbackInvocationFlowRead.Observed -> flow.runs
        is CallbackInvocationFlowRead.Immutable -> flow.runs
        is CallbackInvocationFlowRead.Unavailable -> unproven(CallbackRowAbsence.Flow(cause))
        is CallbackInvocationFlowRead.ContractRejected -> unproven(CallbackRowAbsence.ContractRejected(cause))
    }

/** The runs of an argument body: its own binding first, then the body that supplies it. */
internal fun CallbackInvocationFlow.provenRuns(): CallbackRuns =
    unprovenObligation(obligations)
        ?: when (val evidence = binding) {
            is CallbackBindingEvidence.Bound ->
                formalRuns(scan, invocations, ownerBindings).within(evidence.binding.invocationOwner, ownerBindings)
            is CallbackBindingEvidence.DependencyContract ->
                CallbackRuns(CallbackRunner.InPlace(evidence.binding.authority.inPlaceProof()))
                    .within(evidence.binding.owner, ownerBindings)
            is CallbackBindingEvidence.Direct -> directRun.within(evidence.binding.owner, ownerBindings)
            is CallbackBindingEvidence.DeclaredInvoker -> CallbackRuns(CallbackRunner.Invoker(evidence.binding))
            is CallbackBindingEvidence.DeferredDependency -> CallbackRuns(evidence.binding.owner.runner())
            is CallbackBindingEvidence.Default -> unproven(CallbackRowAbsence.DefaultParameter)
            is CallbackBindingEvidence.Unavailable -> unproven(CallbackRowAbsence.Flow(evidence.cause))
        }

/**
 * The runs of a body that an immutable value holds. Only a use in the declaration that holds the value is a run by that
 * declaration; a use elsewhere names no single runner.
 */
internal fun ImmutableCallbackInvocationFlow.provenRuns(): CallbackRuns =
    unprovenObligation(obligations)
        ?: when (scan) {
            CallbackInvocationScan.INCOMPLETE,
            CallbackInvocationScan.NOT_APPLICABLE -> unproven(CallbackRowAbsence.ScanUnproven)
            CallbackInvocationScan.EXHAUSTIVE ->
                uses
                    .flatMap { use -> use.routes(source.enclosing, ownerBindings) }
                    .runs(CallbackRunner.Direct, CallbackRowAbsence.ImmutableValue)
        }

/** Obligations reject the edge: the flow keeps each one. */
private fun unprovenObligation(obligations: Set<CallbackInvocationFlowCause>): CallbackRuns? =
    obligations.minByOrNull { it.ordinal }?.let { unproven(CallbackRowAbsence.Flow(it)) }

private fun CallbackDependencyContractAuthority.inPlaceProof(): CallbackInPlaceProof =
    when (this) {
        is CallbackDependencyContractAuthority.Binary -> CallbackInPlaceProof.BinaryContract
        is CallbackDependencyContractAuthority.DeclaredByEffectSet -> CallbackInPlaceProof.DeclaredEffect(rule)
    }

/** What one route to an invocation does while the call that supplies the body is active. */
private enum class CallbackRouteRun {
    IN_PLACE,
    ELSEWHERE,
}

/** A body that nothing runs has no route. A body with an unnamed run also has a route elsewhere. */
private fun CallbackRuns.routes(): List<CallbackRouteRun> =
    when (runner) {
        CallbackRunner.Direct,
        is CallbackRunner.InPlace ->
            when (coverage) {
                CallbackRunCoverage.EVERY_RUN -> listOf(CallbackRouteRun.IN_PLACE)
                CallbackRunCoverage.SOME_RUNS -> listOf(CallbackRouteRun.IN_PLACE, CallbackRouteRun.ELSEWHERE)
            }
        CallbackRunner.Nobody -> emptyList()
        is CallbackRunner.Invoker,
        is CallbackRunner.Delegate,
        is CallbackRunner.Unproven -> listOf(CallbackRouteRun.ELSEWHERE)
    }

/** One route in place names the runner. A route elsewhere leaves a run without a name. */
private fun List<CallbackRouteRun>.runs(inPlace: CallbackRunner, elsewhere: UnprovenCallbackRun): CallbackRuns =
    when {
        isEmpty() -> CallbackRuns(CallbackRunner.Nobody)
        CallbackRouteRun.IN_PLACE !in this -> unproven(elsewhere)
        CallbackRouteRun.ELSEWHERE in this -> CallbackRuns(inPlace, CallbackRunCoverage.SOME_RUNS)
        else -> CallbackRuns(inPlace)
    }

/** The body that a formal parameter receives runs in place when one route in the scanned callee does. */
private fun formalRuns(
    scan: CallbackInvocationScan,
    invocations: List<CallbackParameterInvocation>,
    bindings: List<CallbackBodyBinding>,
): CallbackRuns =
    when (scan) {
        CallbackInvocationScan.INCOMPLETE,
        CallbackInvocationScan.NOT_APPLICABLE -> unproven(CallbackRowAbsence.ScanUnproven)
        CallbackInvocationScan.EXHAUSTIVE ->
            invocations
                .flatMap { it.routes(bindings) }
                .runs(
                    CallbackRunner.InPlace(CallbackInPlaceProof.CompilerScan),
                    CallbackRowAbsence.DeferredByReceiver,
                )
    }

/** Each function that forwards the parameter, and then the invocation, can sit inside a lambda of its own. */
private fun CallbackParameterInvocation.routes(bindings: List<CallbackBodyBinding>): List<CallbackRouteRun> =
    (forwardings.map { it.target.invocationOwner } + owner)
        .fold(directRun) { runs, body -> runs.within(body, bindings) }
        .routes()

private fun ImmutableCallbackInvocationUse.routes(
    holder: RelationEndpoint,
    bindings: List<CallbackBodyBinding>,
): List<CallbackRouteRun> =
    when (this) {
        is ImmutableCallbackInvocationUse.Unused -> emptyList()
        is ImmutableCallbackInvocationUse.Direct ->
            directRun.within(binding.owner, bindings).routes().inHolder(value.destination.enclosing, holder)
        is ImmutableCallbackInvocationUse.Supplied ->
            formalRuns(summary.scan, summary.invocations, summary.ownerBindings)
                .within(supplier.binding.invocationOwner, bindings)
                .routes()
                .inHolder(supplier.binding.invocation.enclosing, holder)
    }

private fun List<CallbackRouteRun>.inHolder(user: RelationEndpoint, holder: RelationEndpoint): List<CallbackRouteRun> =
    if (user.valueIdentity == holder.valueIdentity) this else map { CallbackRouteRun.ELSEWHERE }

/**
 * A body that [owner] supplies or invokes runs only when [owner] runs. A named owner is the end of the route. A runner
 * that does not depend on the owner's own activation keeps its answer.
 */
private fun CallbackRuns.within(owner: RelationCallableBody, bindings: List<CallbackBodyBinding>): CallbackRuns =
    when (runner) {
        CallbackRunner.Direct -> owner.runs(bindings).alsoCovering(coverage)
        is CallbackRunner.InPlace -> {
            val enclosing = owner.runs(bindings)
            when (enclosing.runner) {
                CallbackRunner.Direct,
                is CallbackRunner.InPlace -> alsoCovering(enclosing.coverage)
                is CallbackRunner.Invoker,
                is CallbackRunner.Delegate,
                CallbackRunner.Nobody,
                is CallbackRunner.Unproven -> enclosing.alsoCovering(coverage)
            }
        }
        is CallbackRunner.Invoker,
        is CallbackRunner.Delegate,
        CallbackRunner.Nobody,
        is CallbackRunner.Unproven -> this
    }

private fun CallbackRuns.alsoCovering(other: CallbackRunCoverage): CallbackRuns =
    when (other) {
        CallbackRunCoverage.EVERY_RUN -> this
        CallbackRunCoverage.SOME_RUNS -> copy(coverage = CallbackRunCoverage.SOME_RUNS)
    }

private fun RelationCallableBody.runs(bindings: List<CallbackBodyBinding>): CallbackRuns =
    when (this) {
        is RelationCallableBody.Named -> directRun
        is RelationCallableBody.Anonymous ->
            when (val execution = bindings.singleOrNull { it.body == this }?.execution) {
                null,
                CallbackOwnerExecution.Unproven ->
                    unproven(CallbackRowAbsence.Flow(CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION))
                is CallbackOwnerExecution.Observed -> execution.flow.runs
                is CallbackOwnerExecution.Immutable -> execution.flow.runs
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
                is CanonicalCompilerSignature.LocalClass,
                is CanonicalCompilerSignature.AnonymousObject ->
                    CallbackRunner.Unproven(CallbackRowAbsence.DeferredOutsideDelegate)
            }
        CallbackDeferredExecution.Declaration,
        is CallbackDeferredExecution.Accessor,
        is CallbackDeferredExecution.Initializer,
        is CallbackDeferredExecution.Invoked -> CallbackRunner.Unproven(CallbackRowAbsence.DeferredOutsideDelegate)
    }
