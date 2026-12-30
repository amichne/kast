package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ExecutionBudgetDocument
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireResponseByteMinimum

/** Reject a supplied allowance that cannot hold even the mandatory envelope identity, before read dispatch. */
internal fun HostedRequest.Work.admitResponseBudget(): Refinement<HostedRequest.Work, HostedEndpointFailure> =
    when (this) {
        is HostedRequest.Query ->
            admit(request.executionBudget, CanonicalOperationWireBindings.queryRun.minimumResponseBytes)
        is HostedRequest.Source ->
            admit(request.executionBudget, CanonicalOperationWireBindings.sourceRead.minimumResponseBytes)
        is HostedRequest.Diagnostic ->
            admit(request.executionBudget, CanonicalOperationWireBindings.diagnosticCheck.minimumResponseBytes)
        else -> Refinement.Refined(this)
    }

private fun HostedRequest.Work.admit(
    requested: ExecutionBudgetDocument?,
    minimum: WireResponseByteMinimum,
): Refinement<HostedRequest.Work, HostedEndpointFailure> =
    when (val bytes = requested?.maxReturnedBytes) {
        null -> Refinement.Refined(this)
        else ->
            if (minimum.admits(bytes)) Refinement.Refined(this)
            else Refinement.Rejected(HostedEndpointFailure.INVALID_REQUEST)
    }
