package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange

/**
 * What one caller occurrence proves about the value that its invocation of the subject produces. Only caller facts
 * examine invocations, so every other relation meaning carries [Unassessed].
 */
sealed interface RelationProducer {
    /** The relation meaning does not examine invocations. */
    data object Unassessed : RelationProducer

    /** The occurrence names the subject without invoking it to produce a value, as a callable reference does. */
    data object NotInvocation : RelationProducer

    /**
     * The invocation whose exact source range is [invocation] produces a value that a producer seed can select.
     * [constructor] is the constructor that K2 selected when the subject is a class.
     */
    data class Seedable(val invocation: ExactDeclarationTextRange, val constructor: RelationEndpoint?) :
        RelationProducer

    /** The occurrence invokes the subject and produces a value, but no producer seed can select it. */
    data class Unseedable(val reason: RelationProducerUnseedable) : RelationProducer
}

/** Why a value-producing invocation of the subject has no producer seed. */
enum class RelationProducerUnseedable {
    /** Operator or other convention syntax invokes the subject; producer seeds select call expressions. */
    CONVENTION_CALL,

    /** The invocation is in Java source; producer seeds select calls in Kotlin source. */
    JAVA_CALL_SITE,

    /** The invocation creates an instance through a constructor that has no source declaration to select. */
    CONSTRUCTOR_UNAVAILABLE,
}

/** Only a caller fact examines invocations, and a seed range must lie inside its caller and around its occurrence. */
internal fun RelationProducer.admittedBy(
    request: RelationRequest,
    source: RelationEndpoint,
    target: RelationEndpoint,
    occurrence: RelationOccurrence,
): Boolean =
    when (this) {
        RelationProducer.Unassessed -> true
        RelationProducer.NotInvocation,
        is RelationProducer.Unseedable -> request.meaning == RelationMeaning.Callers
        is RelationProducer.Seedable ->
            invocation.isCallerInvocation(request, source, occurrence) &&
                (constructor == null || constructor.isConstructorOf(target))
    }

private fun RelationEndpoint.isConstructorOf(target: RelationEndpoint): Boolean {
    if (target.kind != CompilerSymbolKind.CLASSLIKE || kind != CompilerSymbolKind.CONSTRUCTOR) return false
    return lease == target.lease && file == target.file && target.range.containsValueRange(range)
}

private fun ExactDeclarationTextRange.isCallerInvocation(
    request: RelationRequest,
    source: RelationEndpoint,
    occurrence: RelationOccurrence,
): Boolean {
    if (request.meaning != RelationMeaning.Callers || occurrence.file != source.file) return false
    return source.range.containsValueRange(this) && containsValueRange(occurrence.range)
}
