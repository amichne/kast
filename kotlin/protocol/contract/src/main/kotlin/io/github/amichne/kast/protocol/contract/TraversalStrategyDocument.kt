package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Surviving query walk exploration strategy. */
@Serializable
sealed interface TraversalStrategyDocument {
    @Serializable @SerialName("BREADTH_FIRST") data object BreadthFirst : TraversalStrategyDocument

    @Serializable
    @SerialName("BOUNDED_FAN_OUT")
    data class BoundedFanOut(@SerialName("maximum_edges_per_node") val maximumEdgesPerNode: ProtocolCount) :
        TraversalStrategyDocument
}
