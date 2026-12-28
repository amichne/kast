package io.github.amichne.kast.relation.intellij

import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodReferenceExpression
import com.intellij.psi.PsiMethodReferenceUtil
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.MethodSignature
import com.intellij.psi.util.MethodSignatureUtil
import com.intellij.psi.util.PsiUtil
import com.intellij.psi.util.TypeConversionUtil
import io.github.amichne.kast.relation.contract.RelationEndpoint
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.resolve.jvm.diagnostics.JvmDeclarationOriginKind

/**
 * A class that inherits one method from two supertypes, and does not override it, has both, but the platform resolves a
 * call to the first one. A Kotlin class that implements a type with `by` has a method that no source declares, and it
 * stands for each inherited one. A type parameter has the classes of its bounds. Two bounds that share no class do not
 * make one method of two.
 */
internal fun PsiReference.javaMergedMethods(): JavaMergedMethods {
    val single = JavaMergedMethods.Proven(emptyList())
    val selected = methodThroughConstant() ?: resolve() as? PsiMethod
    val owner = selected?.containingClass
    if (selected == null || owner == null || !selected.canBeInheritedTwice()) return single
    // Java gives an array a class of its own for `clone()`, and nothing inherits from it.
    if (PsiUtil.isArrayClass(owner)) return single
    val site = element
    val classes =
        if (this is JavaImplicitCallReference.Member) receivingClasses
        else if (site is PsiReferenceExpression) site.receivingClasses(owner) else return single
    val receivers = classes.filter { InheritanceUtil.isInheritorOrSelf(it, owner, true) }
    return if (receivers.isEmpty()) JavaMergedMethods.Unproven
    else JavaMergedMethods.Proven(receivers.flatMap { selected.mergedIn(it, owner) }.distinct())
}

private fun PsiMethod.mergedIn(receiver: PsiClass, owner: PsiClass): List<PsiMethod> {
    if (receiver == owner && !isWrittenByDelegation()) return emptyList()
    val signature = signatureIn(receiver)
    val inherited =
        receiver.findMethodsByName(name, true).filter { method ->
            method.canBeInheritedTwice() &&
                !method.isWrittenByDelegation() &&
                MethodSignatureUtil.areErasedParametersEqual(method.signatureIn(receiver), signature)
        }
    if (inherited.any { it.containingClass == receiver }) return emptyList()
    return inherited.filter { method ->
        method != this && inherited.none { MethodSignatureUtil.isSuperMethod(method, it) }
    }
}

internal fun IntellijK2RelationProjection.confirmJavaMergedMethod(
    reference: PsiReference,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult =
    when (val merged = reference.javaMergedMethods()) {
        JavaMergedMethods.Unproven -> IntellijReferenceTargetResult.Unresolved
        is JavaMergedMethods.Proven ->
            if (merged.methods.isEmpty()) IntellijReferenceTargetResult.Different
            else confirmCandidates(merged.methods.map { it.navigationElement }, subject)
    }

private fun PsiMethod.canBeInheritedTwice(): Boolean =
    !isConstructor && !hasModifierProperty(PsiModifier.STATIC) && !hasModifierProperty(PsiModifier.PRIVATE)

private fun PsiMethod.isWrittenByDelegation(): Boolean =
    (this as? KtLightMethod)?.lightMemberOrigin?.originKind == JvmDeclarationOriginKind.DELEGATION

private fun PsiMethod.signatureIn(receiver: PsiClass): MethodSignature =
    getSignature(
        containingClass?.let { TypeConversionUtil.getMaybeSuperClassSubstitutor(it, receiver, PsiSubstitutor.EMPTY) }
            ?: PsiSubstitutor.EMPTY
    )

/**
 * The classes of the qualifier. The qualifier of a method reference can be a type, which is no expression with a type.
 * An unqualified name comes from the nearest class around it that has the method.
 */
private fun PsiReferenceExpression.receivingClasses(owner: PsiClass): List<PsiClass> {
    val qualifier = qualifierExpression
    val type = (this as? PsiMethodReferenceExpression)?.qualifierType?.type ?: qualifier?.type
    return if (type != null) type.memberClasses(this)
    else if (this is PsiMethodReferenceExpression) namedClasses()
    else if (qualifier != null) emptyList()
    else
        listOfNotNull(
            generateSequence(classAround(), PsiClass::classAround).firstOrNull {
                InheritanceUtil.isInheritorOrSelf(it, owner, true)
            }
        )
}

/** `Type::method` and `T::method`. */
private fun PsiMethodReferenceExpression.namedClasses(): List<PsiClass> =
    PsiMethodReferenceUtil.getQualifierResolveResult(this)
        .containingClass
        ?.let { JavaPsiFacade.getElementFactory(project).createType(it) }
        ?.memberClasses(this)
        .orEmpty()
