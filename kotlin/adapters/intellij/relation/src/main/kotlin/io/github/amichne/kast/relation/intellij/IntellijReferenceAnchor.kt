package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiReference
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtConstructorDelegationReferenceExpression
import org.jetbrains.kotlin.psi.KtEnumEntrySuperclassReferenceExpression
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * The text that one reference occupies: [range] is relative to [element]. [kind] names the reference in a locator, so
 * that restoration finds the same reference again.
 */
internal class IntellijReferenceAnchor(val element: PsiElement, val range: TextRange, val kind: String) {
    val startOffset: Int
        get() = element.textRange.startOffset + range.startOffset

    val endOffset: Int
        get() = element.textRange.startOffset + range.endOffset
}

/**
 * A reference's own text. An enum entry such as `light(1)` calls its enum's constructor through a reference with no
 * text, so that reference occupies the entry's argument list. The search gives a wrapper of that reference, and the
 * element holds a reference of another class, so the anchor names both with one kind. An entry without an argument list
 * keeps the empty range, which no site admits. The `super()` that Kotlin adds to a secondary constructor has no text
 * either, so it occupies the `constructor` keyword. A Java enum constant such as `LIGHT(1)` also calls its constructor
 * through a reference with no text, and that reference occupies the name of the constant.
 */
internal fun PsiReference.anchor(): IntellijReferenceAnchor {
    val element = element
    val own = IntellijReferenceAnchor(element, rangeInElement, javaClass.name)
    if (!rangeInElement.isEmpty) return own
    return when (element) {
        is KtEnumEntrySuperclassReferenceExpression ->
            element.getStrictParentOfType<KtSuperTypeCallEntry>()?.valueArgumentList?.anchor(ENUM_ENTRY_CONSTRUCTOR)
        is KtConstructorDelegationReferenceExpression ->
            element.getStrictParentOfType<KtSecondaryConstructor>()?.getConstructorKeyword()?.anchor(ADDED_DELEGATION)
        is PsiEnumConstant -> element.nameIdentifier.anchor(ENUM_CONSTANT_CONSTRUCTOR)
        else -> null
    } ?: own
}

private fun PsiElement.anchor(kind: String) = IntellijReferenceAnchor(this, TextRange(0, textLength), kind)

private const val ENUM_ENTRY_CONSTRUCTOR = "enum-entry-constructor"

private const val ENUM_CONSTANT_CONSTRUCTOR = "enum-constant-constructor"

private const val ADDED_DELEGATION = "added-delegation"

/**
 * The references that [element] holds, and for an enum entry's constructor call, the reference of its empty callee:
 * that reference is anchored to the call's argument list, so a walk up from the list meets the call, not the callee.
 * The added `super()` of a secondary constructor is the same. A call without the callee's name has a reference of Kast.
 */
internal fun anchoredReferences(element: PsiElement, references: () -> Array<PsiReference>): List<PsiReference> {
    val own = references().toList()
    return when (element) {
        is KtSuperTypeCallEntry -> {
            val callee = element.calleeExpression.constructorReferenceExpression
            own + (callee as? KtEnumEntrySuperclassReferenceExpression)?.references.orEmpty()
        }
        is KtSecondaryConstructor -> own + element.addedDelegation()
        is KtCollectionLiteralExpression,
        is KtWhenConditionWithExpression -> own + element.conventionReferences()
        else -> own + element.javaImplicitCalls()
    }
}

private fun KtSecondaryConstructor.addedDelegation(): List<PsiReference> =
    getDelegationCallOrNull()?.takeIf { it.isImplicit }?.calleeExpression?.references?.toList().orEmpty()
