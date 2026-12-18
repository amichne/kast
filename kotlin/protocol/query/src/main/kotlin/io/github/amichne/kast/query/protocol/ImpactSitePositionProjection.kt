package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ImpactExcerptExtentDocument
import io.github.amichne.kast.protocol.contract.ImpactExcerptTextDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementFailureDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePositionDocument
import io.github.amichne.kast.protocol.contract.ImpactSourceExcerptDocument
import io.github.amichne.kast.protocol.contract.ImpactSourcePositionDocument
import io.github.amichne.kast.query.contract.QueryHostReadLimit
import io.github.amichne.kast.query.contract.QueryImpactPath
import io.github.amichne.kast.query.contract.QueryImpactPlacementFailure
import io.github.amichne.kast.query.contract.QueryImpactPlacementKey
import io.github.amichne.kast.query.contract.QueryImpactPlacements
import io.github.amichne.kast.query.contract.QueryImpactSitePlacement
import io.github.amichne.kast.query.contract.namedRanges
import io.github.amichne.kast.relation.contract.ValueSitePlacement
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSourceExcerpt
import io.github.amichne.kast.relation.contract.ValueSourceExcerptExtent
import io.github.amichne.kast.relation.contract.ValueSourcePosition

/**
 * Each distinct range the path names, in the order it names them, with the Host's placement of it: each site, then the
 * expression where the path stops, when its terminal names one.
 */
internal fun QueryImpactPath.positionsDocument(
    placements: QueryImpactPlacements
): ImpactProjected<BoundedProtocolList<ImpactSitePositionDocument>> =
    namedRanges().map { it.key }.positionsDocument(placements)

/** The Host's placement of each distinct key, in the order of [this]. */
internal fun List<QueryImpactPlacementKey>.positionsDocument(
    placements: QueryImpactPlacements
): ImpactProjected<BoundedProtocolList<ImpactSitePositionDocument>> =
    distinct().impactEach { key ->
        key.file.stableValue
            .impactText()
            .impactZip(key.range.impactDocument())
            .impactZip(placements.placement(key).impactDocument())
            .impactMap { (site, placement) -> ImpactSitePositionDocument(site.first, site.second, placement) }
    }

private fun QueryImpactSitePlacement.impactDocument(): ImpactProjected<ImpactSitePlacementDocument> =
    when (this) {
        is QueryImpactSitePlacement.Placed -> placement.impactDocument()
        is QueryImpactSitePlacement.Unplaced ->
            Refinement.Refined(ImpactSitePlacementDocument.Unplaced(failure.impactDocument()))
    }

private fun ValueSitePlacement.impactDocument(): ImpactProjected<ImpactSitePlacementDocument> =
    excerpt.impactDocument().impactMap { excerpt ->
        ImpactSitePlacementDocument.Placed(start.impactDocument(), end.impactDocument(), excerpt)
    }

private fun ValueSourceExcerpt.impactDocument(): ImpactProjected<ImpactSourceExcerptDocument> =
    ImpactExcerptTextDocument.parse(text)
        .impactFailure { ImpactPathProjectionFailure.DOMAIN_PROJECTION_REJECTED }
        .impactMap { text ->
            ImpactSourceExcerptDocument(
                text,
                when (extent) {
                    ValueSourceExcerptExtent.WHOLE -> ImpactExcerptExtentDocument.WHOLE
                    ValueSourceExcerptExtent.CUT -> ImpactExcerptExtentDocument.CUT
                },
                ValueSourceExcerpt.LIMIT,
            )
        }

private fun ValueSourcePosition.impactDocument() = ImpactSourcePositionDocument(line, column)

private fun QueryImpactPlacementFailure.impactDocument(): ImpactSitePlacementFailureDocument =
    when (this) {
        QueryImpactPlacementFailure.NotPlaced -> ImpactSitePlacementFailureDocument.NOT_PLACED
        is QueryImpactPlacementFailure.Withheld ->
            when (limit) {
                QueryHostReadLimit.WORK_LIMIT_REACHED -> ImpactSitePlacementFailureDocument.WORK_LIMIT_REACHED
                QueryHostReadLimit.TIME_LIMIT_REACHED -> ImpactSitePlacementFailureDocument.TIME_LIMIT_REACHED
            }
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
