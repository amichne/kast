package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ImpactExecutionStopKindDocument
import io.github.amichne.kast.protocol.contract.QueryImpactStopCountDocument
import io.github.amichne.kast.protocol.contract.QueryImpactStopDocument
import io.github.amichne.kast.query.contract.QueryImpactExecutionStopKind
import io.github.amichne.kast.query.contract.QueryImpactStopCause
import io.github.amichne.kast.query.contract.QueryImpactStopCount

/** Each distinct stop cause of the original paths, in the order a path first names it, with its count. */
internal fun List<QueryImpactStopCount>.impactStopsDocument():
    ImpactProjected<BoundedProtocolList<QueryImpactStopCountDocument>> = map {
    QueryImpactStopCountDocument(it.cause.impactDocument(), it.count.toLong())
}
    .impactBounded()

private fun QueryImpactStopCause.impactDocument(): QueryImpactStopDocument =
    when (this) {
        is QueryImpactStopCause.Flow -> QueryImpactStopDocument.UnresolvedFlow(cause.impactDocument())
        is QueryImpactStopCause.NativeRead -> QueryImpactStopDocument.UnresolvedNativeRead(cause.impactDocument())
        is QueryImpactStopCause.ContractRead -> QueryImpactStopDocument.UnresolvedContractRead(cause.impactDocument())
        is QueryImpactStopCause.Execution ->
            QueryImpactStopDocument.ExecutionStop(
                when (kind) {
                    QueryImpactExecutionStopKind.CYCLE -> ImpactExecutionStopKindDocument.CYCLE
                    QueryImpactExecutionStopKind.CHECKPOINT_CAPACITY ->
                        ImpactExecutionStopKindDocument.CHECKPOINT_CAPACITY
                }
            )
        is QueryImpactStopCause.Boundary -> QueryImpactStopDocument.UnresolvedBoundary(reason.impactDocument())
        is QueryImpactStopCause.PeerContinuation ->
            QueryImpactStopDocument.UnresolvedPeerContinuation(reason.impactDocument())
    }
