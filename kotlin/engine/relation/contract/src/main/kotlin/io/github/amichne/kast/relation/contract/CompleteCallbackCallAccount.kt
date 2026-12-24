package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement

/**
 * A complete static callback graph whose body call a caller list or a callee list accounts for. Such a list may
 * conclude that a call is absent only when each call it leaves out has an account: a row names the edge, or the proof
 * shows that no declaration the list could name takes part in it.
 */
class CompleteCallbackCallAccount
private constructor(val graph: CompleteStaticCallbackGraph, val account: CallbackCallAccount) {
    companion object {
        fun admit(
            observation: RelationCallbackObservation
        ): Refinement<CompleteCallbackCallAccount, StaticCallbackGraphFailure> =
            when (val graph = CompleteStaticCallbackGraph.admit(observation)) {
                is Refinement.Rejected -> graph
                is Refinement.Refined ->
                    when (val account = observation.account()) {
                        is Refinement.Rejected -> account
                        is Refinement.Refined ->
                            Refinement.Refined(CompleteCallbackCallAccount(graph.value, account.value))
                    }
            }
    }
}

/** How a complete list accounts for one callback call. */
sealed interface CallbackCallAccount {
    /** The list holds [row]. */
    data class Row(val row: CallbackRow.Named) : CallbackCallAccount

    /** The named-call policy admits the call, so the list holds its lexical row. */
    data object LexicalRow : CallbackCallAccount

    /** Nothing runs the call. */
    data object NotRun : CallbackCallAccount

    /** A declaration outside the workspace runs the call. */
    data object InvokerOutsideWorkspace : CallbackCallAccount

    /** The declaration that the row would name is outside the destination of the list. */
    data object OutsideDestination : CallbackCallAccount
}

private fun RelationCallbackObservation.account(): Refinement<CallbackCallAccount, StaticCallbackGraphFailure> =
    when (val row = callbackRow()) {
        is CallbackRow.Named ->
            when (row.coverage) {
                CallbackRunCoverage.EVERY_RUN -> Refinement.Refined(CallbackCallAccount.Row(row))
                CallbackRunCoverage.SOME_RUNS -> partlyNamed(row)
            }
        CallbackRow.AlreadyNamed -> Refinement.Refined(CallbackCallAccount.LexicalRow)
        is CallbackRow.None -> row.reason.account(policy)
    }

/** A callee list needs only the run of its subject. A caller list also needs the declaration of each other run. */
private fun RelationCallbackObservation.partlyNamed(
    row: CallbackRow.Named
): Refinement<CallbackCallAccount, StaticCallbackGraphFailure> =
    when (meaning) {
        RelationMeaning.Callers -> Refinement.Rejected(unnamedRun)
        RelationMeaning.Callees -> Refinement.Refined(CallbackCallAccount.Row(row))
    }

private val unnamedRun = StaticCallbackGraphFailure.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)

/**
 * The account of a call that has no row, or the gap that it leaves. A reason that the graph admission already rejects
 * stays a rejection here: it never becomes an account.
 */
private fun CallbackRowAbsence.account(
    policy: CallbackNamedCallPolicy
): Refinement<CallbackCallAccount, StaticCallbackGraphFailure> =
    when (this) {
        CallbackRowAbsence.NotRun -> Refinement.Refined(CallbackCallAccount.NotRun)
        CallbackRowAbsence.InvokerOutsideWorkspace -> Refinement.Refined(CallbackCallAccount.InvokerOutsideWorkspace)
        CallbackRowAbsence.OutsideDestination -> Refinement.Refined(CallbackCallAccount.OutsideDestination)
        // The callback runs, and no row that the list can hold names the declaration that supplies the run.
        CallbackRowAbsence.ImmutableValue,
        CallbackRowAbsence.DeferredOutsideDelegate,
        CallbackRowAbsence.DeferredByReceiver,
        CallbackRowAbsence.LaterRunner -> Refinement.Rejected(unnamedRun)
        CallbackRowAbsence.ScanUnproven -> Refinement.Rejected(StaticCallbackGraphFailure.IncompleteScan)
        CallbackRowAbsence.DefaultParameter -> Refinement.Rejected(StaticCallbackGraphFailure.UnsupportedDefaultSupply)
        is CallbackRowAbsence.PolicyUnavailable ->
            Refinement.Rejected(StaticCallbackGraphFailure.UnprovenPolicy(policy))
        is CallbackRowAbsence.DestinationUnproven -> Refinement.Rejected(StaticCallbackGraphFailure.Unavailable(cause))
        is CallbackRowAbsence.Flow -> Refinement.Rejected(StaticCallbackGraphFailure.Unavailable(cause))
        is CallbackRowAbsence.ContractRejected -> Refinement.Rejected(StaticCallbackGraphFailure.InvalidFlow(failure))
    }
