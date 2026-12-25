package io.github.amichne.kast.relation.intellij

import com.intellij.psi.HierarchicalMethodSignature
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.util.PsiUtil
import io.github.amichne.kast.workspace.intellij.read.bodiedConstant
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** Whether this enum constant has a body, which declares a subclass of the enum. */
internal fun PsiNamedElement.hasConstantBody(): Boolean =
    when (this) {
        is PsiEnumConstant -> initializingClass != null
        is KtEnumEntry -> body != null
        else -> false
    }

/** The enum that declares this constant. */
internal fun PsiNamedElement.enumOfConstant(): PsiNamedElement? =
    when (this) {
        is PsiEnumConstant -> containingClass
        is KtEnumEntry -> containingClassOrObject
        else -> null
    }

/** The method, when the body of a Java enum constant declares it. The Analysis API gives no symbol for it. */
internal fun PsiNamedElement.asConstantBodyMethod(): PsiMethod? =
    (this as? PsiMethod)?.takeIf { it.bodiedConstant() != null }

/**
 * `Level.MID.weight()` calls the method of `Level`, because `Level` is the type of the constant. Java resolution of the
 * platform gives the method that the body of `MID` declares, so this gives the one that the call names. Null when the
 * reference does not name a method through a constant with a body.
 */
internal fun PsiReference.methodThroughConstant(): PsiMethod? {
    val qualifier = PsiUtil.skipParenthesizedExprDown((element as? PsiReferenceExpression)?.qualifierExpression)
    val constant = (qualifier as? PsiReferenceExpression)?.resolve() as? PsiEnumConstant
    if (constant?.initializingClass == null) return null
    val selected = (resolve() as? PsiMethod)?.takeIf { it.bodiedConstant() == constant }
    return selected?.hierarchicalMethodSignature?.superSignatures?.firstOrNull()?.method
}

/** How far above a method a declaration that it overrides can be. */
internal enum class OverrideDistance {
    DIRECT,
    ANY,
}

/** The declarations that Java proves this method overrides, nearest first. */
internal fun PsiMethod.overriddenDeclarations(distance: OverrideDistance): List<PsiNamedElement> {
    val nearest = hierarchicalMethodSignature.superSignatures
    val signatures =
        when (distance) {
            OverrideDistance.DIRECT -> nearest
            OverrideDistance.ANY -> nearest.flatMap { it.withSupers() }
        }
    return signatures.mapNotNull { it.method.sourceDeclaration() }.distinct()
}

private fun HierarchicalMethodSignature.withSupers(): List<HierarchicalMethodSignature> =
    listOf(this) + superSignatures.flatMap { it.withSupers() }

private fun PsiMethod.sourceDeclaration(): PsiNamedElement? =
    (this as? KtLightElement<*, *>)?.kotlinOrigin as? PsiNamedElement ?: navigationElement as? PsiNamedElement
