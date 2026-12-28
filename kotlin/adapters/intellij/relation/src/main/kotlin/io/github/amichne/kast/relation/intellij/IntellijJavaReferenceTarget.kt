package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind

/** Java resolution finds the declaration; K2 then proves its exact retained compiler identity. */
internal fun IntellijK2RelationProjection.confirmJavaReferenceTarget(
    reference: PsiReference,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult {
    if (reference.element is PsiEnumConstant)
        return confirmJavaConstruction(reference, subject) ?: IntellijReferenceTargetResult.Different
    val declaration =
        when (val target = (reference.methodThroughConstant() ?: reference.resolve())?.javaTarget()) {
            is IntellijNamedTarget.Declared -> target.declaration
            null,
            IntellijNamedTarget.WithoutDeclaration,
            IntellijNamedTarget.Unknown -> return confirmJavaDeclarationSetTarget(reference, subject)
        }
    return when (val direct = confirmJavaDeclaration(declaration, subject)) {
        IntellijReferenceTargetResult.Different ->
            if (subject.kind == CompilerSymbolKind.CONSTRUCTOR) confirmJavaConstruction(reference, subject) ?: direct
            else confirmJavaMergedMethod(reference, subject)
        is IntellijReferenceTargetResult.Confirmed,
        IntellijReferenceTargetResult.Unresolved -> direct
    }
}

/** A Java `new` names its class. Its constructor comes from Java call resolution, and a failed call stays open. */
private fun IntellijK2RelationProjection.confirmJavaConstruction(
    reference: PsiReference,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult? =
    when (val construction = reference.javaConstruction()) {
        IntellijJavaConstruction.NotConstruction -> null
        IntellijJavaConstruction.Unresolved -> IntellijReferenceTargetResult.Unresolved
        is IntellijJavaConstruction.Called -> confirmJavaDeclaration(construction.constructor, subject)
    }

private fun IntellijK2RelationProjection.confirmJavaDeclaration(
    declaration: PsiNamedElement,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult =
    when (val result = project(declaration)) {
        IntellijRelationDeclarationProjection.Unsupported -> IntellijReferenceTargetResult.Unresolved
        is IntellijRelationDeclarationProjection.Projected ->
            when (val proof = counterparts.confirm(subject, declaration, result.evidence)) {
                is Refinement.Refined ->
                    IntellijReferenceTargetResult.Confirmed(proof.value, IntellijReferenceNaming.DECLARATION)
                is Refinement.Rejected -> IntellijReferenceTargetResult.Different
            }
    }

internal fun IntellijK2RelationProjection.confirmJavaTarget(
    reference: PsiReference,
    subject: RelationEndpoint,
): IntellijK2TargetConfirmation =
    when (confirmJavaReferenceTarget(reference, subject)) {
        is IntellijReferenceTargetResult.Confirmed -> IntellijK2TargetConfirmation.EXACT_SUBJECT
        IntellijReferenceTargetResult.Different -> IntellijK2TargetConfirmation.DIFFERENT_SYMBOL
        IntellijReferenceTargetResult.Unresolved -> IntellijK2TargetConfirmation.UNRESOLVED
    }
