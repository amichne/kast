package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodReferenceExpression
import com.intellij.psi.PsiMethodReferenceUtil
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiSubstitutor
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.MethodSignature
import com.intellij.psi.util.MethodSignatureUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtil
import com.intellij.psi.util.TypeConversionUtil
import io.github.amichne.kast.relation.contract.RelationEndpoint
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * The methods that this Java name selects beside the one that Java resolution gives. A class that inherits one method
 * from two supertypes, and does not override it, has both, but the platform resolves a call to the first one. A Kotlin
 * class that implements a type with `by` has a method that no source declares, and it stands for each inherited one. A
 * type parameter with two bounds is no such class: its erasure is the first bound, so the call selects one method.
 */
internal fun PsiReference.javaMergedMethods(): List<PsiMethod> {
    val selected = resolve() as? PsiMethod
    val owner = selected?.containingClass
    if (selected == null || owner == null || !selected.canBeInheritedTwice()) return emptyList()
    val receiver = (element as? PsiReferenceExpression)?.receivingClass(owner)
    if (receiver == null || receiver == owner && !selected.isWrittenByDelegation()) return emptyList()
    val signature = selected.signatureIn(receiver)
    val inherited =
        receiver.findMethodsByName(selected.name, true).filter { method ->
            method.canBeInheritedTwice() &&
                !method.isWrittenByDelegation() &&
                MethodSignatureUtil.areErasedParametersEqual(method.signatureIn(receiver), signature)
        }
    if (inherited.any { it.containingClass == receiver }) return emptyList()
    return inherited.filter { method ->
        method != selected && inherited.none { MethodSignatureUtil.isSuperMethod(method, it) }
    }
}

internal fun IntellijK2RelationProjection.confirmJavaMergedMethod(
    reference: PsiReference,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult {
    val merged = reference.javaMergedMethods()
    return if (merged.isEmpty()) IntellijReferenceTargetResult.Different
    else confirmCandidates(merged.map { it.navigationElement }, subject)
}

private fun PsiMethod.canBeInheritedTwice(): Boolean =
    !isConstructor && !hasModifierProperty(PsiModifier.STATIC) && !hasModifierProperty(PsiModifier.PRIVATE)

/** The light method of `by` has its origin in the class of the inherited declaration. */
private fun PsiMethod.isWrittenByDelegation(): Boolean {
    val origin = (this as? KtLightMethod)?.kotlinOrigin?.containingClassOrObject
    return origin != null && origin != (containingClass as? KtLightClass)?.kotlinOrigin
}

private fun PsiMethod.signatureIn(receiver: PsiClass): MethodSignature =
    getSignature(
        containingClass?.let { TypeConversionUtil.getMaybeSuperClassSubstitutor(it, receiver, PsiSubstitutor.EMPTY) }
            ?: PsiSubstitutor.EMPTY
    )

/**
 * The class of the qualifier. The qualifier of a method reference can be a type, which is no expression with a type. An
 * unqualified name comes from the nearest class around it that has the method.
 */
private fun PsiReferenceExpression.receivingClass(owner: PsiClass): PsiClass? {
    val qualifier = qualifierExpression
    return if (this is PsiMethodReferenceExpression)
        PsiMethodReferenceUtil.getQualifierResolveResult(this).containingClass.unlessTypeParameter()
    else if (qualifier != null) PsiUtil.resolveClassInType(qualifier.type).unlessTypeParameter()
    else
        generateSequence(PsiTreeUtil.getParentOfType(this, PsiClass::class.java)) {
                PsiTreeUtil.getParentOfType(it, PsiClass::class.java)
            }
            .firstOrNull { InheritanceUtil.isInheritorOrSelf(it, owner, true) }
}

private fun PsiClass?.unlessTypeParameter(): PsiClass? = takeIf { it !is PsiTypeParameter }
