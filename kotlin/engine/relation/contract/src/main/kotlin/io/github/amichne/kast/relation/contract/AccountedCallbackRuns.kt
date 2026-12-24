package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement

/**
 * The runs of a callback that a list can account for. A caller list looks for each declaration that runs the call, so
 * it needs a place for every run before it holds a row, leaves one out or drops the callback from its destination.
 */
sealed interface AccountedCallbackRuns {
    /** The proof names each declaration that runs the callback, or shows that nothing runs it. */
    data object EveryRun : AccountedCallbackRuns

    /** A callee list holds the calls of its subject. A run by another declaration says nothing about the subject. */
    data object RunOfSubject : AccountedCallbackRuns

    companion object {
        fun admit(
            observation: RelationCallbackObservation
        ): Refinement<AccountedCallbackRuns, StaticCallbackGraphFailure> =
            when (observation.meaning) {
                RelationMeaning.Callees -> Refinement.Refined(RunOfSubject)
                RelationMeaning.Callers ->
                    when (observation.policy) {
                        // The lexical fact is the row of a call that the named-call policy admits.
                        CallbackNamedCallPolicy.AdmittedDirect,
                        CallbackNamedCallPolicy.AdmittedInline -> Refinement.Refined(EveryRun)
                        is CallbackNamedCallPolicy.Excluded,
                        is CallbackNamedCallPolicy.Unavailable -> observation.flow.runs().everyRun()
                    }
            }

        private fun CallbackRuns.everyRun(): Refinement<AccountedCallbackRuns, StaticCallbackGraphFailure> =
            when (coverage) {
                CallbackRunCoverage.SOME_RUNS -> Refinement.Rejected(unnamedRun)
                CallbackRunCoverage.EVERY_RUN ->
                    when (runner) {
                        CallbackRunner.Direct,
                        is CallbackRunner.InPlace,
                        is CallbackRunner.Invoker,
                        is CallbackRunner.Delegate,
                        CallbackRunner.Nobody -> Refinement.Refined(EveryRun)
                        is CallbackRunner.Unproven -> Refinement.Rejected(runner.reason.failure())
                    }
            }
    }
}

/** The callback runs, and no row that the list can hold names the declaration that supplies the run. */
internal val unnamedRun: StaticCallbackGraphFailure =
    StaticCallbackGraphFailure.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)

internal fun UnprovenCallbackRun.failure(): StaticCallbackGraphFailure =
    when (this) {
        CallbackRowAbsence.ImmutableValue,
        CallbackRowAbsence.DeferredOutsideDelegate,
        CallbackRowAbsence.DeferredByReceiver -> unnamedRun
        CallbackRowAbsence.ScanUnproven -> StaticCallbackGraphFailure.IncompleteScan
        CallbackRowAbsence.DefaultParameter -> StaticCallbackGraphFailure.UnsupportedDefaultSupply
        is CallbackRowAbsence.Flow -> StaticCallbackGraphFailure.Unavailable(cause)
        is CallbackRowAbsence.ContractRejected -> StaticCallbackGraphFailure.InvalidFlow(failure)
    }
