package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity

/**
 * What one callback observation adds to a CALLERS or CALLEES answer. A proven callback edge names the declaration that
 * runs the callback and the declaration that the callback calls. A call the named policy already admits is a named
 * fact. Every other callback stays out of the rows, for a reason that the observation keeps.
 */
sealed interface CallbackRow {
    /** [source] runs the callback that calls [target], for the reason [attribution] states. */
    data class Named(
        val source: CompilerGroundedSymbolEvidence,
        val target: CompilerGroundedSymbolEvidence,
        val attribution: RelationCallerAttribution,
    ) : CallbackRow

    /** The named-call policy admits the occurrence, so a lexical fact already names it. */
    data object AlreadyNamed : CallbackRow

    /** No row names the callback edge. */
    data class None(val reason: CallbackRowAbsence) : CallbackRow
}

/** Why a callback edge has no row. */
sealed interface CallbackRowAbsence {
    /** The named-call policy could not classify the occurrence. */
    data class PolicyUnavailable(val cause: CallbackNamedCallUnavailableCause) : CallbackRowAbsence

    /** The callback is a default parameter value, so no call site supplies it. */
    data object DefaultParameter : UnprovenCallbackRun

    /** The callback is held in an immutable value; no proof names the declaration that runs it. */
    data object ImmutableValue : UnprovenCallbackRun

    /** The callback reaches `lazy` other than as the delegate of a property. */
    data object DeferredOutsideDelegate : UnprovenCallbackRun

    /** The receiving function keeps the callback and runs it only from a body that runs later. */
    data object DeferredByReceiver : UnprovenCallbackRun

    /** Another declaration than the CALLEES subject runs the callback later, so the call is not a callee. */
    data object LaterRunner : CallbackRowAbsence

    /** The declared invoker is not a workspace declaration, so no endpoint can name it. */
    data object InvokerOutsideWorkspace : CallbackRowAbsence

    /** An exhaustive scan shows that nothing runs the callback, or that nothing runs a lambda that contains it. */
    data object NotRun : CallbackRowAbsence

    /** The compiler scan did not exhaust the callee body. */
    data object ScanUnproven : UnprovenCallbackRun

    /** The flow read keeps [cause] as an obligation or as the reason it is unavailable. */
    data class Flow(val cause: CallbackInvocationFlowCause) : UnprovenCallbackRun

    /** The flow evidence failed its contract. */
    data class ContractRejected(val failure: CallbackInvocationFlowFailure) : UnprovenCallbackRun

    /** The result site is a formal invocation. The declaration this row would name is outside the destination. */
    data object OutsideDestination : CallbackRowAbsence

    /** The result site did not establish membership of the declaration this row would name. */
    data class DestinationUnproven(val cause: CallbackInvocationFlowCause) : CallbackRowAbsence
}

/** Why no proof names a declaration that runs the callback. */
sealed interface UnprovenCallbackRun : CallbackRowAbsence

/** The row this observation adds, for each runner that [CallbackRunner] can prove. */
fun RelationCallbackObservation.callbackRow(): CallbackRow =
    when (val policy = policy) {
        CallbackNamedCallPolicy.AdmittedDirect,
        CallbackNamedCallPolicy.AdmittedInline -> CallbackRow.AlreadyNamed
        is CallbackNamedCallPolicy.Unavailable -> CallbackRow.None(CallbackRowAbsence.PolicyUnavailable(policy.cause))
        is CallbackNamedCallPolicy.Excluded ->
            when (val runner = flow.runs().runner) {
                is CallbackRunner.InPlace ->
                    named(
                        lexicalOwner,
                        RelationCallerAttribution.CallbackInPlace(
                            runner.proof,
                            flow.evidence().basis.weakestWith(runner.proof.strongestEvidence),
                        ),
                    )
                is CallbackRunner.Invoker -> laterRow { invokerRow(runner.binding) }
                is CallbackRunner.Delegate ->
                    laterRow {
                        named(
                            runner.property,
                            RelationCallerAttribution.CallbackDeferred(
                                flow
                                    .evidence()
                                    .basis
                                    .weakestWith(CallbackEvidenceClass.REVIEWED_STANDARD_LIBRARY_CONTRACT)
                            ),
                        )
                    }
                // The policy admits a literal that its owner invokes, so only an immutable value reaches this case.
                CallbackRunner.Direct -> CallbackRow.None(CallbackRowAbsence.ImmutableValue)
                CallbackRunner.Nobody -> CallbackRow.None(CallbackRowAbsence.NotRun)
                is CallbackRunner.Unproven -> CallbackRow.None(runner.reason)
            }
    }

/** The declaration that runs a callback later is a caller of the call. Its supplier does not run the call. */
private inline fun RelationCallbackObservation.laterRow(caller: () -> CallbackRow): CallbackRow =
    when (meaning) {
        RelationMeaning.Callers -> caller()
        RelationMeaning.Callees -> CallbackRow.None(CallbackRowAbsence.LaterRunner)
    }

private fun RelationCallbackObservation.invokerRow(binding: CallbackDeclaredInvoker): CallbackRow =
    when (binding.invoker.file) {
        is SymbolDiscoveryFileIdentity.Workspace ->
            named(binding.invoker, RelationCallerAttribution.CallbackInvoker(binding.rule))
        is SymbolDiscoveryFileIdentity.External -> CallbackRow.None(CallbackRowAbsence.InvokerOutsideWorkspace)
    }

/**
 * [CallbackResultSites] admits exactly one site per callback that places the related declaration of the row in scope:
 * the occurrence for CALLERS and the target for CALLEES. Membership of a formal invocation alone cannot admit a row.
 */
private fun RelationCallbackObservation.named(
    source: CompilerGroundedSymbolEvidence,
    attribution: RelationCallerAttribution,
): CallbackRow =
    when (val projection = resultProjection) {
        is CallbackResultProjection.Unproven ->
            CallbackRow.None(CallbackRowAbsence.DestinationUnproven(projection.cause))
        is CallbackResultProjection.Admitted ->
            when (projection.membership.site) {
                is CallbackResultSite.Occurrence,
                is CallbackResultSite.Target -> CallbackRow.Named(source, target, attribution)
                is CallbackResultSite.Invocation,
                is CallbackResultSite.DirectInvocation,
                is CallbackResultSite.AnonymousTarget -> CallbackRow.None(CallbackRowAbsence.OutsideDestination)
            }
    }
