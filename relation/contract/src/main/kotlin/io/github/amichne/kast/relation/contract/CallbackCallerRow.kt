package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity

/**
 * What one callback observation adds to a CALLERS answer. A proven callback edge names the declaration that runs the
 * callback; a call the named policy already admits is a named fact; every other callback stays out of the rows, for a
 * reason that the observation keeps.
 */
sealed interface CallbackCallerRow {
    /** [source] runs the callback that contains the occurrence, for the reason [attribution] states. */
    data class Named(val source: CompilerGroundedSymbolEvidence, val attribution: RelationCallerAttribution) :
        CallbackCallerRow

    /** The named-call policy admits the occurrence, so a lexical caller fact already names it. */
    data object AlreadyNamed : CallbackCallerRow

    /** No row names the callback edge. */
    data class None(val reason: CallbackCallerRowAbsence) : CallbackCallerRow
}

/** Why a callback edge has no CALLERS row. */
sealed interface CallbackCallerRowAbsence {
    /** Only a CALLERS read names callback edges. */
    data object NotCallers : CallbackCallerRowAbsence

    /** The named-call policy could not classify the occurrence. */
    data class PolicyUnavailable(val cause: CallbackNamedCallUnavailableCause) : CallbackCallerRowAbsence

    /** The callback is a default parameter value, so no call site supplies it. */
    data object DefaultParameter : CallbackCallerRowAbsence

    /** The callback is held in an immutable value; no proof names the declaration that runs it. */
    data object ImmutableValue : CallbackCallerRowAbsence

    /** The callback reaches `lazy` other than as the delegate of a property. */
    data object DeferredOutsideDelegate : CallbackCallerRowAbsence

    /** The declared invoker is not a workspace declaration, so no endpoint can name it. */
    data object InvokerOutsideWorkspace : CallbackCallerRowAbsence

    /** The compiler scan did not exhaust the callee body, or found no invocation of the parameter. */
    data object ScanUnproven : CallbackCallerRowAbsence

    /** The flow read keeps [cause] as an obligation or as the reason it is unavailable. */
    data class Flow(val cause: CallbackInvocationFlowCause) : CallbackCallerRowAbsence

    /** The flow evidence failed its contract. */
    data class ContractRejected(val failure: CallbackInvocationFlowFailure) : CallbackCallerRowAbsence

    /**
     * No admitted result site places the occurrence, and so its lexical owner, inside the destination. The edge stays
     * callback evidence: a caller row may not cross the destination scope.
     */
    data object DestinationUnproven : CallbackCallerRowAbsence
}

/** The row this observation adds: decided over each binding variant, never by a default branch. */
fun RelationCallbackObservation.callerRow(): CallbackCallerRow {
    if (meaning != RelationMeaning.Callers) return CallbackCallerRow.None(CallbackCallerRowAbsence.NotCallers)
    return when (val policy = policy) {
        CallbackNamedCallPolicy.AdmittedDirect,
        CallbackNamedCallPolicy.AdmittedInline -> CallbackCallerRow.AlreadyNamed
        is CallbackNamedCallPolicy.Unavailable ->
            CallbackCallerRow.None(CallbackCallerRowAbsence.PolicyUnavailable(policy.cause))
        is CallbackNamedCallPolicy.Excluded ->
            when (val row = flow.callerRow(lexicalOwner)) {
                is CallbackCallerRow.Named ->
                    if (occurrenceInDestination()) row
                    else CallbackCallerRow.None(CallbackCallerRowAbsence.DestinationUnproven)
                CallbackCallerRow.AlreadyNamed,
                is CallbackCallerRow.None -> row
            }
    }
}

/**
 * The occurrence is the first result site, so native membership names it whenever the selected scope admits it. The
 * occurrence lies inside its lexical owner, so the same proof places that owner inside the destination.
 */
private fun RelationCallbackObservation.occurrenceInDestination(): Boolean =
    when (val projection = resultProjection) {
        is CallbackResultProjection.Admitted -> projection.membership.site == CallbackResultSite.Occurrence(occurrence)
        is CallbackResultProjection.Unproven -> false
    }

