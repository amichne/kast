package io.github.amichne.kast.query.service

import io.github.amichne.kast.query.contract.AdmittedQueryPlan
import io.github.amichne.kast.query.contract.QueryCoverage
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.query.contract.QueryValuePathAccountingStatus
import io.github.amichne.kast.query.contract.accountingStatus
import io.github.amichne.kast.query.contract.hasUnresolvedWalkEvidence

internal fun retainedQueryLimitations(result: QueryRetainedResult): List<QueryLimitation> {
    val inherited = (result.coverage as? QueryCoverage.Qualified)?.limitations.orEmpty()
    val failures =
        result.failures.map { failure ->
            when (failure) {
                is QueryItemFailure.Refinement,
                is QueryItemFailure.ExactReference -> QueryLimitation.REFINEMENT_INCOMPLETE
                is QueryItemFailure.Visibility,
                is QueryItemFailure.PredicateUnproven -> QueryLimitation.VISIBILITY_INCOMPLETE
                is QueryItemFailure.Source -> QueryLimitation.SOURCE_INCOMPLETE
                is QueryItemFailure.Facts -> QueryLimitation.FACTS_INCOMPLETE
                is QueryItemFailure.CallAbsence,
                is QueryItemFailure.Relation -> QueryLimitation.RELATION_INCOMPLETE
                is QueryItemFailure.Walk -> QueryLimitation.TRAVERSAL_INCOMPLETE
            }
        }
    val omissions = if (result.omissions.isEmpty()) emptyList() else listOf(QueryLimitation.RELATION_INCOMPLETE)
    val walks =
        if (result.walkObservations.hasUnresolvedWalkEvidence()) listOf(QueryLimitation.TRAVERSAL_INCOMPLETE)
        else emptyList()
    val impacts =
        if (result is QueryRetainedResult.ValuePaths)
            when (result.rows.accountingStatus) {
                QueryValuePathAccountingStatus.Conserved -> emptyList()
                QueryValuePathAccountingStatus.EvidenceOnly,
                is QueryValuePathAccountingStatus.Unresolved -> listOf(QueryLimitation.IMPACT_COVERAGE_UNPROVEN)
                is QueryValuePathAccountingStatus.SelectedSubset -> listOf(QueryLimitation.ROW_SELECTION_INCOMPLETE)
            }
        else emptyList()
    return inherited + failures + omissions + walks + impacts
}

/**
 * The limitations a continuation carries. A page limit clears on the next page, and a finished investigation's row
 * selection or an unfinished impact's coverage is decided again there; every upstream limitation stays.
 */
internal fun QueryExecutionState.checkpointLimitations(
    plan: AdmittedQueryPlan,
    impactRows: () -> QueryImpactRowsState,
): Set<QueryLimitation> =
    limitations.filterTo(linkedSetOf()) {
        it !in pageLimits &&
            !(plan.preservesOriginalInvestigation() && it == QueryLimitation.ROW_SELECTION_INCOMPLETE) &&
            !(plan is AdmittedQueryPlan.Impact &&
                it == QueryLimitation.IMPACT_COVERAGE_UNPROVEN &&
                impactRows() == QueryImpactRowsState.Pending)
    } + upstreamLimitations
