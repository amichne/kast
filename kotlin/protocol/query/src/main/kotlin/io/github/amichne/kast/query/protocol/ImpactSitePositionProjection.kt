package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementFailureDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePositionDocument
import io.github.amichne.kast.protocol.contract.ImpactSourcePositionDocument
import io.github.amichne.kast.query.contract.QueryImpactPath
import io.github.amichne.kast.query.contract.QueryImpactPlacementFailure
import io.github.amichne.kast.query.contract.QueryImpactPlacementKey
import io.github.amichne.kast.query.contract.QueryImpactPlacements
import io.github.amichne.kast.query.contract.QueryImpactSitePlacement
import io.github.amichne.kast.query.contract.namedSites
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSourcePosition

/** Each distinct site the path names, in the order it names them, with the Host's placement of its range. */
internal fun QueryImpactPath.positionsDocument(
    placements: QueryImpactPlacements
): ImpactProjected<BoundedProtocolList<ImpactSitePositionDocument>> =
    namedSites().distinctBy(QueryImpactPlacementKey::of).impactEach { site ->
        site.enclosing.file.stableValue.impactText().impactZip(site.range.impactDocument()).impactMap { (file, range) ->
            ImpactSitePositionDocument(file, range, placements.placement(site).impactDocument())
        }
    }

private fun QueryImpactSitePlacement.impactDocument(): ImpactSitePlacementDocument =
    when (this) {
        is QueryImpactSitePlacement.Placed ->
            ImpactSitePlacementDocument.Placed(placement.start.impactDocument(), placement.end.impactDocument())
        is QueryImpactSitePlacement.Unplaced -> ImpactSitePlacementDocument.Unplaced(failure.impactDocument())
    }

private fun ValueSourcePosition.impactDocument() = ImpactSourcePositionDocument(line, column)

private fun QueryImpactPlacementFailure.impactDocument(): ImpactSitePlacementFailureDocument =
    when (this) {
        QueryImpactPlacementFailure.NotPlaced -> ImpactSitePlacementFailureDocument.NOT_PLACED
        is QueryImpactPlacementFailure.Host ->
            when (failure) {
                ValueSitePlacementFailure.AUTHORITY_MOVED -> ImpactSitePlacementFailureDocument.AUTHORITY_MOVED
                ValueSitePlacementFailure.DOCUMENT_UNAVAILABLE ->
                    ImpactSitePlacementFailureDocument.DOCUMENT_UNAVAILABLE
                ValueSitePlacementFailure.RANGE_OUTSIDE_DOCUMENT ->
                    ImpactSitePlacementFailureDocument.RANGE_OUTSIDE_DOCUMENT
                ValueSitePlacementFailure.HOST_UNAVAILABLE -> ImpactSitePlacementFailureDocument.HOST_UNAVAILABLE
                ValueSitePlacementFailure.UNEXPECTED_FAILURE -> ImpactSitePlacementFailureDocument.UNEXPECTED_FAILURE
                ValueSitePlacementFailure.PORT_UNCONFIGURED -> ImpactSitePlacementFailureDocument.PORT_UNCONFIGURED
                ValueSitePlacementFailure.PLACEMENT_MISMATCH -> ImpactSitePlacementFailureDocument.PLACEMENT_MISMATCH
            }
    }
