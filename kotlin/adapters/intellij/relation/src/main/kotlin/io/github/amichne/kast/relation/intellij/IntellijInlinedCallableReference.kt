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
    class Value internal constructor(val reference: KtReference) : CallableReferenceSupply
}

/** How a Kotlin reference enters one relation read: as an admitted shape, as a callable value, or not at all. */
internal sealed interface CallerReferenceAdmission {
    data class Admitted(val admitted: IntellijRelationReferenceAdmission.Admitted) : CallerReferenceAdmission

    /** A callable reference that the compiler does not inline: a value, never a call. */
    data class CallableValue(val identity: CallableValueIdentity) : CallerReferenceAdmission

    data object Skipped : CallerReferenceAdmission
}

/** The proof that a callable value names the subject before its callable observation enters a callers read. */
internal sealed interface CallableValueIdentity {
    /** The named-reference read revalidates the resolved callable against the subject itself. */
    data object ExactSubject : CallableValueIdentity

    /**
     * A class subject is constructed by each of its constructors. Class construction confirmation proves that the
     * compiler's resolved constructor belongs to the subject class, whatever name the reference uses.
     */
    data class Construction(val construction: IntellijRelationReferenceAdmission.Admitted.ClassConstruction) :
        CallableValueIdentity
}

/**
 * A callers read takes a callable reference that the compiler inlines as a call. Every other callable reference is a
 * value whose callable observation decides completeness; it never names a caller. Any other read, and any other
 * reference, takes the plan's shape admission.
 */
internal fun IntellijRelationPlan.References.admitKotlin(
    reference: KtReference,
    meaning: RelationMeaning,
    observation: IntellijReadObservation,
): CallerReferenceAdmission {
    if (meaning == RelationMeaning.Callers && reference.callableReferenceExpression() != null)
        return when (val supply = classifyCallableReferenceSupply(reference, observation)) {
            is CallableReferenceSupply.Inlined -> CallerReferenceAdmission.Admitted(admitInlined(supply, observation))
            is CallableReferenceSupply.Value -> CallerReferenceAdmission.CallableValue(valueIdentity(supply))
        }
    return when (val admission = admit(reference, observation)) {
        IntellijRelationReferenceAdmission.Skipped -> CallerReferenceAdmission.Skipped
        is IntellijRelationReferenceAdmission.Admitted -> CallerReferenceAdmission.Admitted(admission)
    }
}

/**
 * Proof transition: `(IntellijRelationPlan.References, CallableReferenceSupply.Value) -> CallableValueIdentity`.
 *
 * An exact-symbol plan revalidates the referenced callable; a class plan confirms the constructor's class.
 */
internal fun IntellijRelationPlan.References.valueIdentity(
    value: CallableReferenceSupply.Value
): CallableValueIdentity =
    when (confirmation) {
        is IntellijReferenceConfirmationPlan.ExactSymbol -> CallableValueIdentity.ExactSubject
        IntellijReferenceConfirmationPlan.ClassConstruction ->
            CallableValueIdentity.Construction(
                IntellijRelationReferenceAdmission.Admitted.ClassConstruction.callableValue(value, subject, endpoint)
            )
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
    return if (inlined) CallableReferenceSupply.Inlined(reference) else CallableReferenceSupply.Value(reference)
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
