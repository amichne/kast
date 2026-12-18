package io.github.amichne.kast.query.contract

import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.relation.contract.ValueSitePlacement
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSitePlacementRead
import io.github.amichne.kast.relation.contract.ValueSitePlacementRequest
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import java.util.Collections

/** The workspace file and UTF-16 range of a site: the identity that a placement presents. */
data class QueryImpactPlacementKey(val file: SymbolDiscoveryFileIdentity, val range: ExactDeclarationTextRange) {
    companion object {
        fun of(site: ValueSite): QueryImpactPlacementKey = QueryImpactPlacementKey(site.enclosing.file, site.range)
    }
}

/** Where the Host placed one site range, or why it placed none. */
sealed interface QueryImpactSitePlacement {
    data class Placed(val placement: ValueSitePlacement) : QueryImpactSitePlacement

    data class Unplaced(val failure: QueryImpactPlacementFailure) : QueryImpactSitePlacement
}

/** Why a site has no position. [Host] keeps the Host's own cause. */
sealed interface QueryImpactPlacementFailure {
    /** The investigation was not placed by the Host, as in a run of evidence only. */
    data object NotPlaced : QueryImpactPlacementFailure

    data class Host(val failure: ValueSitePlacementFailure) : QueryImpactPlacementFailure
}

/** The Host's positions for the sites that the original value paths name, one per distinct file and range. */
class QueryImpactPlacements
private constructor(private val entries: Map<QueryImpactPlacementKey, QueryImpactSitePlacement>) {
    val size: Int
        get() = entries.size

    fun placement(site: ValueSite): QueryImpactSitePlacement =
        entries[QueryImpactPlacementKey.of(site)]
            ?: QueryImpactSitePlacement.Unplaced(QueryImpactPlacementFailure.NotPlaced)

    companion object {
        val NONE = QueryImpactPlacements(emptyMap())

        /** One request per file and read authority, holding each distinct range that [paths] name. */
        fun requests(paths: List<QueryImpactPath>): List<ValueSitePlacementRequest> =
            paths
                .flatMap { it.namedSites() }
                .groupBy({ it.enclosing.lease to it.enclosing.file }, { it.range })
                .map { (owner, ranges) -> ValueSitePlacementRequest.of(owner.first, owner.second, ranges) }

        /** The answer to each request, in request order; an unplaced answer keeps the Host's cause for each range. */
        fun of(answers: List<Pair<ValueSitePlacementRequest, ValueSitePlacementRead>>): QueryImpactPlacements {
            val entries = LinkedHashMap<QueryImpactPlacementKey, QueryImpactSitePlacement>()
            for ((request, read) in answers) for (range in request.ranges) {
                entries[QueryImpactPlacementKey(request.file, range)] =
                    when (read) {
                        is ValueSitePlacementRead.Placed ->
                            read.placements[range]?.let(QueryImpactSitePlacement::Placed)
                                ?: QueryImpactSitePlacement.Unplaced(
                                    QueryImpactPlacementFailure.Host(ValueSitePlacementFailure.PLACEMENT_MISMATCH)
                                )
                        is ValueSitePlacementRead.Unplaced ->
                            QueryImpactSitePlacement.Unplaced(QueryImpactPlacementFailure.Host(read.failure))
                    }
            }
            return QueryImpactPlacements(Collections.unmodifiableMap(entries))
        }
    }
}

/** The producer, the site each step reaches, and the site where the path stops. */
fun QueryImpactPath.namedSites(): List<ValueSite> = listOf(producer) + steps.map { it.target } + terminal.site
