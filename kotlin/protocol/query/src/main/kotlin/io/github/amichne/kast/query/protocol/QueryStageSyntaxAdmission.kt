package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QueryWalkDispatchDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.TraversalStrategyDocument
import io.github.amichne.kast.query.contract.QueryFactPredicate
import io.github.amichne.kast.query.contract.QueryOutputSyntax
import io.github.amichne.kast.query.contract.QueryPredicate
import io.github.amichne.kast.query.contract.QueryPrimitiveField
import io.github.amichne.kast.query.contract.QueryPrimitiveOperator
import io.github.amichne.kast.query.contract.QueryPrimitiveValue
import io.github.amichne.kast.query.contract.QueryStepSyntax
import io.github.amichne.kast.query.contract.QuerySymbolField
import io.github.amichne.kast.query.contract.QuerySymbolFields
import io.github.amichne.kast.query.contract.QueryVisibilitySelection
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.source.contract.DeclarationVisibility
import io.github.amichne.kast.traversal.contract.TraversalDepthLimit
import io.github.amichne.kast.traversal.contract.TraversalDispatch
import io.github.amichne.kast.traversal.contract.TraversalStrategy

internal fun QueryStepDocument.syntax(): QueryStepSyntax? =
    when (this) {
        is QueryStepDocument.Trace ->
            QueryStepSyntax.Trace(expansionScope.stageBoundary().refinedOrNull() ?: return null)
        is QueryStepDocument.Related ->
            QueryStepSyntax.Related(relation.meaning(), expansionScope.stageBoundary().refinedOrNull() ?: return null)
        is QueryStepDocument.Walk -> walkSyntax()
        QueryStepDocument.Distinct -> QueryStepSyntax.Distinct
        is QueryStepDocument.Concat,
        is QueryStepDocument.ProjectBinding,
        is QueryStepDocument.Join,
        is QueryStepDocument.Intersect,
        is QueryStepDocument.Union,
        is QueryStepDocument.Difference -> null // Inputs are admitted with the complete plan.
        is QueryStepDocument.Where ->
            when (val value = predicate) {
                is QueryPredicateDocument.Visibility -> {
                    val visibilities =
                        value.values.values.uniqueValues()?.mapTo(linkedSetOf()) {
                            DeclarationVisibility.valueOf(it.name)
                        } ?: return null
                    QueryStepSyntax.Where(
                        QueryPredicate.Visibility(
                            QueryVisibilitySelection.from(visibilities).refinedOrNull() ?: return null
                        )
                    )
                }
                is QueryPredicateDocument.Primitive ->
                    QueryStepSyntax.Where(
                        QueryPredicate.Primitive(
                            QueryPrimitiveField.valueOf(value.field.name),
                            QueryPrimitiveOperator.valueOf(value.operator.name),
                            QueryPrimitiveValue.parse(value.value.value).refinedOrNull() ?: return null,
                        )
                    )
                is QueryPredicateDocument.Annotation -> value.admit().refinedOrNull()?.let(QueryStepSyntax::Where)
                is QueryPredicateDocument.Modifier -> value.admit().refinedOrNull()?.let(QueryStepSyntax::Where)
                is QueryPredicateDocument.Modality -> value.admit().refinedOrNull()?.let(QueryStepSyntax::Where)
                is QueryPredicateDocument.DeclaredType -> value.admit().refinedOrNull()?.let(QueryStepSyntax::Where)
                is QueryPredicateDocument.Parameters -> value.admit().refinedOrNull()?.let(QueryStepSyntax::Where)
                is QueryPredicateDocument.None -> QueryStepSyntax.Where(QueryFactPredicate.Without(value.fact.domain()))
                is QueryPredicateDocument.NotCalledIn ->
                    value.expansionScope.stageBoundary().refinedOrNull()?.let {
                        QueryStepSyntax.Where(QueryPredicate.NotCalledIn(it))
                    }
            }
    }

private fun QueryStepDocument.Walk.walkSyntax(): QueryStepSyntax.Walk? =
    QueryStepSyntax.Walk(
        relation.meaning(),
        when (val selected = extent) {
            io.github.amichne.kast.protocol.contract.TraversalExtentDocument.Exhaustive ->
                io.github.amichne.kast.traversal.contract.TraversalExtent.Exhaustive
            is io.github.amichne.kast.protocol.contract.TraversalExtentDocument.ThroughDepth ->
                io.github.amichne.kast.traversal.contract.TraversalExtent.ThroughDepth(
                    TraversalDepthLimit.parse(selected.maximumDepth.value).refinedOrNull() ?: return null
                )
        },
        when (val selected = strategy) {
            TraversalStrategyDocument.BreadthFirst -> TraversalStrategy.BreadthFirst
            is TraversalStrategyDocument.BoundedFanOut ->
                TraversalStrategy.BoundedFanOut(
                    io.github.amichne.kast.kernel.ResultLimit.parse(selected.maximumEdgesPerNode.value).refinedOrNull()
                        ?: return null
                )
        },
        expansionScope.stageBoundary().refinedOrNull() ?: return null,
        when (dispatch) {
            QueryWalkDispatchDocument.DECLARED -> TraversalDispatch.DECLARED
            QueryWalkDispatchDocument.THROUGH_SUPERS ->
                if (relation == RelationKindDocument.CALLERS) TraversalDispatch.THROUGH_SUPERS else return null
        },
    )

internal fun QueryOutputDocument.syntax(): QueryOutputSyntax? =
    when (this) {
        is QueryOutputDocument.Symbols -> {
            val selected =
                fields.values.uniqueValues()?.mapTo(linkedSetOf()) { QuerySymbolField.valueOf(it.name) } ?: return null
            QueryOutputSyntax.Symbols(QuerySymbolFields.from(selected).refinedOrNull() ?: return null)
        }
        QueryOutputDocument.Occurrences -> QueryOutputSyntax.Occurrences
        QueryOutputDocument.TraversalRecords -> QueryOutputSyntax.TraversalRecords
        QueryOutputDocument.BindingRows -> QueryOutputSyntax.BindingRows
        QueryOutputDocument.ValuePaths -> QueryOutputSyntax.ValuePaths
        is QueryOutputDocument.ImpactWitness -> QueryOutputSyntax.ImpactWitness(section.witnessSection())
    }

private fun RelationKindDocument.meaning(): RelationMeaning =
    when (this) {
        RelationKindDocument.REFERENCES -> RelationMeaning.References
        RelationKindDocument.CALLERS -> RelationMeaning.Callers
        RelationKindDocument.CALLEES -> RelationMeaning.Callees
        RelationKindDocument.IMPLEMENTATIONS -> RelationMeaning.Implementations
        RelationKindDocument.INHERITORS -> RelationMeaning.Inheritors
        RelationKindDocument.OVERRIDES -> RelationMeaning.Overrides
        RelationKindDocument.SUPERS -> RelationMeaning.Supers
        RelationKindDocument.TYPE_USES -> RelationMeaning.TypeUses
    }

private fun <Value> List<Value>.uniqueValues(): List<Value>? = takeIf { it.distinct().size == it.size }

private fun <Value, Failure> Refinement<Value, Failure>.refinedOrNull(): Value? =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> null
    }
