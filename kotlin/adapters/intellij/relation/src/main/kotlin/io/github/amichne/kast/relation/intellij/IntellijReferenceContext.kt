package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiImportStatementBase
import com.intellij.psi.PsiMethodReferenceExpression
import com.intellij.psi.PsiTypeElement
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtFileAnnotationList
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtLabelReferenceExpression
import org.jetbrains.kotlin.psi.KtTypeReference

/** Context observes syntax only; it grants neither target nor owner identity. */
internal fun PsiElement.referenceContext(): RelationReferenceContext {
    var context =
        when {
            isCallableReferenceName() -> RelationReferenceContext.CALLABLE_REFERENCE
            this is KtLabelReferenceExpression -> RelationReferenceContext.LABEL
            else -> RelationReferenceContext.CODE
        }
    for (current in generateSequence(this as PsiElement?) { it.parent }) {
        when (current) {
            is KtImportDirective ->
                return if (current.aliasName == null) RelationReferenceContext.IMPORT
                else RelationReferenceContext.ALIASED_IMPORT
            is PsiImportStatementBase -> return RelationReferenceContext.IMPORT
            is KtFileAnnotationList -> return RelationReferenceContext.FILE_ANNOTATION
            is KtTypeReference,
            is PsiTypeElement -> context = RelationReferenceContext.TYPE
        }
    }
    return context
}

/**
 * The callable name of `::f`, `receiver::f`, or Java `Receiver::f` names the callable as a value; it does not invoke
 * it. The receiver of such a reference and an enclosing call keep their own context.
 */
internal fun PsiElement.isCallableReferenceName(): Boolean =
    this is PsiMethodReferenceExpression || (parent as? KtCallableReferenceExpression)?.callableReference === this

internal fun RelationReferenceContext.isFileScoped(): Boolean =
    when (this) {
        RelationReferenceContext.IMPORT,
        RelationReferenceContext.ALIASED_IMPORT,
        RelationReferenceContext.FILE_ANNOTATION -> true
        RelationReferenceContext.TYPE,
        RelationReferenceContext.CODE,
        RelationReferenceContext.CALLABLE_REFERENCE,
        RelationReferenceContext.LABEL,
        RelationReferenceContext.COMPANION -> false
    }
