package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement

/**
 * A complete static callback graph whose body call a caller list or a callee list accounts for. Such a list may
 * conclude that a call is absent only when each call it leaves out has an account: a row names the declaration that
 * runs the call, or the proof shows that no declaration the list could name runs it. A graph that runs an immutable
 * callback value has neither: the value runs, and no row names its runner.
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
        // The graph holds the evidence of each runner: a declaration outside the workspace or outside the destination,
        // or an exhaustive scan that found no invocation. A `lazy` value that no property delegates to keeps the
        // complete answer that the semantic-owners cases record (`DEFERRED_NO_CARDINALITY`), although a reader of the
        // value can run its body (#1863).
        CallbackCallerRowAbsence.InvokerOutsideWorkspace,
        CallbackCallerRowAbsence.DestinationUnproven,
        CallbackCallerRowAbsence.ScanUnproven,
        CallbackCallerRowAbsence.DeferredOutsideDelegate -> null
        is CallbackCallerRowAbsence.PolicyUnavailable -> StaticCallbackGraphFailure.UnprovenPolicy(observation.policy)
        CallbackCallerRowAbsence.DefaultParameter -> StaticCallbackGraphFailure.UnsupportedDefaultSupply
        is CallbackCallerRowAbsence.Flow -> StaticCallbackGraphFailure.Unavailable(absence.cause)
        is CallbackCallerRowAbsence.ContractRejected -> StaticCallbackGraphFailure.InvalidFlow(absence.failure)
    }

/**
 * A callee list leaves out the call in a callback that the named policy excludes. An immutable value that runs can run
 * in the subject of the read, and no row says so. Each other flow keeps the decision of the graph admission.
 */
private fun CompleteStaticCallbackGraph.unaccountedCallee(): StaticCallbackGraphFailure? =
    when (val policy = observation.policy) {
        CallbackNamedCallPolicy.AdmittedDirect,
        CallbackNamedCallPolicy.AdmittedInline -> null
        is CallbackNamedCallPolicy.Unavailable -> StaticCallbackGraphFailure.UnprovenPolicy(policy)
        is CallbackNamedCallPolicy.Excluded ->
            when (val flow = observation.flow) {
                is CallbackInvocationFlowRead.Immutable -> unnamedRun()
                is CallbackInvocationFlowRead.Observed -> null
                is CallbackInvocationFlowRead.Unavailable -> StaticCallbackGraphFailure.Unavailable(flow.cause)
                is CallbackInvocationFlowRead.ContractRejected -> StaticCallbackGraphFailure.InvalidFlow(flow.cause)
            }
    }

/** An immutable value runs when one of its uses can invoke it. With no such use, nothing runs the call. */
private fun CompleteStaticCallbackGraph.unnamedRun(): StaticCallbackGraphFailure? =
    if (edges.filterIsInstance<StaticCallbackEdge.ImmutableUses>().none { it.use.canInvoke() }) null
    else StaticCallbackGraphFailure.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)

/**
 * A supplied value does not run only when an exhaustive scan of the formal body finds no invocation, no obligation and
 * no forwarding of the parameter. Each weaker fact keeps the conservative answer.
 */
private fun ImmutableCallbackInvocationUse.canInvoke(): Boolean =
    when (this) {
        is ImmutableCallbackInvocationUse.Direct -> true
        is ImmutableCallbackInvocationUse.Unused -> false
        is ImmutableCallbackInvocationUse.Supplied ->
            when (summary.scan) {
                CallbackInvocationScan.INCOMPLETE,
                CallbackInvocationScan.NOT_APPLICABLE -> true
                CallbackInvocationScan.EXHAUSTIVE ->
                    summary.invocations.isNotEmpty() ||
                        summary.obligations.isNotEmpty() ||
                        summary.forwarding.forwards()
            }
    }

private fun CallbackForwardingEvidence.forwards(): Boolean =
    when (this) {
        CallbackForwardingEvidence.InvocationRoutes -> false
        is CallbackForwardingEvidence.ExhaustedGraph -> graph.forwardings.isNotEmpty()
    }
