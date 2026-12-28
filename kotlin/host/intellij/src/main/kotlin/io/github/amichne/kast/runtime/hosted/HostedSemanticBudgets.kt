package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.AdmittedExecutionBudget
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryBudget
import io.github.amichne.kast.query.contract.QueryByteLimit
import io.github.amichne.kast.query.protocol.SourceProtocolBudget
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationByteLimit
import io.github.amichne.kast.relation.contract.RunnerControlledRelationBudget
import io.github.amichne.kast.source.contract.SourceTextByteLimit
import io.github.amichne.kast.traversal.contract.TraversalBudget
import io.github.amichne.kast.traversal.contract.TraversalByteLimit
import io.github.amichne.kast.traversal.contract.TraversalDepthLimit
import io.github.amichne.kast.traversal.contract.TraversalExtent
import io.github.amichne.kast.traversal.contract.TraversalFrontierLimit

/** Budgets are projected only from an admitted, immutable policy. */
internal class HostedSemanticBudgets(
    limits: ReadLimits,
    grant: AdmittedExecutionBudget,
) {
    val hostedQueryBudget =
        QueryBudget(
            resources = grant.resources,
            returnedBytes = fixed(QueryByteLimit.parse(grant.returnedBytes.effective.value)),
            checkpointBytes =
                fixed(QueryByteLimit.parse(limits[ReadLimitParameter.QUERY_CHECKPOINT_BYTES].value.toLong())),
            pageResults = grant.results.effective,
        )

    val hostedRelationBudget =
        RelationBudget(
            hostedQueryBudget.resources,
            fixed(RelationByteLimit.parse(grant.returnedBytes.effective.value)),
            grant.results.effective,
        )
    val hostedSourceBudget =
        SourceProtocolBudget(
            grant.resources,
            fixed(SourceTextByteLimit.parse(grant.returnedBytes.effective.value)),
            grant.results.effective,
        )
    val hostedTraversalBudget =
        when (grant) {
            is AdmittedExecutionBudget.Bounded ->
                TraversalBudget(
                    records = grant.results.effective,
                    returnedBytes = fixed(TraversalByteLimit.parse(grant.returnedBytes.effective.value)),
                    workUnits = grant.work.effective,
                    elapsedTime = grant.elapsed.effective,
                    depth = fixed(TraversalDepthLimit.parse(limits[ReadLimitParameter.TRAVERSAL_DEPTH].value)),
                    frontier = fixed(TraversalFrontierLimit.parse(limits[ReadLimitParameter.TRAVERSAL_FRONTIER].value)),
                    oneHop = hostedRelationBudget,
                )
            is AdmittedExecutionBudget.RunnerControlled ->
                TraversalBudget.RunnerControlled(
                    records = grant.results.effective,
                    returnedBytes = fixed(TraversalByteLimit.parse(grant.returnedBytes.effective.value)),
                    extent = TraversalExtent.Exhaustive,
                    oneHopGrant =
                        RunnerControlledRelationBudget.create(
                            hostedRelationBudget.returnedBytes,
                            grant.results.effective,
                        ),
                )
        }
}

private fun <Value> fixed(value: Refinement<Value, *>): Value =
    when (value) {
        is Refinement.Refined -> value.value
        is Refinement.Rejected -> error("Admitted hosted limit lost its positive bound")
    }
