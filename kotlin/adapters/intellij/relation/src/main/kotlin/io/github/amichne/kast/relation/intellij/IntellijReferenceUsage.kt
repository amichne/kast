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
        target.resolved.kind.isCallable() -> usageOfCallable(context, subject)
        else -> RelationReferenceUsage.MENTION
    }

/** A supertype entry such as `: Base(1)` names a type and calls its constructor. */
private fun PsiReference.usageOfCallable(
    context: RelationReferenceContext,
    subject: PsiNamedElement,
): RelationReferenceUsage =
    when (context) {
        RelationReferenceContext.CODE,
        RelationReferenceContext.TYPE ->
            if (calls(subject)) RelationReferenceUsage.CALL else RelationReferenceUsage.MENTION
        RelationReferenceContext.CALLABLE_REFERENCE -> RelationReferenceUsage.FUNCTION_VALUE
        RelationReferenceContext.IMPORT,
        RelationReferenceContext.ALIASED_IMPORT,
        RelationReferenceContext.LABEL,
        RelationReferenceContext.COMPANION,
        RelationReferenceContext.FILE_ANNOTATION -> RelationReferenceUsage.MENTION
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

private fun PsiReference.calls(subject: PsiNamedElement): Boolean =
    if (this is KtReference) hasCallShape() && !element.isInAnnotation() || usesAccessorOf(subject) else isJavaCall()

/**
 * `@Outer(Inner("x"))` has the shape of constructor calls, but no code runs a constructor there. An annotation holds
 * only constants and other annotations, so nothing in it is a call.
 */
private fun PsiElement.isInAnnotation(): Boolean =
    PsiTreeUtil.getParentOfType(this, KtAnnotationEntry::class.java, false) != null

private fun PsiElement.isInDocumentation(): Boolean =
    PsiTreeUtil.getParentOfType(this, KDoc::class.java, false) != null ||
        PsiTreeUtil.getParentOfType(this, PsiDocComment::class.java, false) != null
