package io.github.amichne.kast.query.contract

import io.github.amichne.kast.relation.contract.ValueFlowObligation
import io.github.amichne.kast.relation.contract.ValueFlowObligationEvidence
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.relation.contract.ValueSitePlacement
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSitePlacementRead
import io.github.amichne.kast.relation.contract.ValueSitePlacementRequest
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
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

    /** The query's grant ended before the Host read the file, so the query did not ask for it. */
    data class Withheld(val limit: QueryHostReadLimit) : QueryImpactPlacementFailure
}

/** The part of a query's grant that withholds one more Host read. */
enum class QueryHostReadLimit(val limitation: QueryLimitation) {
    WORK_LIMIT_REACHED(QueryLimitation.WORK_LIMIT_REACHED),
    TIME_LIMIT_REACHED(QueryLimitation.TIME_LIMIT_REACHED),
}

/** The Host's answer to one placement request, or the limit of the query's grant that withheld the read. */
sealed interface QueryImpactPlacementAnswer {
    data class Read(val read: ValueSitePlacementRead) : QueryImpactPlacementAnswer

    data class Withheld(val limit: QueryHostReadLimit) : QueryImpactPlacementAnswer
}

/**
 * The Host's positions for the sites that the original value paths name, and for the expression where each path stops,
 * one per distinct file and range.
 */
class QueryImpactPlacements
private constructor(private val entries: Map<QueryImpactPlacementKey, QueryImpactSitePlacement>) {
    val size: Int
        get() = entries.size

    fun placement(site: ValueSite): QueryImpactSitePlacement = placement(QueryImpactPlacementKey.of(site))

    fun placement(key: QueryImpactPlacementKey): QueryImpactSitePlacement =
        entries[key] ?: QueryImpactSitePlacement.Unplaced(QueryImpactPlacementFailure.NotPlaced)

    companion object {
        val NONE = QueryImpactPlacements(emptyMap())

        /** One request per file and read authority, holding each distinct range that [paths] name. */
        fun requests(paths: List<QueryImpactPath>): List<ValueSitePlacementRequest> =
            paths
                .flatMap { it.namedRanges() }
                .groupBy({ it.lease to it.key.file }, { it.key.range })
                .map { (owner, ranges) -> ValueSitePlacementRequest.of(owner.first, owner.second, ranges) }

        /** The answer to each request, in request order; an unplaced answer keeps its cause for each range. */
        fun of(answers: List<Pair<ValueSitePlacementRequest, QueryImpactPlacementAnswer>>): QueryImpactPlacements {
            val entries = LinkedHashMap<QueryImpactPlacementKey, QueryImpactSitePlacement>()
            for ((request, answer) in answers) for (range in request.ranges) {
                entries[QueryImpactPlacementKey(request.file, range)] =
                    when (answer) {
                        is QueryImpactPlacementAnswer.Withheld ->
                            QueryImpactSitePlacement.Unplaced(QueryImpactPlacementFailure.Withheld(answer.limit))
                        is QueryImpactPlacementAnswer.Read -> answer.read.placement(range)
                    }
            }
            return QueryImpactPlacements(Collections.unmodifiableMap(entries))
        }

        private fun ValueSitePlacementRead.placement(range: ExactDeclarationTextRange): QueryImpactSitePlacement =
            when (this) {
                is ValueSitePlacementRead.Placed ->
                    placements[range]?.let(QueryImpactSitePlacement::Placed)
                        ?: QueryImpactSitePlacement.Unplaced(
                            QueryImpactPlacementFailure.Host(ValueSitePlacementFailure.PLACEMENT_MISMATCH)
                        )
                is ValueSitePlacementRead.Unplaced ->
                    QueryImpactSitePlacement.Unplaced(QueryImpactPlacementFailure.Host(failure))
            }
    }
}

/** One range that a path names, with the read authority under which the Host places it. */
data class QueryImpactNamedRange(val lease: SemanticReadAuthority, val key: QueryImpactPlacementKey)

/** The producer, the site each step reaches, and the site where the path stops. */
fun QueryImpactPath.namedSites(): List<ValueSite> = listOf(producer) + steps.map { it.target } + terminal.site

/** Each site that the path names, then the expression where it stops, when its terminal names one. */
fun QueryImpactPath.namedRanges(): List<QueryImpactNamedRange> =
    namedSites().map { QueryImpactNamedRange(it.enclosing.lease, QueryImpactPlacementKey.of(it)) } +
        listOfNotNull(stopExpression())

/**
 * The expression where an unresolved flow stops, in the file of its site: the range its evidence names. A stop with no
 * expression evidence names none.
 */
fun QueryImpactPath.stopExpression(): QueryImpactNamedRange? =
    (terminal as? QueryImpactTerminal.Unresolved.Flow)?.obligation?.let { obligation ->
        obligation.stopRange()?.let { range ->
            QueryImpactNamedRange(
                obligation.site.enclosing.lease,
                QueryImpactPlacementKey(obligation.site.enclosing.file, range),
            )
        }
    }

private fun ValueFlowObligation.stopRange(): ExactDeclarationTextRange? =
    when (val evidence = evidence) {
        is ValueFlowObligationEvidence.Expression -> evidence.range
        is ValueFlowObligationEvidence.StringConversion -> evidence.entryRange
        ValueFlowObligationEvidence.None,
        is ValueFlowObligationEvidence.CallbackInput,
        is ValueFlowObligationEvidence.ImplementationDispatch -> null
    }
