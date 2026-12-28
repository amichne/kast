package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.QueryAbsentFactDocument
import io.github.amichne.kast.protocol.contract.QueryModalityDocument
import io.github.amichne.kast.protocol.contract.QueryModifierDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateDocument
import io.github.amichne.kast.protocol.contract.QueryTypePositionDocument
import io.github.amichne.kast.query.contract.QueryAbsentFact
import io.github.amichne.kast.query.contract.QueryAlternatives
import io.github.amichne.kast.query.contract.QueryFactPredicate
import io.github.amichne.kast.query.contract.QueryTypePosition
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationModality
import io.github.amichne.kast.symbol.contract.DeclarationModifier
import io.github.amichne.kast.symbol.contract.DeclarationParameterListPattern

internal fun QueryPredicateDocument.Annotation.admit(): Refinement<QueryFactPredicate, FactPredicateFailure> =
    when (val parsed = DeclarationClassName.parse(name.value)) {
        is Refinement.Refined -> Refinement.Refined(QueryFactPredicate.Annotation(parsed.value))
        is Refinement.Rejected -> Refinement.Rejected(FactPredicateFailure.CLASS_NAME)
    }

internal fun QueryPredicateDocument.DeclaredType.admit(): Refinement<QueryFactPredicate, FactPredicateFailure> =
    when (val parsed = DeclarationClassName.parse(name.value)) {
        is Refinement.Refined -> Refinement.Refined(QueryFactPredicate.TypeClass(position.domain(), parsed.value))
        is Refinement.Rejected -> Refinement.Rejected(FactPredicateFailure.CLASS_NAME)
    }

internal fun QueryPredicateDocument.Parameters.admit(): Refinement<QueryFactPredicate, FactPredicateFailure> =
    when (val parsed = DeclarationParameterListPattern.parse(list.value)) {
        is Refinement.Refined -> Refinement.Refined(QueryFactPredicate.Parameters(parsed.value))
        is Refinement.Rejected -> Refinement.Rejected(FactPredicateFailure.PARAMETER_LIST)
    }

internal fun QueryPredicateDocument.Modifier.admit(): Refinement<QueryFactPredicate, FactPredicateFailure> =
    when (val selected = values.alternatives { it.domain() }) {
        is Refinement.Refined -> Refinement.Refined(QueryFactPredicate.Modifier(selected.value))
        is Refinement.Rejected -> selected
    }

internal fun QueryPredicateDocument.Modality.admit(): Refinement<QueryFactPredicate, FactPredicateFailure> =
    when (val selected = values.alternatives { it.domain() }) {
        is Refinement.Refined -> Refinement.Refined(QueryFactPredicate.Modality(selected.value))
        is Refinement.Rejected -> selected
    }

private fun <Document, Value : Enum<Value>> BoundedProtocolList<Document>.alternatives(
    domain: (Document) -> Value
): Refinement<QueryAlternatives<Value>, FactPredicateFailure> =
    when (val selected = QueryAlternatives.from(values.mapTo(linkedSetOf(), domain))) {
        is Refinement.Refined -> selected
        is Refinement.Rejected -> Refinement.Rejected(FactPredicateFailure.EMPTY_ALTERNATIVES)
    }

internal fun QueryAbsentFactDocument.domain(): QueryAbsentFact =
    when (this) {
        QueryAbsentFactDocument.ANNOTATION -> QueryAbsentFact.ANNOTATION
        QueryAbsentFactDocument.MODIFIER -> QueryAbsentFact.MODIFIER
        QueryAbsentFactDocument.RECEIVER -> QueryAbsentFact.RECEIVER
        QueryAbsentFactDocument.CONTEXT_PARAMETER -> QueryAbsentFact.CONTEXT_PARAMETER
    }

private fun QueryTypePositionDocument.domain(): QueryTypePosition =
    when (this) {
        QueryTypePositionDocument.RECEIVER -> QueryTypePosition.RECEIVER
        QueryTypePositionDocument.PARAMETER -> QueryTypePosition.PARAMETER
        QueryTypePositionDocument.RETURN -> QueryTypePosition.RETURN
    }

private fun QueryModalityDocument.domain(): DeclarationModality =
    when (this) {
        QueryModalityDocument.ABSTRACT -> DeclarationModality.ABSTRACT
        QueryModalityDocument.FINAL -> DeclarationModality.FINAL
        QueryModalityDocument.OPEN -> DeclarationModality.OPEN
        QueryModalityDocument.SEALED -> DeclarationModality.SEALED
    }

private fun QueryModifierDocument.domain(): DeclarationModifier =
    when (this) {
        QueryModifierDocument.ABSTRACT -> DeclarationModifier.ABSTRACT
        QueryModifierDocument.ACTUAL -> DeclarationModifier.ACTUAL
        QueryModifierDocument.CONST -> DeclarationModifier.CONST
        QueryModifierDocument.DATA -> DeclarationModifier.DATA
        QueryModifierDocument.EXPECT -> DeclarationModifier.EXPECT
        QueryModifierDocument.EXTERNAL -> DeclarationModifier.EXTERNAL
        QueryModifierDocument.INFIX -> DeclarationModifier.INFIX
        QueryModifierDocument.INLINE -> DeclarationModifier.INLINE
        QueryModifierDocument.OPEN -> DeclarationModifier.OPEN
        QueryModifierDocument.OPERATOR -> DeclarationModifier.OPERATOR
        QueryModifierDocument.OVERRIDE -> DeclarationModifier.OVERRIDE
        QueryModifierDocument.SEALED -> DeclarationModifier.SEALED
        QueryModifierDocument.SUSPEND -> DeclarationModifier.SUSPEND
        QueryModifierDocument.VALUE -> DeclarationModifier.VALUE
    }
