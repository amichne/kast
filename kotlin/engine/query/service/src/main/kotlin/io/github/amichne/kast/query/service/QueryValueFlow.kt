package io.github.amichne.kast.query.service

import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.relation.contract.ValueFlowCompilerPort
import io.github.amichne.kast.relation.contract.ValueFlowRead
import io.github.amichne.kast.relation.contract.ValueFlowRejection
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import io.github.amichne.kast.relation.contract.ValueNativeOperation
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSitePlacementRead
import io.github.amichne.kast.relation.contract.ValueSitePlacementRequest
import io.github.amichne.kast.relation.contract.evidenceSources
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SourceRootCoveragePort
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/** The compiler value flow that a query service reads for `impact`. */
sealed interface QueryValueFlow {
    /** No compiler value flow: each read is rejected as unconfigured, and nothing is placed. */
    data object Unavailable : QueryValueFlow

    /** [sourceRoots] covers the evidence sources of each request before [port] reads them. */
    class Available(val port: ValueFlowCompilerPort, val sourceRoots: SourceRootCoveragePort) : QueryValueFlow
}

internal sealed interface QueryValueFlowAnswer {
    data class Read(val read: ValueFlowRead) : QueryValueFlowAnswer

    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : QueryValueFlowAnswer
}

/** The one place where a value flow read starts: the coverage of its evidence sources comes first. */
internal suspend fun QueryValueFlow.read(request: ValueFlowRequest): QueryValueFlowAnswer =
    when (this) {
        QueryValueFlow.Unavailable ->
            QueryValueFlowAnswer.Read(
                ValueFlowRead.Rejected(
                    ValueFlowRejection.Native.PortUnconfigured(ValueNativeOperation.FLOW_READ),
                    RelationWorkCount.NONE,
                )
            )
        is QueryValueFlow.Available ->
            when (val coverage = sourceRoots.cover(request.evidenceSources())) {
                is SourceRootCoverage.Imported -> QueryValueFlowAnswer.Read(port.read(request, coverage.proof))
                is SourceRootCoverage.NotImported -> QueryValueFlowAnswer.SourceRootsNotImported(coverage.roots)
            }
    }

internal suspend fun QueryValueFlow.place(request: ValueSitePlacementRequest): ValueSitePlacementRead =
    when (this) {
        QueryValueFlow.Unavailable ->
            ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.PORT_UNCONFIGURED, RelationWorkCount.NONE)
        is QueryValueFlow.Available -> port.place(request)
    }
