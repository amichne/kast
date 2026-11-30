package io.github.amichne.kast.relation.contract

/**
 * Canonical position of each closed relation meaning. Fact fingerprints and fact sorting encode this position, so an
 * existing meaning never moves; a new meaning takes the next position at the end.
 */
private enum class RelationMeaningOrder {
    REFERENCES,
    CALLERS,
    CALLEES,
    IMPLEMENTATIONS,
    INHERITORS,
    OVERRIDES,
    TYPE_USES,
    SUPERS,
}

internal fun RelationMeaning.canonicalOrder(): Int =
    when (this) {
        RelationMeaning.References -> RelationMeaningOrder.REFERENCES
        RelationMeaning.Callers -> RelationMeaningOrder.CALLERS
        RelationMeaning.Callees -> RelationMeaningOrder.CALLEES
        RelationMeaning.Implementations -> RelationMeaningOrder.IMPLEMENTATIONS
        RelationMeaning.Inheritors -> RelationMeaningOrder.INHERITORS
        RelationMeaning.Overrides -> RelationMeaningOrder.OVERRIDES
        RelationMeaning.TypeUses -> RelationMeaningOrder.TYPE_USES
        RelationMeaning.Supers -> RelationMeaningOrder.SUPERS
    }.ordinal
