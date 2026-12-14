package io.github.amichne.kast.traversal.contract

import io.github.amichne.kast.relation.contract.RelationMeaning

/**
 * Which declarations a CALLERS walk asks for at each node. [DECLARED] asks only for calls that bind to the node.
 * [THROUGH_SUPERS] also expands the node's supers, so a call that binds to an overridden declaration joins the walk as
 * one more hop. A call through a super can dispatch to another override, so each such row keeps its supers hop.
 */
enum class TraversalDispatch {
    DECLARED,
    THROUGH_SUPERS,
}

/** The relation meanings that one node of a walk with this dispatch expands, in a fixed order. */
internal fun TraversalDispatch.expansionMeanings(meaning: RelationMeaning): List<RelationMeaning> =
    when (this) {
        TraversalDispatch.DECLARED -> listOf(meaning)
        TraversalDispatch.THROUGH_SUPERS -> listOf(meaning, RelationMeaning.Supers)
    }
