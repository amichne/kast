package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import org.jetbrains.kotlin.psi.KtEnumEntrySuperclassReferenceExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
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
 * keeps the empty range, which no site admits.
 */
internal fun PsiReference.anchor(): IntellijReferenceAnchor {
    val element = element
    val own = IntellijReferenceAnchor(element, rangeInElement, javaClass.name)
    if (!rangeInElement.isEmpty || element !is KtEnumEntrySuperclassReferenceExpression) return own
    val arguments = element.getStrictParentOfType<KtSuperTypeCallEntry>()?.valueArgumentList ?: return own
    return IntellijReferenceAnchor(arguments, TextRange(0, arguments.textLength), ENUM_ENTRY_CONSTRUCTOR)
}

private const val ENUM_ENTRY_CONSTRUCTOR = "enum-entry-constructor"

/**
 * The references that [element] holds, and for an enum entry's constructor call, the reference of its empty callee:
 * that reference is anchored to the call's argument list, so a walk up from the list meets the call, not the callee.
 */
internal fun anchoredReferences(element: PsiElement, references: () -> Array<PsiReference>): List<PsiReference> {
    val own = references().toList()
    val call = element as? KtSuperTypeCallEntry ?: return own
    val callee = call.calleeExpression.constructorReferenceExpression as? KtEnumEntrySuperclassReferenceExpression
    return own + callee?.references.orEmpty()
}
