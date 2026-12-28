package io.github.amichne.kast.query.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationAnnotationResolution
import io.github.amichne.kast.symbol.contract.DeclarationAnnotations
import io.github.amichne.kast.symbol.contract.DeclarationClassName
import io.github.amichne.kast.symbol.contract.DeclarationFacts
import io.github.amichne.kast.symbol.contract.DeclarationMatch
import io.github.amichne.kast.symbol.contract.DeclarationModality
import io.github.amichne.kast.symbol.contract.DeclarationModalityFact
import io.github.amichne.kast.symbol.contract.DeclarationModifier
import io.github.amichne.kast.symbol.contract.DeclarationParameterListPattern
import io.github.amichne.kast.symbol.contract.DeclarationReceiver
import io.github.amichne.kast.symbol.contract.DeclarationType
import io.github.amichne.kast.symbol.contract.DeclarationTypes

/** A non-empty set of alternatives. A declaration that has one of them matches. */
class QueryAlternatives<Value : Enum<Value>> private constructor(val values: List<Value>) {
    companion object {
        fun <Value : Enum<Value>> from(raw: Set<Value>): Refinement<QueryAlternatives<Value>, QueryCollectionFailure> =
            if (raw.isEmpty()) Refinement.Rejected(QueryCollectionFailure.EMPTY)
            else Refinement.Refined(QueryAlternatives(raw.sortedBy { it.ordinal }))
    }

    override fun equals(other: Any?): Boolean = other is QueryAlternatives<*> && values == other.values

    override fun hashCode(): Int = values.hashCode()

    override fun toString(): String = values.toString()
}

/** The type of a property is its [RETURN] type. */
enum class QueryTypePosition {
    RECEIVER,
    PARAMETER,
    RETURN,
}

/** A part that a declaration can have none of. */
enum class QueryAbsentFact {
    ANNOTATION,

    /** No [DeclarationModifier]. Another keyword, such as `lateinit` or a visibility, does not count. */
    MODIFIER,
    RECEIVER,
    CONTEXT_PARAMETER,
}

/** The compiler evaluates each of these predicates; source text never decides one. */
sealed interface QueryFactPredicate : QueryPredicate {
    data class Annotation(val name: DeclarationClassName) : QueryFactPredicate

    data class Modifier(val values: QueryAlternatives<DeclarationModifier>) : QueryFactPredicate

    data class Modality(val values: QueryAlternatives<DeclarationModality>) : QueryFactPredicate

    /** Selects on the class alone. The type arguments and the null mark of the declared type do not count. */
    data class TypeClass(val position: QueryTypePosition, val name: DeclarationClassName) : QueryFactPredicate

    /** Compares the whole parameter list. Overloads that differ only outside the list all match. */
    data class Parameters(val list: DeclarationParameterListPattern) : QueryFactPredicate

    /** The declaration has none of the part. A class has no receiver and no context parameter. */
    data class Without(val fact: QueryAbsentFact) : QueryFactPredicate
}

/** Why a declaration neither matches nor differs. */
enum class QueryFactGap {
    ANNOTATION_UNRESOLVED,
    TYPE_UNRESOLVED,

    /** The type parameters of the function are too similar to compare each possible pairing with the text. */
    TYPE_PARAMETERS_UNDECIDED,
    MODALITY_PLUGIN_NOT_APPLIED,
}

sealed interface QueryFactEvaluation {
    data object Matches : QueryFactEvaluation

    data object Differs : QueryFactEvaluation

    data class Unproven(val gap: QueryFactGap) : QueryFactEvaluation
}

