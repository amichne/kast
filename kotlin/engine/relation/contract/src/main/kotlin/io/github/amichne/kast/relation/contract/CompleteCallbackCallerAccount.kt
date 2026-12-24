package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement

/**
 * A complete static callback graph whose body call a caller list accounts for. A caller list may conclude that a
 * declaration has no other caller only when each call it leaves out has an account: a row names the declaration that
 * runs the call, or the proof shows that no declaration the list could name runs it. A graph that runs an immutable
 * callback value has neither: the value runs, and no row names its runner.
 */
class CompleteCallbackCallerAccount
private constructor(val graph: CompleteStaticCallbackGraph, val row: CallbackCallerRow) {
    companion object {
        fun admit(
            observation: RelationCallbackObservation
        ): Refinement<CompleteCallbackCallerAccount, StaticCallbackGraphFailure> =
            when (val graph = CompleteStaticCallbackGraph.admit(observation)) {
                is Refinement.Rejected -> graph
                is Refinement.Refined -> account(graph.value)
            }

        private fun account(
            graph: CompleteStaticCallbackGraph
        ): Refinement<CompleteCallbackCallerAccount, StaticCallbackGraphFailure> =
            when (val row = graph.observation.callerRow()) {
                is CallbackCallerRow.Named,
                CallbackCallerRow.AlreadyNamed -> Refinement.Refined(CompleteCallbackCallerAccount(graph, row))
                is CallbackCallerRow.None ->
                    when (val gap = graph.unaccounted(row.reason)) {
                        null -> Refinement.Refined(CompleteCallbackCallerAccount(graph, row))
                        else -> Refinement.Rejected(gap)
                    }
            }
    }
}

/**
 * The failure of a graph whose body call has no row for [absence], or null when the absence leaves no caller that a
 * list could name. A reason that the graph admission already rejects stays a rejection here: it never becomes an
 * account.
 */
private fun CompleteStaticCallbackGraph.unaccounted(absence: CallbackCallerRowAbsence): StaticCallbackGraphFailure? =
    when (absence) {
        // Only a CALLERS read lists callers, so no other read concludes their absence.
        CallbackCallerRowAbsence.NotCallers -> null
        // Each use of the value is an edge that runs the body. With no such edge, nothing runs the call.
        CallbackCallerRowAbsence.ImmutableValue ->
            if (edges.none { it is StaticCallbackEdge.ImmutableUses }) null
            else StaticCallbackGraphFailure.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
        // The graph holds the evidence of each runner: a declaration outside the workspace or outside the destination,
        // an exhaustive scan that found no invocation, or a `lazy` value that no property delegates to.
        CallbackCallerRowAbsence.InvokerOutsideWorkspace,
        CallbackCallerRowAbsence.DestinationUnproven,
        CallbackCallerRowAbsence.ScanUnproven,
        CallbackCallerRowAbsence.DeferredOutsideDelegate -> null
        is CallbackCallerRowAbsence.PolicyUnavailable -> StaticCallbackGraphFailure.UnprovenPolicy(observation.policy)
        CallbackCallerRowAbsence.DefaultParameter -> StaticCallbackGraphFailure.UnsupportedDefaultSupply
        is CallbackCallerRowAbsence.Flow -> StaticCallbackGraphFailure.Unavailable(absence.cause)
        is CallbackCallerRowAbsence.ContractRejected -> StaticCallbackGraphFailure.InvalidFlow(absence.failure)
    }
