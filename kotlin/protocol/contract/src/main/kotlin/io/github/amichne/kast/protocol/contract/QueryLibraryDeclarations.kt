package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

/**
 * The qualified names of the callees and supers that a source answer leaves out because a library declares them.
 * [total] counts the names; [listed] holds the first [LIMIT] of them in name order.
 */
@Serializable
@ConsistentCopyVisibility
data class QueryLibraryDeclarations
private constructor(val total: ProtocolOffset, val listed: BoundedProtocolList<ProtocolText>) {
    init {
        require(listed.values.size == minOf(total.value, LIMIT)) {
            "Library names list a different part of their total"
        }
    }

    companion object {
        const val LIMIT = 10

        val None: QueryLibraryDeclarations = of(emptyList())

        fun of(names: List<ProtocolText>): QueryLibraryDeclarations {
            val ordered = names.distinct().sortedBy { it.value }
            return QueryLibraryDeclarations(
                required(ProtocolOffset.parse(ordered.size)),
                required(BoundedProtocolList.create(ordered.take(LIMIT))),
            )
        }
    }
}

private fun <Value> required(value: Refinement<Value, *>): Value =
    when (value) {
        is Refinement.Refined -> value.value
        is Refinement.Rejected -> error("Library names lost their protocol proof: ${value.failure}")
    }