private fun CallbackInvocationFlowRead.callerRow(lexicalOwner: CompilerGroundedSymbolEvidence): CallbackCallerRow =
    when (this) {
        is CallbackInvocationFlowRead.Immutable -> CallbackCallerRow.None(CallbackCallerRowAbsence.ImmutableValue)
        is CallbackInvocationFlowRead.Unavailable -> CallbackCallerRow.None(CallbackCallerRowAbsence.Flow(cause))
        is CallbackInvocationFlowRead.ContractRejected ->
            CallbackCallerRow.None(CallbackCallerRowAbsence.ContractRejected(cause))
        is CallbackInvocationFlowRead.Observed ->
            // Obligations reject the edge as they reject it today: the observation keeps each one.
            flow.obligations
                .minByOrNull { it.ordinal }
                ?.let { CallbackCallerRow.None(CallbackCallerRowAbsence.Flow(it)) }
                ?: flow.binding.callerRow(flow, lexicalOwner)
    }

private fun CallbackBindingEvidence.callerRow(
    flow: CallbackInvocationFlow,
    lexicalOwner: CompilerGroundedSymbolEvidence,
): CallbackCallerRow =
    when (this) {
        is CallbackBindingEvidence.Bound ->
            if (flow.scan == CallbackInvocationScan.EXHAUSTIVE && flow.invocations.isNotEmpty())
                CallbackCallerRow.Named(
                    lexicalOwner,
                    RelationCallerAttribution.CallbackInPlace(CallbackInPlaceProof.CompilerScan),
                )
            else CallbackCallerRow.None(CallbackCallerRowAbsence.ScanUnproven)
        is CallbackBindingEvidence.DependencyContract ->
            CallbackCallerRow.Named(
                lexicalOwner,
                RelationCallerAttribution.CallbackInPlace(
                    when (val authority = binding.authority) {
                        is CallbackDependencyContractAuthority.Binary -> CallbackInPlaceProof.BinaryContract
                        is CallbackDependencyContractAuthority.DeclaredByPack ->
                            CallbackInPlaceProof.PackRule(authority.rule)
                    }
                ),
            )
        is CallbackBindingEvidence.DeferredDependency -> binding.owner.callerRow()
        is CallbackBindingEvidence.DeclaredInvoker ->
            when (binding.invoker.file) {
                is SymbolDiscoveryFileIdentity.Workspace ->
                    CallbackCallerRow.Named(
                        binding.invoker,
                        RelationCallerAttribution.CallbackInvoker(binding.rule),
                    )
                is SymbolDiscoveryFileIdentity.External ->
                    CallbackCallerRow.None(CallbackCallerRowAbsence.InvokerOutsideWorkspace)
            }
        is CallbackBindingEvidence.Direct -> CallbackCallerRow.AlreadyNamed
        is CallbackBindingEvidence.Default -> CallbackCallerRow.None(CallbackCallerRowAbsence.DefaultParameter)
        is CallbackBindingEvidence.Unavailable -> CallbackCallerRow.None(CallbackCallerRowAbsence.Flow(cause))
    }

/** Only a property delegate names one declaration that runs `lazy`; any other supplier has no row. */
private fun CallbackDeferredSupplier.callerRow(): CallbackCallerRow =
    when (execution) {
        CallbackDeferredExecution.Delegate ->
            when (evidence.signature) {
                is CanonicalCompilerSignature.Property ->
                    CallbackCallerRow.Named(evidence, RelationCallerAttribution.CallbackDeferred)
                is CanonicalCompilerSignature.Function,
                is CanonicalCompilerSignature.TypeAlias,
                is CanonicalCompilerSignature.ClassLike,
                is CanonicalCompilerSignature.EnumEntry,
                is CanonicalCompilerSignature.LocalFunction,
                is CanonicalCompilerSignature.LocalProperty,
                is CanonicalCompilerSignature.AnonymousObject ->
                    CallbackCallerRow.None(CallbackCallerRowAbsence.DeferredOutsideDelegate)
            }
        CallbackDeferredExecution.Declaration,
        is CallbackDeferredExecution.Accessor,
        is CallbackDeferredExecution.Initializer,
        is CallbackDeferredExecution.Invoked -> CallbackCallerRow.None(CallbackCallerRowAbsence.DeferredOutsideDelegate)
    }
