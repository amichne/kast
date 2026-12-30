package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.protocol.contract.QueryAbsentFactDocument
import io.github.amichne.kast.protocol.contract.QueryModalityDocument
import io.github.amichne.kast.protocol.contract.QueryModifierDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateDocument
import io.github.amichne.kast.protocol.contract.QueryPrimitiveFieldDocument
import io.github.amichne.kast.protocol.contract.QueryPrimitiveOperatorDocument
import io.github.amichne.kast.protocol.contract.QueryTypePositionDocument
import io.github.amichne.kast.protocol.contract.QueryVisibilityDocument

/** Closed public predicates lower to their canonical predicate; name and type text is admitted by the query. */
internal fun PublicToolPredicate.lower(): QueryPredicateDocument =
    when (this) {
        is PublicToolVisibilityPredicate -> QueryPredicateDocument.Visibility(bounded(values.values.map { it.lower() }))
        is PublicToolPrimitivePredicate -> QueryPredicateDocument.Primitive(field.lower(), operator.lower(), value)
        is PublicToolAnnotationPredicate -> QueryPredicateDocument.Annotation(className)
        is PublicToolModifierPredicate -> QueryPredicateDocument.Modifier(bounded(values.values.map { it.lower() }))
        is PublicToolModalityPredicate -> QueryPredicateDocument.Modality(bounded(values.values.map { it.lower() }))
        is PublicToolDeclaredTypePredicate -> QueryPredicateDocument.DeclaredType(position.lower(), className)
        is PublicToolParametersPredicate -> QueryPredicateDocument.Parameters(list)
        is PublicToolNonePredicate -> QueryPredicateDocument.None(fact.lower())
        is PublicToolNotCalledInPredicate -> QueryPredicateDocument.NotCalledIn(expansionScope.lowerExpansionScope())
    }

private fun PublicToolValues.lower(): QueryVisibilityDocument =
    when (this) {
        PublicToolValues.PUBLIC -> QueryVisibilityDocument.PUBLIC
        PublicToolValues.PROTECTED -> QueryVisibilityDocument.PROTECTED
        PublicToolValues.INTERNAL -> QueryVisibilityDocument.INTERNAL
        PublicToolValues.PRIVATE -> QueryVisibilityDocument.PRIVATE
        PublicToolValues.LOCAL -> QueryVisibilityDocument.LOCAL
    }

private fun PublicToolField.lower(): QueryPrimitiveFieldDocument =
    when (this) {
        PublicToolField.NAME -> QueryPrimitiveFieldDocument.NAME
        PublicToolField.KIND -> QueryPrimitiveFieldDocument.KIND
        PublicToolField.FILE -> QueryPrimitiveFieldDocument.FILE
    }

private fun PublicToolOperator.lower(): QueryPrimitiveOperatorDocument =
    when (this) {
        PublicToolOperator.EQUALS -> QueryPrimitiveOperatorDocument.EQUALS
        PublicToolOperator.NOT_EQUALS -> QueryPrimitiveOperatorDocument.NOT_EQUALS
        PublicToolOperator.STARTS_WITH -> QueryPrimitiveOperatorDocument.STARTS_WITH
        PublicToolOperator.ENDS_WITH -> QueryPrimitiveOperatorDocument.ENDS_WITH
    }

private fun PublicToolModifier.lower(): QueryModifierDocument =
    when (this) {
        PublicToolModifier.ABSTRACT -> QueryModifierDocument.ABSTRACT
        PublicToolModifier.ACTUAL -> QueryModifierDocument.ACTUAL
        PublicToolModifier.CONST -> QueryModifierDocument.CONST
        PublicToolModifier.DATA -> QueryModifierDocument.DATA
        PublicToolModifier.EXPECT -> QueryModifierDocument.EXPECT
        PublicToolModifier.EXTERNAL -> QueryModifierDocument.EXTERNAL
        PublicToolModifier.INFIX -> QueryModifierDocument.INFIX
        PublicToolModifier.INLINE -> QueryModifierDocument.INLINE
        PublicToolModifier.OPEN -> QueryModifierDocument.OPEN
        PublicToolModifier.OPERATOR -> QueryModifierDocument.OPERATOR
        PublicToolModifier.OVERRIDE -> QueryModifierDocument.OVERRIDE
        PublicToolModifier.SEALED -> QueryModifierDocument.SEALED
        PublicToolModifier.SUSPEND -> QueryModifierDocument.SUSPEND
        PublicToolModifier.VALUE -> QueryModifierDocument.VALUE
    }

private fun PublicToolModality.lower(): QueryModalityDocument =
    when (this) {
        PublicToolModality.ABSTRACT -> QueryModalityDocument.ABSTRACT
        PublicToolModality.FINAL -> QueryModalityDocument.FINAL
        PublicToolModality.OPEN -> QueryModalityDocument.OPEN
        PublicToolModality.SEALED -> QueryModalityDocument.SEALED
    }

private fun PublicToolAbsentFact.lower(): QueryAbsentFactDocument =
    when (this) {
        PublicToolAbsentFact.ANNOTATION -> QueryAbsentFactDocument.ANNOTATION
        PublicToolAbsentFact.MODIFIER -> QueryAbsentFactDocument.MODIFIER
        PublicToolAbsentFact.RECEIVER -> QueryAbsentFactDocument.RECEIVER
        PublicToolAbsentFact.CONTEXT_PARAMETER -> QueryAbsentFactDocument.CONTEXT_PARAMETER
    }

private fun PublicToolTypePosition.lower(): QueryTypePositionDocument =
    when (this) {
        PublicToolTypePosition.RECEIVER -> QueryTypePositionDocument.RECEIVER
        PublicToolTypePosition.PARAMETER -> QueryTypePositionDocument.PARAMETER
        PublicToolTypePosition.RETURN -> QueryTypePositionDocument.RETURN
    }
