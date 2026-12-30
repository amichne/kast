package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireDecoding

/** Pure canonical and host admission. The existing public adapter retains its rejection contract. */
internal fun HostReadOperation.admitResponse(
    raw: String,
    root: CanonicalRoot,
    descriptor: HostDescriptor,
): Refinement<Unit, HostResponseDecodeFailure> {
    val decoded =
        when (this) {
            HostReadOperation.QUERY_RUN -> CanonicalOperationWireBindings.queryRun.decodeOutcome(raw)
            HostReadOperation.SOURCE_READ -> CanonicalOperationWireBindings.sourceRead.decodeOutcome(raw)
            HostReadOperation.DIAGNOSTIC_CHECK -> CanonicalOperationWireBindings.diagnosticCheck.decodeOutcome(raw)
            HostReadOperation.DECLARED_EFFECTS_CHECK ->
                CanonicalOperationWireBindings.declaredEffectsCheck.decodeOutcome(raw)
            HostReadOperation.CALL_REPLACEMENT_PLAN ->
                CanonicalOperationWireBindings.callReplacementPlan.decodeOutcome(raw)
            HostReadOperation.INSPECTION_RUN -> CanonicalOperationWireBindings.inspectionRun.decodeOutcome(raw)
        }
    return when (decoded) {
        is WireDecoding.Rejected -> Refinement.Rejected(HostResponseDecodeFailure.Wire(decoded.failure))
        is WireDecoding.Decoded ->
            when (val outcome = decoded.value) {
                is OperationOutcome.Complete -> admitResponseBasis(outcome.evidence.basis, root, descriptor)
                is OperationOutcome.Qualified -> admitResponseBasis(outcome.evidence.basis, root, descriptor)
                is OperationOutcome.Rejected -> Refinement.Refined(Unit)
            }
    }
}

internal fun admitResponseBasis(
    basis: EvidenceBasis,
    root: CanonicalRoot,
    descriptor: HostDescriptor,
): Refinement<Unit, HostResponseDecodeFailure> =
    when (basis) {
        is EvidenceBasis.Published ->
            Refinement.Rejected(HostResponseDecodeFailure.Basis(HostResponseBasisFailure.PUBLISHED))
        is EvidenceBasis.Live ->
            when {
                basis.evidence.workspaceRoot != root.path.toString() ->
                    Refinement.Rejected(HostResponseDecodeFailure.Basis(HostResponseBasisFailure.ROOT_MISMATCH))
                basis.evidence.host != descriptor.host ->
                    Refinement.Rejected(HostResponseDecodeFailure.Basis(HostResponseBasisFailure.HOST_MISMATCH))
                else -> Refinement.Refined(Unit)
            }
    }
