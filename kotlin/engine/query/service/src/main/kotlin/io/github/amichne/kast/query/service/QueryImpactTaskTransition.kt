package io.github.amichne.kast.query.service

import io.github.amichne.kast.query.contract.QueryImpactExecutionFailure
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/** How one impact task leaves the query interpreter that scheduled it. */
internal sealed interface QueryImpactTaskTransition {
    data object Advanced : QueryImpactTaskTransition

    data object NotStarted : QueryImpactTaskTransition

    data object Suspended : QueryImpactTaskTransition

    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : QueryImpactTaskTransition

    data class Rejected(val failure: QueryImpactExecutionFailure) : QueryImpactTaskTransition
}
