package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.javadoc.PsiDocComment
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationConfirmedReferenceTarget
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import io.github.amichne.kast.relation.contract.RelationReferenceUsage
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallElement

/**
 * Proof transition: `(PsiReference, RelationConfirmedReferenceTarget) -> RelationReferenceUsage`.
 *
 * K2 or Java resolution has already proven that the reference selects [target], so the shape of the site decides if it
 * calls [target]. [subject] is the live declaration of [target]; its name decides Java property syntax.
 */
internal fun PsiReference.usage(
    target: RelationConfirmedReferenceTarget,
    context: RelationReferenceContext,
    subject: PsiNamedElement,
): RelationReferenceUsage =
    when {
        element.isInDocumentation() -> RelationReferenceUsage.DOCUMENTATION
        target.resolved.kind.isCallable() && context.admitsCall() && calls(subject) -> RelationReferenceUsage.CALL
        else -> RelationReferenceUsage.MENTION
    }

/** A site calls through the name of a class, a property or an object, but the call selects another declaration. */
private fun CompilerSymbolKind.isCallable(): Boolean =
    when (this) {
        CompilerSymbolKind.FUNCTION,
        CompilerSymbolKind.CONSTRUCTOR -> true
        CompilerSymbolKind.CLASSLIKE,
        CompilerSymbolKind.ENUM_ENTRY,
        CompilerSymbolKind.PROPERTY,
        CompilerSymbolKind.TYPE_ALIAS -> false
    }

/** A supertype entry such as `: Base(1)` names a type and calls its constructor. */
private fun RelationReferenceContext.admitsCall(): Boolean =
    when (this) {
        RelationReferenceContext.CODE,
        RelationReferenceContext.TYPE -> true
        RelationReferenceContext.IMPORT,
        RelationReferenceContext.ALIASED_IMPORT,
        RelationReferenceContext.CALLABLE_REFERENCE,
        RelationReferenceContext.LABEL,
        RelationReferenceContext.COMPANION,
        RelationReferenceContext.FILE_ANNOTATION -> false
    }

private fun PsiReference.calls(subject: PsiNamedElement): Boolean =
    if (this is KtReference) hasCallShape() && !element.isAnnotationName() || usesAccessorOf(subject)
    else isJavaCall() && !element.isJavaMethodReference()

/** An annotation has the shape of a constructor call, but no code runs the constructor there. */
private fun PsiElement.isAnnotationName(): Boolean =
    PsiTreeUtil.getParentOfType(this, KtCallElement::class.java, false) is KtAnnotationEntry

private fun PsiElement.isInDocumentation(): Boolean =
    PsiTreeUtil.getParentOfType(this, KDoc::class.java, false) != null ||
        PsiTreeUtil.getParentOfType(this, PsiDocComment::class.java, false) != null