fun QueryFactPredicate.evaluate(facts: DeclarationFacts): QueryFactEvaluation =
    when (this) {
        is QueryFactPredicate.Annotation -> evaluateAnnotation(facts)
        is QueryFactPredicate.Modifier -> evaluation(values.values.any { it in facts.modifiers })
        is QueryFactPredicate.Modality ->
            when (val modality = facts.modality) {
                is DeclarationModalityFact.Effective -> evaluation(modality.modality in values.values)
                DeclarationModalityFact.PluginNotApplied ->
                    QueryFactEvaluation.Unproven(QueryFactGap.MODALITY_PLUGIN_NOT_APPLIED)
            }
        is QueryFactPredicate.TypeClass ->
            facts.types
                .at(position)
                .fold(DeclarationMatch.DIFFERS) { match, type -> match.or(type.names(name)) }
                .evaluation()
        is QueryFactPredicate.Parameters ->
            when (val types = facts.types) {
                DeclarationTypes.NotCallable,
                is DeclarationTypes.Variable -> QueryFactEvaluation.Differs
                is DeclarationTypes.Function -> list.matches(types).evaluation()
            }
        is QueryFactPredicate.Without ->
            when (fact) {
                QueryAbsentFact.ANNOTATION -> facts.annotations.evaluateNone()
                QueryAbsentFact.MODIFIER -> evaluation(facts.modifiers.isEmpty())
                QueryAbsentFact.RECEIVER -> evaluation(facts.types.at(QueryTypePosition.RECEIVER).isEmpty())
                QueryAbsentFact.CONTEXT_PARAMETER -> evaluation(facts.types.context().isEmpty())
            }
    }

/** An annotation that did not resolve is still an annotation, so it proves that the declaration has one. */
private fun DeclarationAnnotations.evaluateNone(): QueryFactEvaluation =
    evaluation(names.isEmpty() && resolution == DeclarationAnnotationResolution.COMPLETE)

private fun DeclarationTypes.context(): List<DeclarationType> =
    when (this) {
        DeclarationTypes.NotCallable -> emptyList()
        is DeclarationTypes.Variable -> context
        is DeclarationTypes.Function -> context
    }

/** A name that resolved proves the match, whatever happened to the other annotations. */
private fun QueryFactPredicate.Annotation.evaluateAnnotation(facts: DeclarationFacts): QueryFactEvaluation =
    if (name in facts.annotations.names) QueryFactEvaluation.Matches
    else
        when (facts.annotations.resolution) {
            DeclarationAnnotationResolution.COMPLETE -> QueryFactEvaluation.Differs
            DeclarationAnnotationResolution.INCOMPLETE ->
                QueryFactEvaluation.Unproven(QueryFactGap.ANNOTATION_UNRESOLVED)
        }

private fun evaluation(matches: Boolean): QueryFactEvaluation = DeclarationMatch.of(matches).evaluation()

private fun DeclarationMatch.evaluation(): QueryFactEvaluation =
    when (this) {
        DeclarationMatch.MATCHES -> QueryFactEvaluation.Matches
        DeclarationMatch.DIFFERS -> QueryFactEvaluation.Differs
        DeclarationMatch.UNPROVEN -> QueryFactEvaluation.Unproven(QueryFactGap.TYPE_UNRESOLVED)
        DeclarationMatch.UNDECIDED -> QueryFactEvaluation.Unproven(QueryFactGap.TYPE_PARAMETERS_UNDECIDED)
    }

private fun DeclarationTypes.at(position: QueryTypePosition): List<DeclarationType> =
    when (this) {
        DeclarationTypes.NotCallable -> emptyList()
        is DeclarationTypes.Variable ->
            when (position) {
                QueryTypePosition.RECEIVER -> receiver.types()
                QueryTypePosition.PARAMETER -> emptyList()
                QueryTypePosition.RETURN -> listOf(type)
            }
        is DeclarationTypes.Function ->
            when (position) {
                QueryTypePosition.RECEIVER -> receiver.types()
                QueryTypePosition.PARAMETER -> parameters.map { it.type }
                QueryTypePosition.RETURN -> listOf(result)
            }
    }

private fun DeclarationReceiver.types(): List<DeclarationType> =
    when (this) {
        DeclarationReceiver.Absent -> emptyList()
        is DeclarationReceiver.Present -> listOf(type)
    }

private fun DeclarationType.names(name: DeclarationClassName): DeclarationMatch =
    when (this) {
        is DeclarationType.OfClass -> DeclarationMatch.of(this.name == name)
        is DeclarationType.Between -> lower.names(name).or(upper.names(name))
        is DeclarationType.OfTypeParameter,
        DeclarationType.Dynamic,
        DeclarationType.Unnamed -> DeclarationMatch.DIFFERS
        DeclarationType.Unresolved -> DeclarationMatch.UNPROVEN
    }
