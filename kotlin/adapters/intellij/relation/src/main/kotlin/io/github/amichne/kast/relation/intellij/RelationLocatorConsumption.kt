package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationProviderLocator
import io.github.amichne.kast.relation.contract.RelationProviderState

/** Whether the read goes on after one locator. */
internal sealed interface RelationLocatorConsumption {
    data class Continue(val state: RelationProviderState) : RelationLocatorConsumption

    data object Halted : RelationLocatorConsumption
}

internal fun consumeRelationLocator(
    retained: RelationProviderState,
    locator: RelationProviderLocator,
    collector: IntellijRelationCollector,
    confirm: (RelationProviderState, RelationProviderLocator) -> Boolean,
): RelationLocatorConsumption {
    val continued = confirm(retained, locator)
    val next =
        if (collector.providerItemConsumed) {
            val consumed = retained.consume(collector.providerConsumption)
            if (!collector.retainProviderState(consumed)) return RelationLocatorConsumption.Halted
            consumed
        } else retained
    return if (continued) RelationLocatorConsumption.Continue(next) else RelationLocatorConsumption.Halted
}
