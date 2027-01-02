package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiImportStaticReferenceElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.javadoc.PsiDocComment
import com.intellij.psi.javadoc.PsiDocReferenceHolder
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtImportDirective

/**
 * An import or a KDoc link names every same-named declaration it can see, such as all overloads of `[Type.member]`, so
 * K2 resolves it to all of them rather than to one.
 */
internal fun KtReference.namesDeclarationSet(): Boolean =
    PsiTreeUtil.getParentOfType(element, KtImportDirective::class.java, false) != null ||
        PsiTreeUtil.getParentOfType(element, KDoc::class.java, false) != null

/**
 * A reference that names a declaration set references the subject when one candidate is the subject. It is different
 * only when every candidate is a source-less symbol or another projected declaration; any other candidate keeps the
 * occurrence unresolved. A candidate that a type inherits from two supertypes stands for both declarations. In
 * `[Type.member]`, a name that stands for the companion of `Type` is a use of `Type`.
 */
internal fun IntellijK2RelationProjection.confirmDeclarationSetTarget(
    reference: KtReference,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult {
    val candidates =
        observation.observedAnalyze(reference.element) {
            reference.resolveToSymbols().map { IntellijNamedTarget.of(it.psi) }
        }
    return when (val named = confirmCandidates(candidates, subject)) {
        IntellijReferenceTargetResult.Different ->
            confirmNamedCompanions(reference, subject) ?: confirmMergedMember(reference, subject)
        is IntellijReferenceTargetResult.Confirmed,
        IntellijReferenceTargetResult.Unresolved -> named
    }
}

/**
 * A Javadoc `{@link Type#member}` or `@see Type#member` without a parameter list names every overload, and so does a
 * single-member `import static Type.member;`. Java resolution then finds no single target. Their candidates decide them
 * as for a KDoc link or a Kotlin import. Any other unresolved Java reference stays unresolved.
 */
internal fun IntellijK2RelationProjection.confirmJavaDeclarationSetTarget(
    reference: PsiReference,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult {
    if (reference.leavesLinkToClassName()) return IntellijReferenceTargetResult.Different
    if (reference !is PsiPolyVariantReference || !reference.namesJavaDeclarationSet()) {
        return IntellijReferenceTargetResult.Unresolved
    }
    val candidates = reference.multiResolve(false).map { it.element?.javaTarget() ?: IntellijNamedTarget.Unknown }
    return confirmCandidates(candidates, subject)
}

/**
 * `{@link Type}` holds a reference for a member and, in it, the name of the class. The reference for a member has no
 * target when the name resolves to the class. The name is then the use, and the link calls no constructor.
 */
private fun PsiReference.leavesLinkToClassName(): Boolean =
    element is PsiDocReferenceHolder && element.firstChild?.reference?.resolve() != null

private fun PsiReference.namesJavaDeclarationSet(): Boolean =
    PsiTreeUtil.getParentOfType(element, PsiDocComment::class.java, false) != null ||
        element is PsiImportStaticReferenceElement

internal fun IntellijK2RelationProjection.confirmCandidates(
    candidates: List<IntellijNamedTarget>,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult {
    if (candidates.isEmpty()) return IntellijReferenceTargetResult.Unresolved
    var unresolved = false
    for (candidate in candidates) {
        when (candidate) {
            IntellijNamedTarget.WithoutDeclaration -> Unit
            is IntellijNamedTarget.Declared ->
                when (val result = confirmDeclaration(candidate.declaration, subject)) {
                    is IntellijReferenceTargetResult.Confirmed -> return result
                    IntellijReferenceTargetResult.Different -> Unit
                    IntellijReferenceTargetResult.Unresolved -> unresolved = true
                }
            IntellijNamedTarget.Unknown -> unresolved = true
        }
    }
    return if (unresolved) IntellijReferenceTargetResult.Unresolved else IntellijReferenceTargetResult.Different
}

internal fun IntellijK2RelationProjection.confirmDeclaration(
    declaration: PsiNamedElement,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult {
    // Native search of a primary constructor property also gives the later reads of an entry that reads the property.
    // Such a read names the local variable, which is never the subject of a relation.
    if (declaration is KtDestructuringDeclarationEntry) return IntellijReferenceTargetResult.Different
    // A counterpart can be in a library, which has no evidence of its own here.
    val evidence =
        counterparts.evidence(declaration)
            ?: when (val result = project(declaration)) {
                is IntellijRelationDeclarationProjection.Projected -> result.evidence
                IntellijRelationDeclarationProjection.Unsupported -> return IntellijReferenceTargetResult.Unresolved
            }
    return when (val proof = counterparts.confirm(subject, declaration, evidence)) {
        is Refinement.Refined ->
            IntellijReferenceTargetResult.Confirmed(proof.value, IntellijReferenceNaming.DECLARATION)
        is Refinement.Rejected -> IntellijReferenceTargetResult.Different
    }
}
