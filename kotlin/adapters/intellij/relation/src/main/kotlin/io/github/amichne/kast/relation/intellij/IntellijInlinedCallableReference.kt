@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtValueArgument

/**
 * How the compiler supplies one callable reference `::f`, `receiver::f` or `::Type` to its consumer. The compiler
 * inlines a reference that is a value argument of an inline function, mapped to a function-type parameter that is
 * neither `noinline`, `crossinline`, `vararg`, nullable nor a reflection type such as `KFunction1`, exactly as it
 * inlines a lambda there: the referenced callable is then called in the body of the function that encloses the inline
 * call. Every other supply passes a function object, so the reference is a value and not a call.
 */
internal sealed interface CallableReferenceSupply {
    /** The compiler inlines the reference. Only [classifyCallableReferenceSupply] creates this proof. */
    class Inlined internal constructor(val reference: KtReference) : CallableReferenceSupply

    /** The reference is a function object: stored, returned, invoked, or passed to a parameter that is not inlined. */
    data object Value : CallableReferenceSupply
}

/** How a Kotlin reference enters one relation read: as an admitted shape, as a callable value, or not at all. */
internal sealed interface CallerReferenceAdmission {
    data class Admitted(val admitted: IntellijRelationReferenceAdmission.Admitted) : CallerReferenceAdmission

    /** A callable reference that the compiler does not inline: a value, never a call. */
    data object CallableValue : CallerReferenceAdmission

    data object Skipped : CallerReferenceAdmission
}

/**
 * A callers read takes a callable reference that the compiler inlines as a call. Every other callable reference to an
 * exact symbol is a value whose callable observation decides completeness; it never names a caller. Any other read, and
 * any other reference, takes the plan's shape admission.
 */
internal fun IntellijRelationPlan.References.admitKotlin(
    reference: KtReference,
    meaning: RelationMeaning,
    observation: IntellijReadObservation,
): CallerReferenceAdmission {
    if (meaning == RelationMeaning.Callers && reference.callableReferenceExpression() != null)
        when (val supply = classifyCallableReferenceSupply(reference, observation)) {
            is CallableReferenceSupply.Inlined ->
                return CallerReferenceAdmission.Admitted(admitInlined(supply, observation))
            CallableReferenceSupply.Value ->
                if (confirmation is IntellijReferenceConfirmationPlan.ExactSymbol)
                    return CallerReferenceAdmission.CallableValue
        }
    return when (val admission = admit(reference, observation)) {
        IntellijRelationReferenceAdmission.Skipped -> CallerReferenceAdmission.Skipped
        is IntellijRelationReferenceAdmission.Admitted -> CallerReferenceAdmission.Admitted(admission)
    }
}

/** The name of `::f`, `receiver::f` or `::Type`, which names the callable as a value; [reference] is that name's. */
internal fun KtReference.callableReferenceExpression(): KtCallableReferenceExpression? =
    (element.parent as? KtCallableReferenceExpression)?.takeIf { it.callableReference === element }

/**
 * Proof transition: `KtReference -> CallableReferenceSupply`.
 *
 * Decides from the compiler's resolved call and the mapped parameter's modifiers alone, never from a name. An
 * unresolved call or mapping is a value, so an unproven case never becomes a call.
 */
internal fun classifyCallableReferenceSupply(
    reference: KtReference,
    observation: IntellijReadObservation,
): CallableReferenceSupply {
    val inlined = inlinedArgument(reference, observation)
    observation.count(
        if (inlined) IntellijReadCounter.CALLABLE_REFERENCES_INLINED
        else IntellijReadCounter.CALLABLE_REFERENCES_PASSED_AS_VALUES
    )
    return if (inlined) CallableReferenceSupply.Inlined(reference) else CallableReferenceSupply.Value
}

private fun inlinedArgument(reference: KtReference, observation: IntellijReadObservation): Boolean {
    val expression = reference.callableReferenceExpression() ?: return false
    var value: KtExpression = expression
    while (value.parent is KtParenthesizedExpression) value = value.parent as KtExpression
    val argument = value.parent as? KtValueArgument ?: return false
    val call = supplyingCallbackCall(argument) ?: return false
    return observation.observedAnalyze(call) { inlinesArgument(call, value) }
}

private fun KaSession.inlinesArgument(call: org.jetbrains.kotlin.psi.KtCallElement, argument: KtExpression): Boolean {
    val resolved = call.resolveCall() ?: return false
    val function = resolved.signature.symbol as? KaNamedFunctionSymbol ?: return false
    val parameter = resolved.valueArgumentMapping[argument]?.symbol ?: return false
    val type = parameter.returnType
    // A reflection type such as `KFunction1` is not a function type that the compiler inlines.
    return !parameter.isVararg &&
        !type.isMarkedNullable &&
        classifyInlineCallback(
            function.isInline,
            parameter.isNoinline,
            parameter.isCrossinline,
            type is KaFunctionType && !type.isReflectType,
        ) == InlineCallbackClassification.INLINE
}
