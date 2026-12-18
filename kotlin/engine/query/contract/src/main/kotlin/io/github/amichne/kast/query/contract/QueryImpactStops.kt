package io.github.amichne.kast.query.contract

import io.github.amichne.kast.relation.contract.BoundaryUnresolvedReason
import io.github.amichne.kast.relation.contract.ValueFlowRejection
import io.github.amichne.kast.relation.contract.ValueFlowStepFailure
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import java.util.Collections

enum class QueryImpactExecutionStopKind {
    CYCLE,
    CHECKPOINT_CAPACITY,
}

/** Why one unresolved path stops: its terminal and the closed cause it names, without the site where it stops. */
sealed interface QueryImpactStopCause {
    data class Flow(val cause: ValueFlowUnsupportedCause) : QueryImpactStopCause

    data class NativeRead(val cause: ValueFlowRejection) : QueryImpactStopCause

    data class ContractRead(val cause: ValueFlowStepFailure) : QueryImpactStopCause

    data class Execution(val kind: QueryImpactExecutionStopKind) : QueryImpactStopCause

    data class Boundary(val reason: BoundaryUnresolvedReason) : QueryImpactStopCause

    data class PeerContinuation(val reason: QueryImpactPeerContinuationReason) : QueryImpactStopCause
}

/** One distinct stop cause and the number of the original paths that stop with it; [count] is at least one. */
class QueryImpactStopCount internal constructor(val cause: QueryImpactStopCause, val count: Int) {
    override fun equals(other: Any?): Boolean =
        other is QueryImpactStopCount && cause == other.cause && count == other.count

    override fun hashCode(): Int = 31 * cause.hashCode() + count

    override fun toString(): String = "QueryImpactStopCount($cause, $count)"
}

/** The cause of an unresolved terminal. Every other terminal ends the path without a stop. */
fun QueryImpactTerminal.stopCause(): QueryImpactStopCause? =
    when (this) {
        is QueryImpactTerminal.Unresolved.Flow -> QueryImpactStopCause.Flow(obligation.cause)
        is QueryImpactTerminal.Unresolved.ReadRejected ->
            when (val rejected = rejection) {
                is QueryImpactReadRejection.Native -> QueryImpactStopCause.NativeRead(rejected.cause)
                is QueryImpactReadRejection.Contract -> QueryImpactStopCause.ContractRead(rejected.cause)
            }
        is QueryImpactTerminal.Unresolved.ExecutionStop ->
            QueryImpactStopCause.Execution(
                when (stop) {
                    is QueryImpactExecutionStop.Cycle -> QueryImpactExecutionStopKind.CYCLE
                    is QueryImpactExecutionStop.CheckpointCapacity -> QueryImpactExecutionStopKind.CHECKPOINT_CAPACITY
                }
            )
        is QueryImpactTerminal.Unresolved.Boundary -> QueryImpactStopCause.Boundary(boundary.reason)
        is QueryImpactTerminal.Unresolved.PeerContinuation -> QueryImpactStopCause.PeerContinuation(reason)
        is QueryImpactTerminal.Consumer,
        is QueryImpactTerminal.ModeledTerminal,
        is QueryImpactTerminal.SupportedDomainEnd,
        is QueryImpactTerminal.ExplicitScopeExclusion -> null
    }

/** Each distinct stop cause of [paths] once, in the order a path first names it, with the paths that stop there. */
internal fun impactStops(paths: List<QueryImpactPath>): List<QueryImpactStopCount> =
    Collections.unmodifiableList(
        paths
            .mapNotNull { it.terminal.stopCause() }
            .groupingBy { it }
            .eachCount()
            .map { (cause, count) -> QueryImpactStopCount(cause, count) }
    )
