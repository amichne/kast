package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList

/** Only schema-bounded cardinalities and unchanged refined text reach this extraction. */
internal fun <T> proven(value: Refinement<T, *>): T =
    when (value) {
        is Refinement.Refined -> value.value
        is Refinement.Rejected -> error("A schema-admitted tool value violated its canonical bound")
    }

internal fun <T> bounded(values: List<T>): BoundedProtocolList<T> = proven(BoundedProtocolList.create(values))
