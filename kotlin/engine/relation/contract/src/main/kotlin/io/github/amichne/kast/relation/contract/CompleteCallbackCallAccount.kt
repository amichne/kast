package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement

/**
 * A complete static callback graph whose body call a caller list or a callee list accounts for. Such a list may
 * conclude that a call is absent only when each call it leaves out has an account: a row names the declaration that
 * runs the call, or the proof shows that no declaration the list could name runs it. An immutable value that runs, a
 * `lazy` value outside a property delegate and a callee list of a lambda that runs have neither.
 */
class CompleteCallbackCallAccount
private constructor(val graph: CompleteStaticCallbackGraph, val row: CallbackCallerRow) {
    companion object {
        fun admit(
            observation: RelationCallbackObservation
        ): Refinement<CompleteCallbackCallAccount, StaticCallbackGraphFailure> =
            when (val graph = CompleteStaticCallbackGraph.admit(observation)) {
                is Refinement.Rejected -> graph
                is Refinement.Refined -> account(graph.value)
            }

        private fun account(
            graph: CompleteStaticCallbackGraph
        ): Refinement<CompleteCallbackCallAccount, StaticCallbackGraphFailure> =
            when (val row = graph.observation.callerRow()) {
                is CallbackCallerRow.Named,
                CallbackCallerRow.AlreadyNamed -> Refinement.Refined(CompleteCallbackCallAccount(graph, row))
                is CallbackCallerRow.None ->
                    when (val gap = graph.unaccounted(row.reason)) {
                        null -> Refinement.Refined(CompleteCallbackCallAccount(graph, row))
                        else -> Refinement.Rejected(gap)
                    }
            }
    }
}

/**
 * The failure of a graph whose body call has no row for [absence], or null when the absence leaves no declaration that
 * a list could name. A reason that the graph admission already rejects stays a rejection here: it never becomes an
 * account.
 */
private fun CompleteStaticCallbackGraph.unaccounted(absence: CallbackCallerRowAbsence): StaticCallbackGraphFailure? =
    when (absence) {
        // A CALLEES read has no caller row. Its account rests on the named policy and on the flow.
        CallbackCallerRowAbsence.NotCallers -> unaccountedCallee()
        CallbackCallerRowAbsence.ImmutableValue -> unnamedRun()
        // Each read of the `Lazy` value can run the body, and no row names a reader.
        CallbackCallerRowAbsence.DeferredOutsideDelegate -> unnamedSupply
        // The graph holds the evidence of each runner: a declaration outside the workspace or outside the destination,
        // or an exhaustive scan that found no invocation.
        CallbackCallerRowAbsence.InvokerOutsideWorkspace,
        CallbackCallerRowAbsence.DestinationUnproven,
        CallbackCallerRowAbsence.ScanUnproven -> null
        is CallbackCallerRowAbsence.PolicyUnavailable -> StaticCallbackGraphFailure.UnprovenPolicy(observation.policy)
        CallbackCallerRowAbsence.DefaultParameter -> StaticCallbackGraphFailure.UnsupportedDefaultSupply
        is CallbackCallerRowAbsence.Flow -> StaticCallbackGraphFailure.Unavailable(absence.cause)
        is CallbackCallerRowAbsence.ContractRejected -> StaticCallbackGraphFailure.InvalidFlow(absence.failure)
    }

/**
 * A callee list leaves out the call in a callback that the named policy excludes. When the callback can run, no row of
 * the subject says so: the function that passes a lambda causes the call, and its rows name only the receiver.
 */
private fun CompleteStaticCallbackGraph.unaccountedCallee(): StaticCallbackGraphFailure? =
    when (val policy = observation.policy) {
        CallbackNamedCallPolicy.AdmittedDirect,
        CallbackNamedCallPolicy.AdmittedInline -> null
        is CallbackNamedCallPolicy.Unavailable -> StaticCallbackGraphFailure.UnprovenPolicy(policy)
        is CallbackNamedCallPolicy.Excluded ->
            when (val flow = observation.flow) {
                is CallbackInvocationFlowRead.Immutable -> unnamedRun()
                is CallbackInvocationFlowRead.Observed -> if (flow.flow.canInvoke()) unnamedSupply else null
                is CallbackInvocationFlowRead.Unavailable -> StaticCallbackGraphFailure.Unavailable(flow.cause)
                is CallbackInvocationFlowRead.ContractRejected -> StaticCallbackGraphFailure.InvalidFlow(flow.cause)
            }
    }

/** An immutable value runs when one of its uses can invoke it. With no such use, nothing runs the call. */
private fun CompleteStaticCallbackGraph.unnamedRun(): StaticCallbackGraphFailure? =
    if (edges.filterIsInstance<StaticCallbackEdge.ImmutableUses>().none { it.use.canInvoke() }) null else unnamedSupply

/** The callback runs, and no row that the list can hold names the declaration that supplies the run. */
private val unnamedSupply =
    StaticCallbackGraphFailure.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)

private fun ImmutableCallbackInvocationUse.canInvoke(): Boolean =
    when (this) {
        is ImmutableCallbackInvocationUse.Direct -> true
        is ImmutableCallbackInvocationUse.Unused -> false
        is ImmutableCallbackInvocationUse.Supplied ->
            canInvokeFormal(summary.scan, summary.invocations, summary.obligations, summary.forwarding)
    }

/** Only the scan of a formal parameter can show that nothing runs the lambda. Each other binding states a runner. */
private fun CallbackInvocationFlow.canInvoke(): Boolean =
    when (binding) {
        is CallbackBindingEvidence.Bound,
        is CallbackBindingEvidence.Default -> canInvokeFormal(scan, invocations, obligations, forwarding)
        is CallbackBindingEvidence.Direct,
        is CallbackBindingEvidence.DependencyContract,
        is CallbackBindingEvidence.DeferredDependency,
        is CallbackBindingEvidence.DeclaredInvoker,
        is CallbackBindingEvidence.Unavailable -> true
    }

/**
 * A value that a formal parameter receives does not run only when an exhaustive scan of the formal body finds no
 * invocation, no obligation and no forwarding of the parameter. Each weaker fact keeps the conservative answer.
 */
private fun canInvokeFormal(
    scan: CallbackInvocationScan,
    invocations: List<CallbackParameterInvocation>,
    obligations: Set<CallbackInvocationFlowCause>,
    forwarding: CallbackForwardingEvidence,
): Boolean =
    when (scan) {
        CallbackInvocationScan.INCOMPLETE,
        CallbackInvocationScan.NOT_APPLICABLE -> true
        CallbackInvocationScan.EXHAUSTIVE ->
            invocations.isNotEmpty() || obligations.isNotEmpty() || forwarding.forwards()
    }

private fun CallbackForwardingEvidence.forwards(): Boolean =
    when (this) {
        CallbackForwardingEvidence.InvocationRoutes -> false
        is CallbackForwardingEvidence.ExhaustedGraph -> graph.forwardings.isNotEmpty()
    }
